package io.github.pdftts.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.pdftts.PdfTtsApplication
import io.github.pdftts.ai.LlmModelState
import io.github.pdftts.data.DocumentState
import io.github.pdftts.data.LibraryItem
import io.github.pdftts.playback.AudioPreRenderJobService
import io.github.pdftts.playback.PlaybackService
import io.github.pdftts.playback.PlayerState
import io.github.pdftts.text.DeviceMemoryInfo
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.text.LocalLlmProfile
import io.github.pdftts.text.RewriteMode
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Thin adapter between ListenNote's Compose UI and the app-scoped components.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as PdfTtsApplication).container
    private val player = container.player
    private val voices = container.voices
    private val llmModels = container.llmModels
    private val documents = container.documents
    private val settings = container.settings

    val documentState: StateFlow<DocumentState> = documents.state
    val libraryItems: StateFlow<List<LibraryItem>> = documents.libraryItems
    val playerState: StateFlow<PlayerState> = player.state
    val previewingVoice: StateFlow<VoiceRef?> = player.previewingVoice
    val packStates: StateFlow<Map<String, PackState>> = voices.states
    val llmStates: StateFlow<Map<String, LlmModelState>> = llmModels.states
    val deviceMemory: DeviceMemoryInfo = container.deviceMemory

    private val _activeLlmId = MutableStateFlow(settings.activeLlmId?.takeIf { llmModels.isInstalled(it) })
    val activeLlmId: StateFlow<String?> = _activeLlmId.asStateFlow()

    private val _preRenderWhileCharging = MutableStateFlow(settings.preRenderWhileCharging)
    val preRenderWhileCharging: StateFlow<Boolean> = _preRenderWhileCharging.asStateFlow()

    private val _audioCacheBytes = MutableStateFlow(player.audioCacheBytes())
    val audioCacheBytes: StateFlow<Long> = _audioCacheBytes.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    init {
        viewModelScope.launch {
            voices.states.collect { ensureUsableVoiceSelected() }
        }
        viewModelScope.launch {
            var previousMap: Map<String, LlmModelState> = llmModels.states.value
            llmModels.states.collect { map ->
                val current = _activeLlmId.value
                if (current != null && map[current] != LlmModelState.Installed) {
                    settings.activeLlmId = null
                    _activeLlmId.value = null
                }
                // Auto-activate a model right when its download finishes so users never miss tapping "Use model".
                val newlyInstalledId = map.entries.firstOrNull { (id, state) ->
                    state == LlmModelState.Installed && previousMap[id] is LlmModelState.Downloading
                }?.key
                if (newlyInstalledId != null) {
                    val profile = LocalLlmCatalog.byId(newlyInstalledId)
                    if (profile != null) {
                        settings.activeLlmId = profile.id
                        _activeLlmId.value = profile.id
                        _messages.tryEmit("${profile.name} is ready and active!")
                    }
                }
                previousMap = map
            }
        }
    }

    // --- Documents & Library -----------------------------------------------

    fun openDocument(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        documents.open(uri)
    }

    fun openSharedText(raw: String, subjectHint: String? = null) = documents.openSharedText(raw, subjectHint)
    fun openLibraryItem(item: LibraryItem) = documents.openLibraryItem(item)
    fun switchMode(mode: RewriteMode) = documents.switchMode(mode)
    fun toggleBookmark(segmentIndex: Int = player.state.value.index) = documents.toggleBookmark(segmentIndex)
    fun deleteLibraryItem(key: String) = documents.deleteLibraryItem(key)
    fun cancelProcessing() = documents.cancelProcessing()
    fun dismissDocumentError() = documents.dismissError()

    // --- Playback ----------------------------------------------------------

    fun togglePlayPause() {
        val wasActive = player.state.value.isActive
        player.togglePlayPause()
        if (!wasActive && player.state.value.hasSession) PlaybackService.start(getApplication())
    }

    fun stop() = player.stop()
    fun next() = player.next()
    fun previous() = player.previous()
    fun skipBy(deltaSentences: Int) = player.seekTo(player.state.value.index + deltaSentences)
    fun seekTo(index: Int) = player.seekTo(index)
    fun setSpeed(speed: Float) = player.setSpeed(speed)
    fun setVoice(voice: VoiceRef) = player.setVoice(voice)
    fun previewVoice(voice: VoiceRef) = player.previewVoice(voice)

    fun setPreRenderWhileCharging(enabled: Boolean) {
        settings.preRenderWhileCharging = enabled
        _preRenderWhileCharging.value = enabled
        AudioPreRenderJobService.schedule(getApplication(), enabled)
        _messages.tryEmit(
            if (enabled) "Will pre-render saved articles while charging (offline)"
            else "Background charging pre-render turned off",
        )
    }

    fun refreshAudioCacheBytes() {
        _audioCacheBytes.value = player.audioCacheBytes()
    }

    fun clearAudioCache() {
        player.clearAudioCache()
        _audioCacheBytes.value = 0L
        _messages.tryEmit("Cleared cached audio (voices & AI models kept)")
    }

    // --- On-Device LLMs ----------------------------------------------------

    fun downloadLlm(profile: LocalLlmProfile) {
        llmModels.download(profile)
        _messages.tryEmit("Downloading ${profile.name} (${profile.sizeLabel})…")
    }

    fun cancelLlmDownload(profile: LocalLlmProfile) = llmModels.cancel(profile.id)

    fun selectLlm(profile: LocalLlmProfile?) {
        val id = profile?.id?.takeIf { llmModels.isInstalled(it) }
        settings.activeLlmId = id
        _activeLlmId.value = id
        _messages.tryEmit(
            if (id != null) "Active AI Brain: ${profile.name}"
            else "Switched to Fast Built-in Rules (0 MB)",
        )
    }

    fun deleteLlm(profile: LocalLlmProfile) {
        if (_activeLlmId.value == profile.id) selectLlm(null)
        llmModels.delete(profile.id)
    }

    fun importLlm(uri: Uri, targetProfile: LocalLlmProfile = deviceMemory.recommendedProfile) {
        viewModelScope.launch {
            try {
                _messages.emit("Importing ${targetProfile.name}…")
                llmModels.importModelFile(uri, targetProfile)
                selectLlm(targetProfile)
                _messages.emit("Imported ${targetProfile.name}")
            } catch (e: Exception) {
                _messages.emit("Import failed: ${e.message}")
            }
        }
    }

    // --- Voices ------------------------------------------------------------

    fun installedVoices(): List<VoiceRef> = voices.installedVoices()
    fun download(pack: VoicePack) = voices.download(pack)
    fun cancelDownload(pack: VoicePack) = voices.cancel(pack.id)

    fun deleteVoice(pack: VoicePack) {
        player.onVoiceDeleted(pack.id)
        voices.delete(pack.id)
    }

    fun importVoice(uri: Uri) {
        viewModelScope.launch {
            try {
                _messages.emit("Importing voice… this can take a minute")
                val pack = voices.importArchive(uri)
                _messages.emit("Installed ${pack.title}")
            } catch (e: Exception) {
                _messages.emit("Import failed: ${e.message}")
            }
        }
    }

    private fun ensureUsableVoiceSelected() {
        val installed = voices.installedVoices()
        val current = player.state.value.voice
        if (current != null && current in installed) return
        val replacement = installed.firstOrNull { it == VoiceCatalog.DEFAULT } ?: installed.firstOrNull() ?: return
        player.setVoice(replacement)
    }
}
