package io.github.pdftts.playback

import io.github.pdftts.text.Segment

/**
 * One synthesis unit sent to the neural TTS engine.
 * For fast engines (Piper), each batch is a single sentence.
 * For heavier engines (Kokoro), short adjacent sentences are grouped up to ~240 chars
 * in steady-state playback so ONNX Runtime pays fixed per-call overhead far less often
 * (lower CPU usage and heat with identical audio quality).
 */
internal data class SegmentBatch(
    val startIndex: Int,
    val endIndex: Int,
    val endListIndex: Int,
    val joinedText: String,
    val endsParagraph: Boolean,
    val segmentCharLengths: List<Int>,
)

internal object TtsBatcher {
    const val KOKORO_MAX_CHARS = 160
    const val KOKORO_MAX_SEGMENTS = 2
    const val KOKORO_STEADY_MAX_CHARS = 240
    const val KOKORO_STEADY_MAX_SEGMENTS = 3

    /** Builds the next synthesis batch starting at list position [from]. */
    fun nextBatch(
        segments: List<Segment>,
        from: Int,
        enableBatching: Boolean,
        maxChars: Int = KOKORO_MAX_CHARS,
        maxSegments: Int = KOKORO_MAX_SEGMENTS,
    ): SegmentBatch? {
        val first = segments.getOrNull(from) ?: return null
        val singleThreshold = (maxChars * 0.7f).toInt().coerceAtLeast(110)
        if (!enableBatching || first.text.length >= singleThreshold) {
            return SegmentBatch(
                startIndex = first.index,
                endIndex = first.index,
                endListIndex = from,
                joinedText = first.text,
                endsParagraph = first.endsParagraph,
                segmentCharLengths = listOf(first.text.length.coerceAtLeast(1)),
            )
        }

        val picked = mutableListOf(first)
        var lastListIdx = from
        var totalChars = first.text.length
        var idx = from + 1
        while (idx < segments.size && picked.size < maxSegments) {
            val prev = picked.last()
            val candidate = segments[idx]
            if (candidate.page != first.page) break
            // Avoid merging across paragraph breaks unless the previous sentence is very short.
            if (prev.endsParagraph && prev.text.length >= 60) break
            val projected = totalChars + 1 + candidate.text.length
            if (projected > maxChars) break
            picked += candidate
            lastListIdx = idx
            totalChars = projected
            idx++
        }

        return SegmentBatch(
            startIndex = picked.first().index,
            endIndex = picked.last().index,
            endListIndex = lastListIdx,
            joinedText = picked.joinToString(" ") { it.text },
            endsParagraph = picked.last().endsParagraph,
            segmentCharLengths = picked.map { it.text.length.coerceAtLeast(1) },
        )
    }

    /** Splits a long seek target at a natural clause boundary so first audio starts sooner. */
    fun splitFirstClauseForFastSeek(text: String, maxFirstChars: Int = 95): Pair<String, String?> {
        val trimmed = text.trim()
        if (trimmed.length <= maxFirstChars) return trimmed to null
        val window = trimmed.substring(0, maxFirstChars.coerceAtMost(trimmed.length))
        val minClauseIdx = (maxFirstChars / 3).coerceAtLeast(18)
        val splitIdx = listOf("; ", ": ", " — ", ", ").mapNotNull { sep ->
            window.lastIndexOf(sep).takeIf { it >= minClauseIdx }?.let { it + sep.length }
        }.maxOrNull()
            ?: window.lastIndexOf(' ').takeIf { it >= minClauseIdx }?.let { it + 1 }
            ?: return trimmed to null
        val head = trimmed.substring(0, splitIdx).trim()
        val tail = trimmed.substring(splitIdx).trim()
        return if (head.length >= 16 && tail.length >= 12) head to tail else trimmed to null
    }

    /** Estimates proportionally distributed PCM frame offsets for each sentence inside a batch. */
    fun frameMarkersForBatch(
        batch: SegmentBatch,
        totalSamples: Int,
        baseFrame: Long,
    ): List<Pair<Int, Long>> {
        if (batch.segmentCharLengths.size <= 1 || totalSamples <= 0) {
            return listOf(batch.startIndex to baseFrame)
        }
        val totalChars = batch.segmentCharLengths.sum().coerceAtLeast(1)
        var acc = 0L
        return batch.segmentCharLengths.mapIndexed { offsetIdx, chars ->
            val marker = (batch.startIndex + offsetIdx) to (baseFrame + acc)
            acc += (totalSamples.toLong() * chars) / totalChars
            marker
        }
    }
}
