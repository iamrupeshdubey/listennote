package io.github.pdftts.text

import android.app.ActivityManager
import android.content.Context

/** Controls how aggressively ListenNote rewrites a document before speaking it. */
enum class RewriteMode(val label: String, val subtitle: String) {
    SMART_FAST("Smart", "AI full-context cleanup & natural phrasing"),
    FULL_READ("Full", "Complete ad-free article · instant"),
    KEY_TAKEAWAYS("Briefing", "Short spoken AI summary"),
}

/** A detected heading inside a document for the Chapter Jump sheet. */
data class DocumentSection(
    val title: String,
    val segmentIndex: Int,
    val page: Int,
)

/**
 * Downloadable, unauthenticated on-device `.litertlm` model profile tuned to
 * a specific Android RAM class. All URLs point to open Hugging Face
 * `litert-community` releases (no token required).
 */
data class LocalLlmProfile(
    val id: String,
    val name: String,
    val tierLabel: String,
    val fileName: String,
    val downloadUrl: String,
    val downloadSizeMb: Int,
    val ramBudgetLabel: String,
    val minRecommendedRamGb: Int,
    val maxRecommendedRamGb: Int,
    val note: String,
) {
    val sizeLabel: String
        get() = if (downloadSizeMb >= 1000) String.format("%.1f GB", downloadSizeMb / 1024f) else "$downloadSizeMb MB"
}

data class DeviceMemoryInfo(
    val totalRamGb: Double,
    val isLowRamClass: Boolean,
    val tierName: String,
    val recommendedProfile: LocalLlmProfile,
)

object LocalLlmCatalog {
    val qwen3_06b = LocalLlmProfile(
        id = "qwen3-0.6b-int4",
        name = "Qwen 3 0.6B (INT4)",
        tierLabel = "Ultra-Lite · 2–4 GB RAM",
        fileName = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B-int4/resolve/main/qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",
        downloadSizeMb = 331,
        ramBudgetLabel = "~0.6 GB RAM",
        minRecommendedRamGb = 2,
        maxRecommendedRamGb = 4,
        note = "No-think fast model for budget phones & emulators. Smallest download.",
    )

    val qwen35_08b = LocalLlmProfile(
        id = "qwen3.5-0.8b-mixed",
        name = "Qwen 3.5 0.8B (4/8-bit)",
        tierLabel = "Student · 6 GB RAM",
        fileName = "Qwen3.5-0.8B_mixed48_h1024.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/main/Qwen3.5-0.8B_mixed48_h1024.litertlm",
        downloadSizeMb = 464,
        ramBudgetLabel = "~0.9 GB RAM",
        minRecommendedRamGb = 5,
        maxRecommendedRamGb = 7,
        note = "Safe daily driver for 6 GB phones. Unloads from RAM before TTS plays.",
    )

    val qwen3_17b = LocalLlmProfile(
        id = "qwen3-1.7b-int4",
        name = "Qwen 3 1.7B (INT4)",
        tierLabel = "Balanced · 8 GB RAM",
        fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
        downloadSizeMb = 932,
        ramBudgetLabel = "~1.4 GB RAM",
        minRecommendedRamGb = 8,
        maxRecommendedRamGb = 10,
        note = "Stronger math, code & summary quality tailored for 8 GB student phones.",
    )

    val gemma4_e2b = LocalLlmProfile(
        id = "gemma-4-e2b-it",
        name = "Gemma 4 E2B IT",
        tierLabel = "Flagship · 12 GB+ RAM",
        fileName = "gemma-4-E2B-it.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        downloadSizeMb = 2583,
        ramBudgetLabel = "~2.9 GB RAM",
        minRecommendedRamGb = 11,
        maxRecommendedRamGb = 64,
        note = "Proven fastest & best balance on flagship phones (mixed 2/4/8-bit + speculative decoding).",
    )

