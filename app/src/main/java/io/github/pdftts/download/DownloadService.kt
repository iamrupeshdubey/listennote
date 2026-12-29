package io.github.pdftts.download

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.pdftts.PdfTtsApplication
import io.github.pdftts.R
import io.github.pdftts.ai.LlmModelState
import io.github.pdftts.ai.LocalLlmRepository
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoiceRepository
import io.github.pdftts.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground `dataSync` service keeping large on-device LLM (e.g. Gemma 4 E2B,
 * 2.3 GB) and neural voice pack (Kokoro/Piper) downloads alive when the user
 * minimizes ListenNote or locks the screen.
 */
class DownloadService : Service() {

    private val scope = MainScope()
    private lateinit var llmModels: LocalLlmRepository
    private lateinit var voices: VoiceRepository
    private var isForeground = false

    override fun onCreate() {
        super.onCreate()
        val container = (application as PdfTtsApplication).container
        llmModels = container.llmModels
        voices = container.voices

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Model & Voice Downloads", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )

        scope.launch {
            combine(llmModels.states, voices.states) { llmMap, voiceMap ->
                summarizeActive(llmMap, voiceMap)
            }.distinctUntilChanged().collect { summary ->
                if (summary == null) {
                    stopSelfCleanly()
                } else {
                    showNotification(buildNotification(summary))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val summary = summarizeActive(llmModels.states.value, voices.states.value)
            ?: DownloadSummary("Preparing download…", null, "Starting…")
        showNotification(buildNotification(summary), forceStartForeground = true)

        if (intent?.action == ACTION_CANCEL_ALL) {
            llmModels.states.value.forEach { (id, st) ->
                if (st is LlmModelState.Downloading) llmModels.cancel(id)
            }
            voices.states.value.forEach { (id, st) ->
                if (st is PackState.Downloading) voices.cancel(id)
            }
            stopSelfCleanly()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun summarizeActive(
        llmMap: Map<String, LlmModelState>,
        voiceMap: Map<String, PackState>,
    ): DownloadSummary? {
        llmMap.entries.firstOrNull { it.value is LlmModelState.Downloading }?.let { (id, st) ->
            val dl = st as LlmModelState.Downloading
            val name = LocalLlmCatalog.byId(id)?.name ?: id
            val doneMb = dl.downloadedBytes / (1024 * 1024)
            val totalMb = (dl.totalBytes / (1024 * 1024)).coerceAtLeast(1)
            val pct = dl.fraction?.let { (it * 100).toInt().coerceIn(0, 100) }
            return DownloadSummary(
                title = "Downloading $name",
                progressPercent = pct,
                subtitle = "$doneMb / $totalMb MB" + (pct?.let { " ($it%)" } ?: ""),
            )
        }
        voiceMap.entries.firstOrNull { it.value is PackState.Downloading || it.value is PackState.Installing }?.let { (id, st) ->
            val name = VoiceCatalog.pack(id)?.title ?: id
            return when (st) {
                is PackState.Downloading -> {
                    val doneMb = st.bytesDone / (1024 * 1024)
                    val totalMb = if (st.bytesTotal > 0) st.bytesTotal / (1024 * 1024) else 0
                    val pct = st.fraction?.let { (it * 100).toInt().coerceIn(0, 100) }
                    DownloadSummary(
                        title = "Downloading voice: $name",
                        progressPercent = pct,
                        subtitle = if (totalMb > 0) "$doneMb / $totalMb MB" else "$doneMb MB",
                    )
                }
                else -> DownloadSummary("Installing $name…", null, "Unpacking voice pack")
            }
        }
        return null
    }

    private fun buildNotification(summary: DownloadSummary): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            99,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(summary.title)
            .setContentText(summary.subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancelIntent).build())
        if (summary.progressPercent != null) {
            builder.setProgress(100, summary.progressPercent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun showNotification(notification: Notification, forceStartForeground: Boolean = false) {
        if (!isForeground || forceStartForeground) {
            @SuppressLint("InlinedApi")
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            isForeground = true
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun stopSelfCleanly() {
        if (isForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        stopSelf()
    }

    private data class DownloadSummary(
        val title: String,
        val progressPercent: Int?,
        val subtitle: String,
    )

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_CANCEL_ALL = "io.github.pdftts.CANCEL_DOWNLOADS"

        fun ensureRunning(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
            }
        }
    }
}
