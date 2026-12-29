package io.github.pdftts.data

import android.content.Context
import androidx.core.content.edit
import io.github.pdftts.tts.VoiceRef

/**
 * Small persisted preferences: chosen voice, active on-device LLM id, speed,
 * last document, and reading positions.
 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var voice: VoiceRef?
        get() = VoiceRef.decode(prefs.getString(KEY_VOICE, null))
        set(value) = prefs.edit { putString(KEY_VOICE, value?.encode()) }

    /** Selected on-device LiteRT-LM model id, or null for fast built-in rules. */
    var activeLlmId: String?
        get() = prefs.getString(KEY_ACTIVE_LLM, null)
        set(value) = prefs.edit { putString(KEY_ACTIVE_LLM, value) }

    var speed: Float
        get() = prefs.getFloat(KEY_SPEED, 1.0f)
        set(value) = prefs.edit { putFloat(KEY_SPEED, value) }

    var lastDocument: Pair<String, String>?
        get() {
            val uri = prefs.getString(KEY_LAST_URI, null) ?: return null
            return uri to (prefs.getString(KEY_LAST_TITLE, null) ?: "Document")
        }
        set(value) = prefs.edit {
            putString(KEY_LAST_URI, value?.first)
            putString(KEY_LAST_TITLE, value?.second)
        }

    fun position(documentKey: String): Int = prefs.getInt(positionKey(documentKey), 0)

    fun savePosition(documentKey: String, segmentIndex: Int) =
        prefs.edit { putInt(positionKey(documentKey), segmentIndex) }

    /** Saved optimal ONNX thread count from the one-time per-device probe, or null if stale/unmeasured. */
    fun ttsThreads(engineName: String, expectedVersion: Int = 1): Int? {
        if (prefs.getInt("tts_threads_ver_$engineName", 1) != expectedVersion) return null
        return prefs.getInt("tts_threads_$engineName", -1).takeIf { it > 0 }
    }

    fun saveTtsThreads(engineName: String, threads: Int, version: Int = 1) =
        prefs.edit {
            putInt("tts_threads_$engineName", threads.coerceIn(1, 8))
            putInt("tts_threads_ver_$engineName", version)
        }

    /** Persisted sample rate for a voice pack so cached PCM plays without loading the native engine. */
    fun ttsSampleRate(packId: String): Int? =
        prefs.getInt("tts_sr_$packId", -1).takeIf { it > 0 }

    fun saveTtsSampleRate(packId: String, sampleRate: Int) {
        if (sampleRate > 0) prefs.edit { putInt("tts_sr_$packId", sampleRate) }
    }

    /** Offline Kokoro/Piper pre-rendering when plugged in (zero battery drain, no Wi-Fi needed). */
    var preRenderWhileCharging: Boolean
        get() = prefs.getBoolean(KEY_PRE_RENDER_CHARGING, true)
        set(value) = prefs.edit { putBoolean(KEY_PRE_RENDER_CHARGING, value) }

    private fun positionKey(documentKey: String) = "pos_" + documentKey.hashCode().toUInt().toString(16)

    private companion object {
        const val KEY_VOICE = "voice"
        const val KEY_ACTIVE_LLM = "active_llm"
        const val KEY_SPEED = "speed"
        const val KEY_LAST_URI = "last_uri"
        const val KEY_LAST_TITLE = "last_title"
        const val KEY_PRE_RENDER_CHARGING = "pre_render_while_charging"
    }
}