    val qwen35_4b = LocalLlmProfile(
        id = "qwen3.5-4b-mixed-int4",
        name = "Qwen 3.5 4B (INT4)",
        tierLabel = "Flagship Alt · 12 GB+ RAM",
        fileName = "Qwen3.5-4B_mixed_int4.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/main/Qwen3.5-4B_mixed_int4.litertlm",
        downloadSizeMb = 2627,
        ramBudgetLabel = "~3.4 GB RAM",
        minRecommendedRamGb = 11,
        maxRecommendedRamGb = 64,
        note = "Text-only 4B model with hybrid attention (experimental; slower than Gemma 4 E2B).",
    )

    val qwen35_2b = LocalLlmProfile(
        id = "qwen3.5-2b-int8",
        name = "Qwen 3.5 2B (INT8)",
        tierLabel = "Alt · 8–12 GB+ RAM",
        fileName = "Qwen3.5-2B_int8.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-2B/resolve/main/Qwen3.5-2B_int8.litertlm",
        downloadSizeMb = 2022,
        ramBudgetLabel = "~2.5 GB RAM",
        minRecommendedRamGb = 8,
        maxRecommendedRamGb = 64,
        note = "Text-only INT8 build — higher bandwidth per token, so can be slower than Gemma 4 E2B.",
    )

    val profiles = listOf(qwen3_06b, qwen35_08b, qwen3_17b, gemma4_e2b, qwen35_2b, qwen35_4b)

    fun byId(id: String?): LocalLlmProfile? = profiles.firstOrNull { it.id == id }

    /** Pure tier matcher (also directly unit-testable on JVM). */
    fun recommendForRamGb(totalGb: Double): LocalLlmProfile = when {
        totalGb < 4.8 -> qwen3_06b
        totalGb < 7.2 -> qwen35_08b
        totalGb < 10.5 -> qwen3_17b
        else -> gemma4_e2b
    }

    fun inspectDevice(context: Context): DeviceMemoryInfo {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val totalGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        val recommended = recommendForRamGb(totalGb)
        return DeviceMemoryInfo(
            totalRamGb = totalGb,
            isLowRamClass = totalGb < 7.2,
            tierName = recommended.tierLabel,
            recommendedProfile = recommended,
        )
    }
}

/** Output of rewriting a document, including which engine actually ran. */
data class RewriteResult(
    val segments: List<Segment>,
    val engineLabel: String,
    val usedLlm: Boolean,
)

/**
 * Pluggable seam for turning raw academic/technical segments into natural spoken
 * scripts. The concrete LiteRT-LM engine runs strictly in a Prepare -> Save -> Unload
 * burst so the LLM and Sherpa-ONNX TTS never share RAM on 6 GB phones.
 */
interface SpeechRewriter {
    val engineName: String
    fun cancelActive() {}
    suspend fun rewriteWithMeta(
        segments: List<Segment>,
        mode: RewriteMode,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onChunkReady: (partialSegments: List<Segment>, statusLabel: String) -> Unit = { _, _ -> },
    ): RewriteResult

    suspend fun rewriteSegments(
        segments: List<Segment>,
        mode: RewriteMode,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<Segment> = rewriteWithMeta(segments, mode, onProgress).segments
}

/**
 * Zero-download, ultra-fast rewriter using [FormulaAndCodeCleaner] and
 * extractive key-takeaway selection.
 */
class DeterministicSpeechRewriter : SpeechRewriter {
    override val engineName: String = "Fast Built-in Rules"

