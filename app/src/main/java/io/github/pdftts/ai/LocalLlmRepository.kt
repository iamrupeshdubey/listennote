package io.github.pdftts.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.pdftts.download.DownloadService
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.text.LocalLlmProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

sealed interface LlmModelState {
    data object NotInstalled : LlmModelState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : LlmModelState {
        val fraction: Float? get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
    }
    data object Installed : LlmModelState
    data class Failed(val message: String) : LlmModelState
}

/**
 * Manages downloading (resumable via HTTP Range), importing, selecting, and
 * deleting on-device `.litertlm` models stored in app-private storage.
 */
class LocalLlmRepository(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val modelsDir = File(context.filesDir, "llm_models").apply { mkdirs() }
    private val activeJobs = mutableMapOf<String, Job>()

    private val _states = MutableStateFlow<Map<String, LlmModelState>>(scanInstalled())
    val states: StateFlow<Map<String, LlmModelState>> = _states.asStateFlow()

    fun modelFile(profile: LocalLlmProfile): File = File(modelsDir, profile.fileName)

    fun isInstalled(id: String): Boolean {
        val profile = LocalLlmCatalog.byId(id) ?: return false
        val f = modelFile(profile)
        return f.exists() && f.length() > MIN_VALID_BYTES
    }

    fun installedProfiles(): List<LocalLlmProfile> =
        LocalLlmCatalog.profiles.filter { isInstalled(it.id) }

    fun download(profile: LocalLlmProfile) {
        if (activeJobs[profile.id]?.isActive == true) return
        val target = modelFile(profile)
        val part = File(modelsDir, "${profile.fileName}.part")
        val initialBytes = if (part.exists()) part.length() else 0L
        _states.update { it + (profile.id to LlmModelState.Downloading(initialBytes, profile.downloadSizeMb * 1024L * 1024L)) }
        DownloadService.ensureRunning(context)

        activeJobs[profile.id] = scope.launch(Dispatchers.IO) {
            try {
                downloadWithResume(profile, part, target)
                _states.update { it + (profile.id to LlmModelState.Installed) }
            } catch (e: CancellationException) {
                // Keep .part file so the student can resume later on Wi-Fi.
                _states.update { it + (profile.id to if (isInstalled(profile.id)) LlmModelState.Installed else LlmModelState.NotInstalled) }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed downloading ${profile.id}", e)
                _states.update {
                    it + (profile.id to LlmModelState.Failed(e.message ?: "Download failed"))
                }
            } finally {
                activeJobs.remove(profile.id)
            }
        }
    }

    fun cancel(id: String) {
        activeJobs[id]?.cancel()
    }

    fun delete(id: String) {
        cancel(id)
        val profile = LocalLlmCatalog.byId(id) ?: return
        modelFile(profile).delete()
        File(modelsDir, "${profile.fileName}.part").delete()
        _states.update { it + (id to LlmModelState.NotInstalled) }
    }

    suspend fun importModelFile(uri: Uri, targetProfile: LocalLlmProfile): LocalLlmProfile =
        withContext(Dispatchers.IO) {
            val target = modelFile(targetProfile)
            val tmp = File(modelsDir, "${targetProfile.fileName}.import")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
                } ?: throw IOException("Could not open selected file.")
                if (tmp.length() < MIN_VALID_BYTES) {
                    tmp.delete()
                    throw IOException("File looks too small to be a valid .litertlm model.")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) throw IOException("Could not save imported model.")
                _states.update { it + (targetProfile.id to LlmModelState.Installed) }
                targetProfile
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }

    private fun downloadWithResume(profile: LocalLlmProfile, part: File, target: File) {
        var existing = if (part.exists()) part.length() else 0L
        var currentUrl = profile.downloadUrl
        var redirects = 0
        var connection: HttpURLConnection? = null

        try {
            while (true) {
                val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "ListenNote-Android/1.0")
                    if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
                }
                connection = conn
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("Redirect missing Location header.")
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    conn.disconnect()
                    if (++redirects > 6) throw IOException("Too many redirects while downloading.")
                    continue
                }
                when (code) {
                    HttpURLConnection.HTTP_OK -> existing = 0L
                    HttpURLConnection.HTTP_PARTIAL -> Unit
                    401, 403 -> throw IOException("Download requires auth (HTTP $code). Use Import instead.")
                    else -> throw IOException("Server returned HTTP $code")
                }

                val contentLength = conn.contentLengthLong
                val totalBytes = when {
                    contentLength > 0 && code == HttpURLConnection.HTTP_PARTIAL -> existing + contentLength
                    contentLength > 0 -> contentLength
                    else -> profile.downloadSizeMb * 1024L * 1024L
                }

                var downloaded = existing
                var lastReportMs = 0L
                FileOutputStream(part, code == HttpURLConnection.HTTP_PARTIAL).use { out ->
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 200L) {
                                lastReportMs = now
                                _states.update {
                                    it + (profile.id to LlmModelState.Downloading(downloaded, totalBytes))
                                }
                            }
                        }
                    }
                }
                if (part.length() < MIN_VALID_BYTES) {
                    throw IOException("Downloaded file is incomplete (${part.length()} bytes).")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IOException("Could not finalize downloaded model.")
                break
            }
        } finally {
            connection?.disconnect()
        }
    }

    private fun scanInstalled(): Map<String, LlmModelState> =
        LocalLlmCatalog.profiles.associate { profile ->
            profile.id to if (isInstalled(profile.id)) LlmModelState.Installed else LlmModelState.NotInstalled
        }

    companion object {
        private const val TAG = "LocalLlmRepository"
        private const val MIN_VALID_BYTES = 10L * 1024L * 1024L
    }
}
