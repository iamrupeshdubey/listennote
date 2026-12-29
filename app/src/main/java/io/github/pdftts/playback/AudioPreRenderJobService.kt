package io.github.pdftts.playback

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import io.github.pdftts.PdfTtsApplication
import io.github.pdftts.text.SentenceSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Offline, charging-only background pre-renderer built on [JobScheduler]
 * (zero extra dependencies, zero APK bloat, zero idle battery drain, no Wi-Fi required).
 *
 * Pre-populates [TtsAudioCache]'s persistent disk PCM cache for recent saved
 * articles so students on mid-range phones get instant Play and instant seeking
 * at ~0% CPU and zero heat during their commute.
 */
class AudioPreRenderJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val container = (application as PdfTtsApplication).container
        if (!container.settings.preRenderWhileCharging || container.player.state.value.isActive) {
            return false
        }
        job = scope.launch {
            var totalRendered = 0
            try {
                val items = container.library.loadAll().take(MAX_ITEMS_PER_RUN)
                val engineName = container.rewriter.engineName
                for (item in items) {
                    if (stopped || container.player.state.value.isActive) break
                    val cachedScript = container.library.loadRewrittenScript(item.key, item.lastMode, engineName)
                    val segments = cachedScript?.segments ?: run {
                        val pages = container.library.loadCachedPages(item.key) ?: return@run emptyList()
                        SentenceSegmenter.segmentDocument(pages)
                    }
                    if (segments.isEmpty()) continue
                    val count = container.player.preRenderSegments(
                        docKey = item.key,
                        segs = segments,
                        shouldStop = { stopped || !container.settings.preRenderWhileCharging },
                    )
                    totalRendered += count
                }
                Log.i(TAG, "Charging pre-render finished: rendered $totalRendered new segments")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Charging pre-render failed", e)
            } finally {
                container.player.releaseEngineIfIdle()
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        job?.cancel()
        job = null
        // Reschedule automatically next time the charger is plugged in.
        return true
    }

    override fun onDestroy() {
        stopped = true
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AudioPreRenderJob"
        private const val JOB_ID = 4101
        private const val MAX_ITEMS_PER_RUN = 5

        /** Schedules (or cancels) the strictly charging-only, offline pre-render job. */
        fun schedule(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!enabled) {
                scheduler.cancel(JOB_ID)
                return
            }
            val component = ComponentName(context, AudioPreRenderJobService::class.java)
            val info = JobInfo.Builder(JOB_ID, component)
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            scheduler.schedule(info)
        }
    }
}