    override suspend fun rewriteWithMeta(
        segments: List<Segment>,
        mode: RewriteMode,
        onProgress: (done: Int, total: Int) -> Unit,
        onChunkReady: (partialSegments: List<Segment>, statusLabel: String) -> Unit,
    ): RewriteResult {
        val chosen = if (mode == RewriteMode.KEY_TAKEAWAYS) {
            selectKeyTakeaways(segments)
        } else {
            segments
        }
        val ordinalized = FormulaAndCodeCleaner.convertNumberedSegmentsForSpeech(chosen)
        val mapped = ordinalized.mapIndexed { idx, seg ->
            onProgress(idx + 1, ordinalized.size)
            // Always clean visual list markers, table pipes, citations, and math symbols while keeping every real sentence intact.
            val cleaned = FormulaAndCodeCleaner.cleanForSpeech(seg.text)
            seg.copy(index = idx, text = cleaned.ifBlank { seg.text })
        }
        return RewriteResult(segments = mapped, engineLabel = engineName, usedLlm = false)
    }

    internal fun selectKeyTakeaways(segments: List<Segment>): List<Segment> {
        val totalChars = segments.sumOf { it.text.length }
        if (segments.size < 6 || totalChars < 450) return segments
        val keywordSignals = listOf(
            "abstract", "conclusion", "summary", "in summary", "we show", "we propose",
            "we find", "results show", "key takeaway", "important", "therefore", "overall",
            "contribution", "outperforms", "demonstrate", "in this paper", "in this article",
            "takeaway", "tl;dr", "main finding", "significantly", "warned", "announced",
            "said", "according to", "officials", "however", "meanwhile",
        )
        val targetMax = when {
            segments.size <= 14 -> maxOf(4, (segments.size * 0.45f).toInt())
            else -> minOf(28, maxOf(8, (segments.size * 0.45f).toInt()))
        }
        val leadCount = if (segments.size <= 14) 2 else 3
        val tailCount = if (segments.size <= 14) 1 else 2

        val pickedIndices = linkedSetOf<Int>()
        for (i in 0 until minOf(leadCount, segments.size)) pickedIndices += i
        SectionDetector.detect(segments).take(8).forEach { pickedIndices += it.segmentIndex }
        segments.forEachIndexed { i, seg ->
            val lower = seg.text.lowercase()
            if (seg.text.length in 45..280 && keywordSignals.any { it in lower }) {
                pickedIndices += i
            }
        }
        for (i in maxOf(0, segments.size - tailCount) until segments.size) pickedIndices += i

        // Keep lead + tail even if keywords didn't match; trim strictly below full article length.
        val sorted = pickedIndices.sorted()
        val finalIndices = if (sorted.size > targetMax) {
            val head = sorted.take(maxOf(1, targetMax - 1))
            val last = sorted.last()
            (head + last).distinct().sorted()
        } else {
            sorted
        }
        return finalIndices.map { segments[it] }
    }
}

/** Detects likely section headings so students can jump directly to Abstract, Methods, Results, etc. */
object SectionDetector {
    private val commonHeadings = setOf(
        "abstract", "introduction", "background", "overview", "related work", "methodology",
        "method", "methods", "approach", "architecture", "design", "implementation",
        "experiment", "experiments", "evaluation", "results", "discussion", "limitations",
        "future work", "conclusion", "conclusions", "summary", "references", "acknowledgments",
        "acknowledgements", "appendix", "key takeaways", "getting started", "installation",
    )
    private val numberedHeading = Regex("""^\d+(?:\.\d+){0,2}\.?\s+[A-Z][A-Za-z0-9 ,:\-]{2,56}$""")

    fun detect(segments: List<Segment>): List<DocumentSection> {
        val out = mutableListOf<DocumentSection>()
        segments.forEach { seg ->
            val t = seg.text.trim().trimEnd(':', '.')
            if (t.length !in 3..64) return@forEach
            val lower = t.lowercase()
            val isHeading = lower in commonHeadings ||
                numberedHeading.matches(t) ||
                (t.length <= 42 && t == t.uppercase() && t.count(Char::isLetter) >= 4)
            if (isHeading && out.none { it.title.equals(t, ignoreCase = true) }) {
                out += DocumentSection(title = t, segmentIndex = seg.index, page = seg.page)
            }
        }
        return out
    }
}
