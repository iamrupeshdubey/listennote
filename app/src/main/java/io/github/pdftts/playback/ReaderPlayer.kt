package io.github.pdftts.playback

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import io.github.pdftts.data.Settings
import io.github.pdftts.text.Segment
import io.github.pdftts.text.SpeechNormalizer
import io.github.pdftts.tts.EngineType
import io.github.pdftts.tts.EspeakDataInstaller
import io.github.pdftts.tts.Phonemizer
import io.github.pdftts.tts.SpeechEngine
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef
import io.github.pdftts.tts.VoiceRepository
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class PlaybackStatus { IDLE, LOADING_VOICE, BUFFERING, PLAYING, PAUSED, FINISHED, ERROR }

data class PlayerState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    /** Segment being read (or that will be read next when idle/paused). */
    val index: Int = 0,
    val segmentCount: Int = 0,
    val speed: Float = 1.0f,
    val voice: VoiceRef? = null,
    val errorMessage: String? = null,
    /** Live smoothed real-time factor (synth time / audio duration). < 1.0 keeps up live. */
    val rtf: Float? = null,
    val slowVoiceHint: Boolean = false,
) {
    /** True while audio is (about to be) produced. */
    val isActive: Boolean
        get() = status == PlaybackStatus.LOADING_VOICE || status == PlaybackStatus.BUFFERING ||
            status == PlaybackStatus.PLAYING

    /** True while there is a playback session the user can resume (drives the notification). */
    val hasSession: Boolean get() = isActive || status == PlaybackStatus.PAUSED
}

/**
 * Reads a list of [Segment]s aloud. Single source of truth for playback; the
 * UI and [PlaybackService] only observe [state] and call the control methods.
 *
 * Pipeline (one coroutine "session" per play/seek/speed/voice change):
 *
 *   synth thread:  segment i → normalize → phonemize → neural TTS → PCM ─┐
 *                                                    bounded channel (look-ahead)
 *   main thread:   PCM → AudioTrack (non-blocking) ← position ticker ────┘
 *
 * - Synthesis runs up to [PREFETCH_SEGMENTS] sentences ahead of playback, which
 *   hides model latency and absorbs slow sentences.
 * - All model calls happen on ONE dedicated thread (the engine is not thread-safe).
 * - All state changes happen on the main thread, so no locking is needed.
 * - Speed/voice changes restart the session at the current sentence, so they
 *   take effect immediately instead of after the prefetched audio.
 *
 * All public methods must be called on the main thread.
 */
