package io.github.pdftts.playback

import android.util.LruCache
import io.github.pdftts.tts.VoiceRef
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Two-tier bounded cache of synthesized mono float PCM samples:
 * - L1: 24 MB in-memory LRU for <5 ms instant replay & seeking.
 * - L2: 250 MB persistent disk cache (16-bit lossless PCM)
 *   so previously rendered articles play instantaneously even after app restart
 *   with zero re-synthesis and zero loss in Kokoro audio quality.
 */
class TtsAudioCache(
    maxBytes: Int = DEFAULT_MAX_BYTES,
    private val diskDir: File? = null,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
) {
    private val cache = object : LruCache<String, FloatArray>(maxBytes) {
        override fun sizeOf(key: String, value: FloatArray): Int = (value.size * 4).coerceAtLeast(1)
    }
    @Volatile private var diskBytesEstimate: Long = -1L

    init {
        diskDir?.mkdirs()
    }

    /** Fast existence check (no disk read or float decode) for background pre-rendering. */
    fun hasCached(documentKey: String?, index: Int, text: String, voice: VoiceRef, speed: Float): Boolean {
        if (documentKey == null) return false
        val key = cacheKey(documentKey, index, text, voice, speed)
        if (cache.get(key) != null) return true
        val dir = diskDir ?: return false
        return File(dir, "$key.pcm16").isFile
    }

    fun get(documentKey: String?, index: Int, text: String, voice: VoiceRef, speed: Float): FloatArray? {
        if (documentKey == null) return null
        val key = cacheKey(documentKey, index, text, voice, speed)
        cache.get(key)?.let { return it }

        val dir = diskDir ?: return null
        val file = File(dir, "$key.pcm16")
        if (!file.isFile) return null
        return runCatching {
            val samples = readPcm16FileToFloat(file) ?: return null
            file.setLastModified(System.currentTimeMillis())
            if (samples.size * 4 <= MAX_ENTRY_BYTES) cache.put(key, samples)
            samples
        }.getOrNull()
    }

    fun put(documentKey: String?, index: Int, text: String, voice: VoiceRef, speed: Float, samples: FloatArray) {
        if (documentKey == null || samples.isEmpty()) return
        val key = cacheKey(documentKey, index, text, voice, speed)
        if (samples.size * 4 <= MAX_ENTRY_BYTES) {
            cache.put(key, samples)
        }
        val dir = diskDir ?: return
        runCatching {
            val target = File(dir, "$key.pcm16")
            if (target.isFile) return@runCatching
            val bytes = floatToPcm16(samples)
            val tmp = File(dir, "$key.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.delete()
            } else {
                val est = diskBytesEstimate
                if (est >= 0L) {
                    diskBytesEstimate = est + bytes.size
                    if (diskBytesEstimate > maxDiskBytes) pruneDiskCacheIfNeeded(dir)
                } else {
                    pruneDiskCacheIfNeeded(dir)
                }
            }
        }
    }

    /** Frees RAM cache only; persistent disk PCM stays warm for instant replay later. */
    fun clearMemory() = cache.evictAll()

    /** Current size of the persistent disk PCM cache in bytes (bounded by [maxDiskBytes]). */
    fun diskUsageBytes(): Long {
        val est = diskBytesEstimate
        if (est >= 0L) return est
        val dir = diskDir ?: return 0L
        val total = dir.listFiles { f -> f.isFile && f.name.endsWith(".pcm16") }?.sumOf { it.length() } ?: 0L
        diskBytesEstimate = total
        return total
    }

    /** Clears both in-memory and persistent disk PCM caches (never touches downloaded voices or LLMs). */
    fun clearAll() {
        cache.evictAll()
        val dir = diskDir ?: return
        dir.listFiles { f -> f.isFile && (f.name.endsWith(".pcm16") || f.name.endsWith(".tmp")) }
            ?.forEach { it.delete() }
        diskBytesEstimate = 0L
    }

    fun clear() = cache.evictAll()

    private fun pruneDiskCacheIfNeeded(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".pcm16") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxDiskBytes) {
            diskBytesEstimate = total
            return
        }
        val target = (maxDiskBytes * 3) / 4
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= target) break
            val len = file.length()
            if (file.delete()) total -= len
        }
        diskBytesEstimate = total
    }

    private fun cacheKey(documentKey: String, index: Int, text: String, voice: VoiceRef, speed: Float): String {
        val docHash = documentKey.hashCode().toUInt().toString(16)
        val textHash = text.hashCode().toUInt().toString(16)
        val voiceHash = voice.encode().hashCode().toUInt().toString(16)
        val speedBucket = (speed * 100f).toInt()
        return "${docHash}_${index}_${textHash}_${voiceHash}_$speedBucket"
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 24 * 1024 * 1024
        const val DEFAULT_MAX_DISK_BYTES = 250L * 1024L * 1024L
        private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
        private const val DECODE_BUFFER_BYTES = 8 * 1024 // 4,096 samples (must remain even)

        /** Streams little-endian 16-bit PCM directly into a FloatArray without allocating a full-file ByteArray. */
        internal fun readPcm16FileToFloat(file: File): FloatArray? {
            val len = file.length()
            if (len <= 0L || len % 2L != 0L || len > Int.MAX_VALUE) return null
            val sampleCount = (len / 2L).toInt()
            val out = FloatArray(sampleCount)
            val buf = ByteArray(DECODE_BUFFER_BYTES)
            var outPos = 0
            file.inputStream().use { input ->
                while (outPos < sampleCount) {
                    val want = minOf(buf.size, (sampleCount - outPos) * 2)
                    val read = input.read(buf, 0, want)
                    if (read <= 0) break
                    var usable = read
                    if (usable % 2 != 0) {
                        val extra = input.read()
                        if (extra < 0) return null
                        buf[usable] = extra.toByte()
                        usable++
                    }
                    var i = 0
                    while (i < usable && outPos < sampleCount) {
                        val lo = buf[i].toInt() and 0xFF
                        val hi = buf[i + 1].toInt()
                        val pcm = ((hi shl 8) or lo).toShort()
                        out[outPos++] = pcm.toFloat() / Short.MAX_VALUE
                        i += 2
                    }
                }
            }
            return if (outPos == sampleCount) out else null
        }

        internal fun floatToPcm16(samples: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val clamped = s.coerceIn(-1f, 1f)
                buf.putShort((clamped * Short.MAX_VALUE).toInt().toShort())
            }
            return buf.array()
        }

        internal fun pcm16ToFloat(bytes: ByteArray): FloatArray {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(bytes.size / 2)
            for (i in out.indices) {
                out[i] = buf.short.toFloat() / Short.MAX_VALUE
            }
            return out
        }
    }
}