class ReaderPlayer(
    private val context: Context,
    private val voices: VoiceRepository,
    private val settings: Settings,
    private val scope: CoroutineScope, // main-thread scope
) {
    private val synthDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tts-synth").apply { priority = Thread.NORM_PRIORITY }
    }.asCoroutineDispatcher()
    private val powerManager: PowerManager? =
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val _state = MutableStateFlow(PlayerState(speed = settings.speed, voice = settings.voice))
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _previewingVoice = MutableStateFlow<VoiceRef?>(null)
    val previewingVoice: StateFlow<VoiceRef?> = _previewingVoice.asStateFlow()
    private var previewJob: Job? = null
    private var previewOutput: PcmAudioOutput? = null

    @Volatile private var segments: List<Segment> = emptyList()
    @Volatile private var streamingSegments = false
    @Volatile private var documentKey: String? = null
    private val audioCache = TtsAudioCache(diskDir = File(context.cacheDir, "tts_pcm"))
    private var session: Job? = null
    private var pausedReleaseJob: Job? = null
    private var output: PcmAudioOutput? = null
    private val paused = MutableStateFlow(false)
    private var pausedByFocusLoss = false

    // Owned by the synth thread.
    private var engine: SpeechEngine? = null
    @Volatile private var loadedPackId: String? = null
    @Volatile private var lastSampleRate: Int = 0
    @Volatile private var lastSampleRatePackId: String? = null

    private val focus = AudioFocusHelper(context, object : AudioFocusHelper.Listener {
        override fun onFocusLost(transient: Boolean) {
            if (_state.value.isActive) {
                pause()
                pausedByFocusLoss = transient
            }
        }

        override fun onFocusRegained() {
            if (pausedByFocusLoss && _state.value.status == PlaybackStatus.PAUSED) play()
            pausedByFocusLoss = false
        }
    })

    /** Current sentence, for the notification. */
    fun segmentText(index: Int): String? = segments.getOrNull(index)?.text

    /** Loads a new document (stops any current playback). */
    fun setDocument(key: String, newSegments: List<Segment>, startIndex: Int, isStreaming: Boolean = false) {
        cancelSession()
        focus.abandon()
        segments = newSegments
        streamingSegments = isStreaming
        documentKey = key
        _state.update {
            it.copy(
                status = PlaybackStatus.IDLE,
                index = startIndex.coerceIn(0, (newSegments.size - 1).coerceAtLeast(0)),
                segmentCount = newSegments.size,
                errorMessage = null,
                slowVoiceHint = false,
            )
        }
    }

    /** Progressively appends streamed LLM chunks without interrupting active playback. */
    fun updateStreamingSegments(key: String, updatedSegments: List<Segment>, isFinal: Boolean) {
        if (documentKey != key) return
        segments = updatedSegments
        streamingSegments = !isFinal
        _state.update { it.copy(segmentCount = updatedSegments.size) }
    }

    /** Guarantees [streamingSegments] is cleared even if streaming is cancelled or fails. */
    fun finishStreaming(key: String) {
        if (documentKey == key) streamingSegments = false
    }

    fun play() {
        val s = _state.value
        if (segments.isEmpty()) return
        when {
            s.status == PlaybackStatus.PAUSED && session?.isActive == true -> resume()
            s.status == PlaybackStatus.FINISHED -> startSession(0)
            !s.isActive -> startSession(s.index)
        }
    }

    fun pause() {
        if (!_state.value.isActive) return
        paused.value = true
        output?.pause()
        pausedByFocusLoss = false
        _state.update { it.copy(status = PlaybackStatus.PAUSED) }
        schedulePausedRelease()
    }

    fun togglePlayPause() = if (_state.value.isActive) pause() else play()

    /** Ends the session (releases audio focus and the notification) but keeps the reading position. */
    fun stop() {
        stopPreview()
        cancelSession()
        focus.abandon()
        _state.update {
            it.copy(
                status = if (it.status == PlaybackStatus.ERROR) PlaybackStatus.ERROR else PlaybackStatus.IDLE,
            )
        }
    }

    /** Plays (or toggles off) a short offline sample for any installed voice without changing the selected voice. */
    fun previewVoice(voiceRef: VoiceRef) {
        if (_previewingVoice.value == voiceRef) {
            stopPreview()
            return
        }
        val pack = VoiceCatalog.pack(voiceRef.packId) ?: return
        val speaker = VoiceCatalog.speaker(voiceRef) ?: return
        if (!voices.isInstalled(pack.id)) return

        // Stop active document playback or prior preview so only one engine/AudioTrack runs.
        if (_state.value.isActive) pause()
        stopPreview()

        val previous = previewJob
        _previewingVoice.value = voiceRef
        val shortName = speaker.name.substringAfter("· ").substringBefore(" (").trim()
        val sampleText = SpeechNormalizer.normalize("Hi! This is a quick preview of $shortName in ListenNote.")

        previewJob = scope.launch {
            previous?.cancelAndJoin()
            if (!focus.request()) {
                _previewingVoice.value = null
                return@launch
            }
            var out: PcmAudioOutput? = null
            try {
                val loaded = withContext(synthDispatcher) { obtainEngine(pack) }
                val pcm = withContext(synthDispatcher) {
                    loaded.synthesize(sampleText, voiceRef.speakerId, 1.0f)
                }
                if (pcm.isEmpty()) return@launch
                out = PcmAudioOutput(loaded.sampleRate)
                previewOutput = out
                out.play()
                val notPaused = MutableStateFlow(false)
                out.write(0, pcm, 0, notPaused)
                out.drain(notPaused)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Voice preview failed for $voiceRef", e)
            } finally {
                if (previewOutput === out) previewOutput = null
                out?.release()
                if (_previewingVoice.value == voiceRef) {
                    _previewingVoice.value = null
                }
            }
        }
    }

    fun stopPreview() {
        previewOutput?.pause()
        previewJob?.cancel()
        previewJob = null
        _previewingVoice.value = null
    }

    fun seekTo(index: Int) {
        if (segments.isEmpty()) return
        val target = index.coerceIn(0, segments.lastIndex)
        if (_state.value.isActive) {
            startSession(target, isSeek = true)
        } else {
            cancelSession()
            _state.update { it.copy(index = target, status = PlaybackStatus.IDLE, errorMessage = null) }
            savePosition(target)
        }
    }

    fun next() = seekTo(_state.value.index + 1)

    fun previous() = seekTo(_state.value.index - 1)

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        if (clamped == _state.value.speed) return
        settings.speed = clamped
        _state.update { it.copy(speed = clamped) }
        if (_state.value.isActive) startSession(_state.value.index)
    }

    fun setVoice(voice: VoiceRef) {
        if (voice == _state.value.voice) return
        settings.voice = voice
        _state.update { it.copy(voice = voice, errorMessage = null) }
        if (_state.value.isActive) startSession(_state.value.index)
    }

    /** Current persistent audio cache size in bytes (for the storage row in Voices & AI). */
    fun audioCacheBytes(): Long = audioCache.diskUsageBytes()

    /** Clears synthesized audio cache (keeps downloaded voices, LLMs, and saved text intact). */
    fun clearAudioCache() {
        audioCache.clearAll()
    }

    /** Frees native model + L1 RAM cache when idle in background (disk PCM cache stays warm). */
    fun releaseEngineIfIdle() {
        if (_state.value.hasSession) return
        audioCache.clearMemory()
        scope.launch(synthDispatcher) {
            engine?.release()
            engine = null
            loadedPackId = null
        }
    }

    /** Must be called when the voice files of [packId] are deleted. */
    fun onVoiceDeleted(packId: String) {
        if (_previewingVoice.value?.packId == packId) stopPreview()
        if (_state.value.voice?.packId == packId) stop()
        scope.launch(synthDispatcher) {
            if (engine?.pack?.id == packId) {
                engine?.release()
                engine = null
                loadedPackId = null
            }
        }
    }

    /**
     * Pre-renders individual sentences of [segs] into the persistent disk PCM cache
     * while the phone is charging. Reuses the single [synthDispatcher] and engine so
     * RAM never spikes, and stops immediately if playback starts, the charger is
     * unplugged ([shouldStop]), or the device reports severe thermal pressure.
     */
    suspend fun preRenderSegments(
        docKey: String,
        segs: List<Segment>,
        shouldStop: () -> Boolean,
    ): Int {
        val voice = settings.voice ?: return 0
        val pack = VoiceCatalog.pack(voice.packId) ?: return 0
        if (!voices.isInstalled(pack.id) || segs.isEmpty()) return 0
        val speed = settings.speed
        var rendered = 0
        for (seg in segs) {
            if (shouldStop() || _state.value.isActive) break
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE }
                    .getOrDefault(PowerManager.THERMAL_STATUS_NONE)
            } else {
                PowerManager.THERMAL_STATUS_NONE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
                Log.i(TAG, "Pre-render paused due to severe thermal status")
                break
            }
            val normalized = SpeechNormalizer.normalize(seg.text)
            if (normalized.isEmpty() || audioCache.hasCached(docKey, seg.index, normalized, voice, speed)) {
                continue
            }
            val ok = withContext(synthDispatcher) {
                if (shouldStop() || _state.value.isActive) return@withContext false
                runCatching {
                    val eng = obtainEngine(pack)
                    val samples = eng.synthesize(normalized, voice.speakerId, speed)
                    if (samples.isNotEmpty()) {
                        audioCache.put(docKey, seg.index, normalized, voice, speed, samples)
                        true
                    } else {
                        false
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Pre-render skipped segment ${seg.index} of $docKey", err)
                }.getOrDefault(false)
            }
            if (ok) {
                rendered++
                val breatherMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_MODERATE) 450L else 200L
                delay(breatherMs)
            }
        }
        return rendered
    }

    // ---------------------------------------------------------------------

    private fun resume() {
        if (!focus.request()) return
        cancelPausedRelease()
        paused.value = false
        output?.play()
        _state.update { it.copy(status = PlaybackStatus.PLAYING) }
    }

    private fun cancelSession() {
        cancelPausedRelease()
        session?.cancel()
        session = null
        paused.value = false
    }

    private fun schedulePausedRelease() {
        cancelPausedRelease()
        pausedReleaseJob = scope.launch {
            delay(PAUSED_ENGINE_RELEASE_MS)
            if (_state.value.status == PlaybackStatus.PAUSED && _previewingVoice.value == null) {
                audioCache.clearMemory()
                withContext(synthDispatcher) {
                    engine?.release()
                    engine = null
                    loadedPackId = null
                }
                Log.i(TAG, "Released idle TTS engine after ${PAUSED_ENGINE_RELEASE_MS / 1000}s paused")
            }
        }
    }

    private fun cancelPausedRelease() {
        pausedReleaseJob?.cancel()
        pausedReleaseJob = null
    }

    private fun startSession(from: Int, isSeek: Boolean = false) {
        val voice = _state.value.voice
        val pack = voice?.let { VoiceCatalog.pack(it.packId) }
        if (voice == null || pack == null || !voices.isInstalled(pack.id)) {
            fail("Choose an installed voice first (Voices screen).")
            return
        }
        if (!focus.request()) {
            fail("Another app is using audio (for example a phone call). Try again in a moment.")
            return
        }
        val previous = session
        cancelPausedRelease()
        stopPreview()
        // Mute immediately so old audio stops the instant the user drags the slider.
        output?.pause()
        paused.value = false
        pausedByFocusLoss = false
        val speed = _state.value.speed
        _state.update {
            it.copy(
                index = from,
                errorMessage = null,
                status = if (loadedPackId == pack.id) PlaybackStatus.BUFFERING else PlaybackStatus.LOADING_VOICE,
            )
        }
        session = scope.launch {
            previous?.cancelAndJoin() // make sure the old AudioTrack is released first
            runSession(from, pack, voice.speakerId, speed, isSeek = isSeek)
        }
    }

    private suspend fun runSession(
        from: Int,
        pack: VoicePack,
        speakerId: Int,
        speed: Float,
        isSeek: Boolean = false,
    ) {
        val docKey = documentKey
        val voiceRef = VoiceRef(pack.id, speakerId)
        val headSeg = segments.getOrNull(from)
        // Cache-first on BOTH Play and Seek: check disk/RAM on IO so we never touch
        // the native engine or block on synthDispatcher when audio is already cached.
        val cachedHead = if (docKey != null && headSeg != null) {
            withContext(Dispatchers.IO) {
                val normalized = SpeechNormalizer.normalize(headSeg.text)
                if (normalized.isNotEmpty()) {
                    audioCache.get(docKey, headSeg.index, normalized, voiceRef, speed)
                } else {
                    null
                }
            }
        } else {
            null
        }
        val hasCachedHead = cachedHead != null && cachedHead.isNotEmpty()

        val sessionSampleRate = if (hasCachedHead) {
            knownSampleRateFor(pack)
        } else {
            val loadedEngine = try {
                withContext(synthDispatcher) { obtainEngine(pack) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to load voice ${pack.id}", e)
                fail("Could not load the voice \"${pack.title}\". Try deleting and re-downloading it. (${e.message})")
                return
            }
            loadedEngine.sampleRate
        }

        val out = PcmAudioOutput(sessionSampleRate)
        output = out
        val paragraphPauseFrames = sessionSampleRate * PARAGRAPH_PAUSE_MS / 1000
        val useBatching = pack.engine == EngineType.KOKORO
        val startRtf = _state.value.rtf
        var smoothedRtf = startRtf
        try {
            coroutineScope {
                val chunks = Channel<SynthesizedSegment>(capacity = PREFETCH_SEGMENTS)
                val producerDone = AtomicBoolean(false) // set on the synth thread, read on main

                // Producer runs on IO so cached segments stream at ~0% CPU with zero native engine load.
                // It hops to synthDispatcher strictly on cache misses to load/invoke the engine lazily.
                launch(Dispatchers.IO) {
                    var nextListIndex = if (hasCachedHead) from + 1 else from
                    var firstAfterSeek = isSeek && !hasCachedHead
                    var producedBatches = if (hasCachedHead) 1 else 0
                    var streamWaitStartMs = 0L
                    while (true) {
                        // Stop burning CPU/heat the moment playback is paused once at least one chunk is ready.
                        if (paused.value && producedBatches > 0) {
                            paused.first { !it }
                        }
                        val snapshot = segments
                        val headSeg = snapshot.getOrNull(nextListIndex)
                        val headNorm = if (headSeg != null) SpeechNormalizer.normalize(headSeg.text) else null
                        val headCached = headSeg != null && docKey != null && !headNorm.isNullOrEmpty() &&
                            audioCache.hasCached(docKey, headSeg.index, headNorm, voiceRef, speed)
                        val steadyState = producedBatches >= 2 && pack.engine == EngineType.KOKORO
                        val batch = TtsBatcher.nextBatch(
                            snapshot,
                            nextListIndex,
                            // Prefer zero-CPU single-sentence cache hits (e.g. from charging pre-render) over re-synthesizing a merged batch.
                            enableBatching = useBatching && !firstAfterSeek && !headCached,
                            maxChars = if (steadyState) TtsBatcher.KOKORO_STEADY_MAX_CHARS else TtsBatcher.KOKORO_MAX_CHARS,
                            maxSegments = if (steadyState) TtsBatcher.KOKORO_STEADY_MAX_SEGMENTS else TtsBatcher.KOKORO_MAX_SEGMENTS,
                        )
                        if (batch == null) {
                            if (streamingSegments) {
                                val now = System.currentTimeMillis()
                                if (streamWaitStartMs == 0L) streamWaitStartMs = now
                                // Safety guard: never wait forever if a stream fails to send isFinal = true.
                                if (now - streamWaitStartMs > MAX_STREAM_WAIT_MS) {
                                    Log.w(TAG, "Timed out waiting for more streamed segments; ending stream cleanly.")
                                    streamingSegments = false
                                    break
                                }
                                delay(120)
                                continue
                            }
                            break
                        }
                        streamWaitStartMs = 0L
                        val splitSeek = if (firstAfterSeek && useBatching) {
                            val fastCap = if ((smoothedRtf ?: 0.7f) > 1.5f) 55 else 95
                            TtsBatcher.splitFirstClauseForFastSeek(batch.joinedText, maxFirstChars = fastCap)
                        } else {
                            null
                        }
                        firstAfterSeek = false
                        val splitTail = splitSeek?.second
                        if (splitSeek != null && splitTail != null) {
                            val startNs = System.nanoTime()
                            val headNorm = SpeechNormalizer.normalize(splitSeek.first)
                            val headPcm = if (headNorm.isNotEmpty()) {
                                withContext(synthDispatcher) {
                                    runCatching {
                                        obtainEngine(pack).synthesize(headNorm, voiceRef.speakerId, speed)
                                    }.getOrDefault(FloatArray(0))
                                }
                            } else {
                                FloatArray(0)
                            }
                            if (headPcm.isNotEmpty()) {
                                chunks.send(
                                    SynthesizedSegment(
                                        markers = listOf(batch.startIndex to 0L),
                                        samples = headPcm,
                                        silenceFrames = 0,
                                    ),
                                )
                            }
                            val tailNorm = SpeechNormalizer.normalize(splitTail)
                            val (tailPcm, engineRate) = if (tailNorm.isNotEmpty()) {
                                withContext(synthDispatcher) {
                                    runCatching {
                                        val eng = obtainEngine(pack)
                                        eng.synthesize(tailNorm, voiceRef.speakerId, speed) to eng.sampleRate
                                    }.getOrDefault(FloatArray(0) to sessionSampleRate)
                                }
                            } else {
                                FloatArray(0) to sessionSampleRate
                            }
                            chunks.send(
                                SynthesizedSegment(
                                    markers = listOf(batch.startIndex to 0L),
                                    samples = tailPcm,
                                    silenceFrames = if (batch.endsParagraph) paragraphPauseFrames else 0,
                                ),
                            )
                            // Cache the full combined seek sentence so revisiting it hits disk at ~0% CPU.
                            val fullNorm = if (batch.segmentCharLengths.size == 1) {
                                headNorm
                            } else {
                                SpeechNormalizer.normalize(batch.joinedText)
                            }
                            val combined = if (headPcm.isNotEmpty() && tailPcm.isNotEmpty()) {
                                FloatArray(headPcm.size + tailPcm.size).also {
                                    headPcm.copyInto(it, 0)
                                    tailPcm.copyInto(it, headPcm.size)
                                }
                            } else if (headPcm.isNotEmpty()) headPcm else tailPcm
                            if (fullNorm.isNotEmpty() && combined.isNotEmpty()) {
                                audioCache.put(docKey, batch.startIndex, fullNorm, voiceRef, speed, combined)
                            }
                            val elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000f
                            val audioSec = combined.size.toFloat() / engineRate.coerceAtLeast(1)
                            if (audioSec > 0.25f) {
                                val splitRtf = elapsedSec / audioSec
                                if (splitRtf.isFinite() && splitRtf > 0f) {
                                    val updatedRtf = smoothedRtf?.let { it * 0.6f + splitRtf * 0.4f } ?: splitRtf
                                    smoothedRtf = updatedRtf
                                    val slow = pack.engine == EngineType.KOKORO && updatedRtf > 0.95f
                                    scope.launch { _state.update { it.copy(rtf = updatedRtf, slowVoiceHint = slow) } }
                                }
                            }
                            producedBatches++
                            nextListIndex = batch.endListIndex + 1
                            continue
                        }
                        val (pcm, batchRtf, wasCacheHit) = synthesizeBatchLazily(
                            docKey,
                            pack,
                            sessionSampleRate,
                            batch,
                            voiceRef,
                            speed,
                            preNormalized = if (batch.segmentCharLengths.size == 1) headNorm else null,
                        )
                        if (batchRtf != null && batchRtf.isFinite() && batchRtf > 0f) {
                            val updatedRtf = smoothedRtf?.let { it * 0.6f + batchRtf * 0.4f } ?: batchRtf
                            smoothedRtf = updatedRtf
                            val slow = pack.engine == EngineType.KOKORO && updatedRtf > 0.95f
                            scope.launch {
                                _state.update { it.copy(rtf = updatedRtf, slowVoiceHint = slow) }
                            }
                        }
                        val markers = TtsBatcher.frameMarkersForBatch(batch, pcm.size, baseFrame = 0L)
                        chunks.send(
                            SynthesizedSegment(
                                markers = markers,
                                samples = pcm,
                                silenceFrames = if (batch.endsParagraph) paragraphPauseFrames else 0,
                            ),
                        )
                        producedBatches++
                        nextListIndex = batch.endListIndex + 1
                        // Let CPU boost clocks relax between background Kokoro syntheses once audio is buffered ahead.
                        if (!wasCacheHit && pack.engine == EngineType.KOKORO && producedBatches >= 2) {
                            val bufferedAheadSec = out.framesBuffered.toFloat() / sessionSampleRate.coerceAtLeast(1)
                            if (bufferedAheadSec >= 1.5f) {
                                val cooldownMs = thermalCooldownMs(smoothedRtf)
                                if (cooldownMs > 0L) delay(cooldownMs)
                            }
                        }
                    }
                    chunks.close()
                }.invokeOnCompletion { producerDone.set(true) }

                // Position ticker: pauses completely while playback is paused to avoid waking the CPU.
                val ticker = launch {
                    while (true) {
                        if (paused.value) {
                            _state.update { it.copy(status = PlaybackStatus.PAUSED) }
                            paused.first { !it }
                        }
                        val audible = out.audibleSegment()
                        _state.update { st ->
                            val status = when {
                                paused.value -> PlaybackStatus.PAUSED
                                out.framesBuffered > 0 -> PlaybackStatus.PLAYING
                                producerDone.get() -> st.status
                                st.status == PlaybackStatus.LOADING_VOICE && audible == null -> st.status
                                else -> PlaybackStatus.BUFFERING
                            }
                            st.copy(index = audible ?: st.index, status = status)
                        }
                        audible?.let(::savePosition)
                        delay(TICK_MS)
                    }
                }

                if (cachedHead != null && cachedHead.isNotEmpty()) {
                    val headPauseFrames = if (headSeg?.endsParagraph == true) paragraphPauseFrames else 0
                    if (paused.value) paused.first { !it }
                    out.play()
                    _state.update { it.copy(status = PlaybackStatus.PLAYING, index = from) }
                    out.writeBatch(listOf(from to 0L), cachedHead, headPauseFrames, paused)
                } else {
                    // On seeks, start playback right after the first clip arrives so scrubbing feels snappy.
                    val prebufferTargetFrames = if (pack.engine == EngineType.KOKORO && !isSeek) {
                        val rtfEst = startRtf ?: 0.75f
                        val targetSec = when {
                            rtfEst < 0.65f -> 3
                            rtfEst <= 0.95f -> 6
                            else -> 10
                        }
                        sessionSampleRate * targetSec
                    } else {
                        0
                    }
                    val maxPrebufferBatches = when {
                        isSeek -> 1
                        (startRtf ?: 0.75f) > 0.95f -> 3
                        else -> MAX_PREBUFFER_SEGMENTS
                    }
                    val initial = mutableListOf<SynthesizedSegment>()
                    var initialFrames = 0L
                    for (chunk in chunks) {
                        initial += chunk
                        initialFrames += chunk.samples.size + chunk.silenceFrames
                        if (initialFrames >= prebufferTargetFrames || initial.size >= maxPrebufferBatches) break
                    }

                    if (paused.value) paused.first { !it }
                    out.play()
                    for (chunk in initial) {
                        out.writeBatch(chunk.markers, chunk.samples, chunk.silenceFrames, paused)
                    }
                }
                for (chunk in chunks) {
                    out.writeBatch(chunk.markers, chunk.samples, chunk.silenceFrames, paused)
                }
                out.drain(paused)
                ticker.cancel()
            }
            // Reached the end of the document.
            focus.abandon()
            savePosition(0)
            _state.update { it.copy(status = PlaybackStatus.FINISHED, index = (segments.size - 1).coerceAtLeast(0)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Playback failed", e)
            focus.abandon()
            fail("Playback stopped: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (output === out) output = null
            out.release()
        }
    }

    private data class SynthBatchResult(val samples: FloatArray, val rtf: Float?, val fromCache: Boolean)

    /**
     * Serves cached PCM straight from RAM/disk on the caller (IO) thread, and hops to
     * [synthDispatcher] to lazily load/run the native engine ONLY on a cache miss.
     */
    private suspend fun synthesizeBatchLazily(
        docKey: String?,
        pack: VoicePack,
        sessionSampleRate: Int,
        batch: SegmentBatch,
        voiceRef: VoiceRef,
        speed: Float,
        preNormalized: String? = null,
    ): SynthBatchResult {
        val normalized = preNormalized ?: SpeechNormalizer.normalize(batch.joinedText)
        if (normalized.isEmpty()) return SynthBatchResult(FloatArray(0), null, fromCache = true)
        audioCache.get(docKey, batch.startIndex, normalized, voiceRef, speed)?.let {
            return SynthBatchResult(it, null, fromCache = true)
        }
        val result = try {
            withContext(synthDispatcher) {
                val eng = obtainEngine(pack)
                if (eng.sampleRate != sessionSampleRate) {
                    Log.w(TAG, "Lazy engine sampleRate ${eng.sampleRate} != cached rate $sessionSampleRate for ${pack.id}")
                }
                val startNs = System.nanoTime()
                val samples = eng.synthesize(normalized, voiceRef.speakerId, speed)
                val elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000f
                val audioSec = samples.size.toFloat() / eng.sampleRate.coerceAtLeast(1)
                val rtf = if (audioSec > 0.25f) elapsedSec / audioSec else null
                SynthBatchResult(samples, rtf, fromCache = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Skipping batch ${batch.startIndex}-${batch.endIndex} after synthesis error", e)
            return SynthBatchResult(FloatArray(0), null, fromCache = true)
        }
        if (result.samples.isNotEmpty()) {
            audioCache.put(docKey, batch.startIndex, normalized, voiceRef, speed, result.samples)
        }
        return result
    }

    private fun knownSampleRateFor(pack: VoicePack): Int = resolveSampleRate(
        inMemoryRate = if (lastSampleRatePackId == pack.id) lastSampleRate else 0,
        persistedRate = settings.ttsSampleRate(pack.id),
        engineType = pack.engine,
    )

    /** Computes a thermal-aware pause between background Kokoro batches when audio is already buffered. */
    private fun thermalCooldownMs(currentRtf: Float?): Long {
        val rtf = currentRtf ?: 0.7f
        // Never add cooldown when the phone is barely keeping up with real-time playback.
        if (rtf > 0.85f) return 0L
        val base = if (rtf < 0.55f) 100L else 40L
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE }
                .getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        } else {
            PowerManager.THERMAL_STATUS_NONE
        }
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_CRITICAL -> 900L
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_SEVERE -> 450L
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_MODERATE -> 250L
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermal >= PowerManager.THERMAL_STATUS_LIGHT -> 140L
            else -> base
        }
    }

    /** Runs on the synth thread. Loads (or reuses) the engine for [pack], probing efficient Kokoro threads once. */
    private fun obtainEngine(pack: VoicePack): SpeechEngine {
        engine?.let { current ->
            if (current.pack.id == pack.id) return current
            current.release()
            engine = null
            loadedPackId = null
        }
        Phonemizer.initialize(EspeakDataInstaller.ensureInstalled(context))
        val dir = voices.installDir(pack.id) ?: throw IOException("Voice is not installed")
        val savedThreads = settings.ttsThreads(pack.engine.name, SpeechEngine.THREAD_PROBE_VERSION)
        val loaded = if (savedThreads != null) {
            SpeechEngine.load(pack, dir, savedThreads)
        } else {
            loadAndProbeOptimalEngine(pack, dir)
        }
        return loaded.also {
            engine = it
            loadedPackId = pack.id
            lastSampleRate = it.sampleRate
            lastSampleRatePackId = pack.id
            settings.saveTtsSampleRate(pack.id, it.sampleRate)
        }
    }

    /**
     * One-time efficiency-first thread probe that starts on the recommended count
     * and stops immediately on slow CPUs (reusing the already-loaded engine to avoid
     * a 2-minute cold-start wait on budget phones).
     */
    private fun loadAndProbeOptimalEngine(pack: VoicePack, dir: File): SpeechEngine {
        val candidates = SpeechEngine.probeCandidates(pack.engine)
        val defaultThreads = SpeechEngine.recommendedThreads(pack.engine)
        if (candidates.size < 2) {
            return SpeechEngine.load(pack, dir, defaultThreads)
        }
        val probeText = "This quick check picks the smoothest setting for your phone."
        val speakerId = pack.speakers.firstOrNull()?.id ?: 0
        val measurements = mutableListOf<Pair<Int, Float>>()
        var lastLoaded: SpeechEngine? = null
        var lastLoadedThreads = -1
        for ((idx, threads) in candidates.withIndex()) {
            val probeEngine = runCatching { SpeechEngine.load(pack, dir, threads) }.getOrNull() ?: continue
            val rtf = runCatching {
                val t0 = System.nanoTime()
                val pcm = probeEngine.synthesize(probeText, speakerId, 1.0f)
                val elapsedSec = (System.nanoTime() - t0) / 1_000_000_000f
                val audioSec = pcm.size.toFloat() / probeEngine.sampleRate.coerceAtLeast(1)
                if (audioSec > 0.25f) elapsedSec / audioSec else Float.NaN
            }.getOrNull() ?: Float.NaN

            Log.i(TAG, "Kokoro efficiency probe: $threads threads -> RTF=${if (rtf.isFinite()) "%.2f".format(rtf) else "n/a"}")
            if (rtf.isFinite() && rtf > 0f) {
                measurements += threads to rtf
                // On slow/budget CPUs (e.g. Snapdragon 665), skip extra probes and reuse this engine immediately.
                if (idx == 0 && rtf > SpeechEngine.SLOW_CPU_EARLY_STOP_RTF) {
                    Log.i(TAG, "Kokoro slow CPU detected (RTF=${"%.2f".format(rtf)}); reusing $threads threads without extra probes")
                    settings.saveTtsThreads(pack.engine.name, threads, SpeechEngine.THREAD_PROBE_VERSION)
                    return probeEngine
                }
            }
            if (idx == candidates.lastIndex) {
                lastLoaded = probeEngine
                lastLoadedThreads = threads
            } else {
                probeEngine.release()
            }
        }
        val bestThreads = SpeechEngine.pickEfficientThreads(measurements, defaultThreads)
        Log.i(TAG, "Kokoro selected $bestThreads threads (target RTF <= ${SpeechEngine.EFFICIENT_RTF_TARGET})")
        settings.saveTtsThreads(pack.engine.name, bestThreads, SpeechEngine.THREAD_PROBE_VERSION)
        if (lastLoaded != null && lastLoadedThreads == bestThreads) return lastLoaded
        lastLoaded?.release()
        return SpeechEngine.load(pack, dir, bestThreads)
    }

    private fun fail(message: String) {
        _state.update { it.copy(status = PlaybackStatus.ERROR, errorMessage = message) }
    }

    private var lastSavedIndex = -1
    private fun savePosition(index: Int) {
        val key = documentKey ?: return
        if (index == lastSavedIndex) return
        lastSavedIndex = index
        settings.savePosition(key, index)
    }

    private class SynthesizedSegment(
        val markers: List<Pair<Int, Long>>,
        val samples: FloatArray,
        val silenceFrames: Int,
    )

    companion object {
        private const val TAG = "ReaderPlayer"
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        private const val PREFETCH_SEGMENTS = 3
        private const val MAX_PREBUFFER_SEGMENTS = 2
        private const val MAX_STREAM_WAIT_MS = 15_000L
        private const val PAUSED_ENGINE_RELEASE_MS = 120_000L
        private const val PARAGRAPH_PAUSE_MS = 350
        private const val TICK_MS = 150L

        internal fun resolveSampleRate(
            inMemoryRate: Int,
            persistedRate: Int?,
            engineType: EngineType,
        ): Int = when {
            inMemoryRate > 0 -> inMemoryRate
            persistedRate != null && persistedRate > 0 -> persistedRate
            engineType == EngineType.KOKORO -> 24_000
            else -> 22_050
        }
    }
}
