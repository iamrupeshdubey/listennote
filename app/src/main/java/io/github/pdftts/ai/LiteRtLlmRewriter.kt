package io.github.pdftts.ai

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.ThinkingConfig
import io.github.pdftts.data.Settings
import io.github.pdftts.text.DeterministicSpeechRewriter
import io.github.pdftts.text.FormulaAndCodeCleaner
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.text.RewriteMode
import io.github.pdftts.text.RewriteResult
import io.github.pdftts.text.Segment
import io.github.pdftts.text.SpeechRewriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reusable narrator guidelines tuned for both small (0.6B–0.8B) and larger
 * (1.7B–E2B) on-device models so output is clean, natural, and audio-ready.
 */
object NarratorGuidelines {
    val CHUNK_POLISH_PROMPT = """
        You are ListenNote, an expert audiobook script adapter preparing written articles, notes, and PDFs for students listening strictly with earbuds and eyes closed.
        Adapt the passage below so a listener who CANNOT see the screen understands every idea, step, and comparison effortlessly just by listening.
        Rules:
        1. PRESERVE all real facts, arguments, numbers, quotes, and meaning. Do not invent facts or summarize away real content.
        2. WRITE FOR THE EAR: use warm, natural spoken English with clear transitions, varied sentence rhythm, and clean punctuation. Never sound like raw web text or slide bullets.
        3. CONVERT VISUAL LISTS & STRUCTURE: replace numbered lists (1., 2., 3., Step 1:) and bullet points with natural spoken transitions like "First, ...", "Second, ...", "Next, ...", "Then, ...", and "Finally, ...". Smooth headings into brief spoken topic cues.
        4. MAKE IT EYES-FREE: turn table rows or key-value specs (like "Latency: 12ms | RAM: 4GB") into complete spoken sentences. Avoid visual pointers like "see below", "table above", "chart on the right", or "click here"—state the meaning directly instead.
        5. SPEAK TECHNICAL CONTENT CLEARLY: spell out awkward abbreviations, units, ranges ("2 to 4 gigabytes"), math/LaTeX/Greek symbols/Big-O, and briefly explain raw code in plain English instead of reading punctuation.
        6. REMOVE non-story chrome: photo/wire credits (Reuters, AP, Getty), timestamps, subscribe/newsletter prompts (including "Thanks for reading"), "Also read" / "Next read" lines, cookie notices, and bracketed citations like [12]. If the whole chunk is junk, reply with exactly: SKIP
        7. OUTPUT only the clean spoken audiobook script. No markdown, no bullet symbols, no numbered prefixes (1., 2.), no stage directions like [pause], and no labels like "Rewritten:".
        Examples:
        - Input: "1. Open settings. 2. Pick a voice. 3. Press play."
          Output: "First, open settings. Second, pick a voice. Finally, press play."
        - Input: "Performance | Latency: 12ms | RAM: 4GB (see chart below)"
          Output: "On performance, latency stays around 12 milliseconds while using 4 gigabytes of RAM."
    """.trimIndent()

    /** Short prompt tuned for 0.6B–0.8B models on budget CPUs (~75 tokens vs ~350) so prefill never triggers the 45s watchdog. */
    val COMPACT_CHUNK_POLISH_PROMPT = """
        Rewrite this text for natural earbud listening. Keep every fact, date, and meaning.
        Rewrite numbered lists as First, Second, Finally. Keep normal paragraphs natural.
        Turn bullets and tables into plain sentences; drop links, "Also read", promo labels, and [12].
        Output only the clean spoken text with no markdown or labels. Reply SKIP only for pure junk.
    """.trimIndent()

    val BRIEFING_SUMMARY_PROMPT = """
        You are ListenNote, an engaging audiobook host creating a crisp, eyes-free spoken briefing for students listening with earbuds who cannot see the page.
        Summarize the full text below into a cohesive audiobook-style briefing (6 to 10 smooth, natural spoken sentences).
        Rules:
        1. IGNORE all site chrome: subscribe or newsletter banners, "Thanks for reading", ads, photo/wire credits, dates, and bracketed citations like [12].
        2. MAKE IT SELF-CONTAINED BY EAR: explain the main topic, key findings, steps, important context, and takeaway clearly for a listener who cannot see any charts, tables, or screen text.
        3. USE SPOKEN FLOW: replace numbered lists or bullets with smooth transitions like "First,", "Second,", "Next,", and "Finally,". Explain formulas, tables, units, and technical terms in natural everyday English.
        4. OUTPUT only the spoken briefing as flowing sentences. No markdown, no bullets, no numbered prefixes, no headings, no stage directions, and no intro filler like "Here is a summary".
    """.trimIndent()

    /** Short briefing prompt tuned for 0.6B–0.8B models on budget CPUs so summary finishes well inside the watchdog. */
    val COMPACT_BRIEFING_SUMMARY_PROMPT = """
        Give a short, eyes-free spoken summary (4 to 6 smooth sentences) of the article for someone listening with earbuds.
        Keep key facts and numbers. Use spoken flow ("First,", "Second,", "Finally,") instead of lists or bullets.
        Ignore ads, links, "More from", and photo credits. Output only the summary.
    """.trimIndent()

    /** True when the model replied with SKIP to drop pure boilerplate. */
    fun isSkipResponse(reply: String?): Boolean {
        if (reply.isNullOrBlank()) return false
        val clean = reply.trim().trim('"', '\'', '.', '!').uppercase()
        return clean == "SKIP" || clean == "[SKIP]"
    }

    private val markdownBulletRegex = Regex("""^\s*[-*•]\s+""", RegexOption.MULTILINE)
    private val leakedHeaderLineRegex = Regex(
        """^\s*(?:listen\s*note|audiobook\s*script|script|narration|rewritten|summary|here\s+is\s+(?:the|a)\s+(?:summary|briefing|script))\s*[:—-]*\s*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )
    private val leakedInlinePrefixRegex = Regex(
        """^(?:listen\s*note|audiobook\s*script|script|narration|rewritten|summary|here\s+is\s+(?:the|a)\s+(?:summary|briefing|script))\s*:\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val stageTagRegex = Regex(
        """\[\s*(?:(?:start|end)\s+of\b[^]]*|pause|beat|silence|music|sfx|tone\b[^]]*|narrator\b[^]]*|voice\b[^]]*)\s*]""",
        RegexOption.IGNORE_CASE,
    )
    private val leakedPromptSentenceRegex = Regex(
        """(?:^|\s)(?:only\s+for\s+numbered\s+lists\b[^.!?]*[.!?]?|do\s+not\s+add\s+["']?first,?\b[^.!?]*[.!?]?|adapt\s+this\s+text\s+for\s+eyes-free\b[^.!?]*[.!?]?|rewrite\s+(?:this\s+text\s+for\s+natural|lists\s+as\s+first)\b[^.!?]*[.!?]?|output\s+only\s+(?:clean\s+spoken|the\s+clean\s+spoken)\b[^.!?]*[.!?]?|if\s+the\s+whole\s+chunk\s+is\s+junk\b[^.!?]*[.!?]?|reply\s+skip\s+only\s+for\s+pure\s+junk\b[^.!?]*[.!?]?|keep\s+normal\s+paragraphs\s+natural\b[^.!?]*[.!?]?|turn\s+bullets\s+and\s+table(?:s|\s+rows)\s+into\s+plain\s+sentences\b[^.!?]*[.!?]?)""",
        RegexOption.IGNORE_CASE,
    )
    private val orphanQuoteRegex = Regex("""["']\s*["']""")
    private val multiSpaceCleanupRegex = Regex("""\s+""")

    /** Strips accidental markdown fences, leaked labels, echoed prompt rules, stage tags, and raw numbered list markers. */
    fun cleanModelOutput(raw: String): String {
        var t = raw.trim()
        t = stageTagRegex.replace(t, "")
        t = leakedHeaderLineRegex.replace(t, "")
        t = leakedInlinePrefixRegex.replace(t.trim(), "")
        t = markdownBulletRegex.replace(t, "")
        t = leakedPromptSentenceRegex.replace(t, " ")
        t = orphanQuoteRegex.replace(t, "")
        t = FormulaAndCodeCleaner.convertNumberedMarkersForSpeech(t)
        t = t.replace("**", "").replace("__", "").replace("`", "")
        return t.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            .let { multiSpaceCleanupRegex.replace(it, " ").trim() }
    }

    /**
     * Safety net for Smart mode: rejects accidental summarization or truncation
     * (like a small model dropping the opening sentence) so real content stays intact.
     */
    fun acceptPolishedChunk(original: String, reply: String?): String? {
        if (reply.isNullOrBlank()) return original
        if (isSkipResponse(reply)) {
            // Only allow SKIP on short suspicious chunks; never drop a substantial story chunk.
            return if (original.length <= 220) null else original
        }
        val cleaned = cleanModelOutput(reply)
        val minKeep = (original.length * 0.72f).toInt().coerceAtLeast(20)
        val maxExpand = original.length * 3 + 160
        return if (cleaned.length in minKeep..maxExpand) cleaned else original
    }
}

/**
 * On-device LiteRT-LM [SpeechRewriter].
 *
 * - **Smart mode:** Actually polishes chunks of the article/PDF with the active
 *   LLM so phrasing sounds natural and leftover junk disappears (unloads from RAM
 *   before TTS starts!).
 * - **Briefing mode:** Produces a real cohesive spoken summary from the active LLM.
 * - **Full mode:** Verbatim text with instant deterministic rules (0 LLM wait).
 */
class LiteRtLlmRewriter(
    private val models: LocalLlmRepository,
    private val settings: Settings,
    private val fallback: DeterministicSpeechRewriter = DeterministicSpeechRewriter(),
    private val cacheDirPath: String? = null,
) : SpeechRewriter {

    // Ensures only ONE native LiteRT-LM engine ever touches GPU/CPU at a time.
    private val engineMutex = Mutex()
    @Volatile private var activeConversation: Conversation? = null
    @Volatile private var cancelRequested = false

    override val engineName: String
        get() = activeProfile()?.name ?: fallback.engineName

    override fun cancelActive() {
        cancelRequested = true
        runCatching { activeConversation?.cancelProcess() }
    }

    fun activeProfile() = settings.activeLlmId
        ?.takeIf { models.isInstalled(it) }
        ?.let { LocalLlmCatalog.byId(it) }

    override suspend fun rewriteWithMeta(
        segments: List<Segment>,
        mode: RewriteMode,
        onProgress: (done: Int, total: Int) -> Unit,
        onChunkReady: (partialSegments: List<Segment>, statusLabel: String) -> Unit,
    ): RewriteResult = withContext(Dispatchers.IO) {
        if (mode == RewriteMode.FULL_READ) {
            return@withContext fallback.rewriteWithMeta(segments, mode, onProgress)
        }
        val profile = activeProfile()
            ?: return@withContext fallback.rewriteWithMeta(segments, mode, onProgress)

        val modelPath = models.modelFile(profile).absolutePath
        cancelRequested = false
        engineMutex.withLock {
            if (cancelRequested) {
                return@withContext fallback.rewriteWithMeta(segments, mode, onProgress)
            }
            Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
            // On compact models (< 600 MB, e.g. Qwen 3 0.6B on 4 GB phones), prefer CPU first to avoid
            // slow OpenCL shader compilation / 45 s GPU timeouts; keep GPU first on larger flagship models.
            val backends = if (profile.downloadSizeMb < 600) {
                listOf("CPU" to Backend.CPU(), "GPU" to Backend.GPU())
            } else {
                listOf("GPU" to Backend.GPU(), "CPU" to Backend.CPU())
            }
            val shortName = profile.name
                .replace(" (INT4)", "")
                .replace(" (INT8)", "")
                .replace(" (4/8-bit)", "")
            var lastThrowable: Throwable? = null
            for ((backendLabel, backend) in backends) {
                if (cancelRequested) break
                try {
                    val engineConfig = EngineConfig(
                        modelPath = modelPath,
                        backend = backend,
                        cacheDir = cacheDirPath,
                    )
                    Engine(engineConfig).use { engine ->
                        engine.initialize()
                        if (cancelRequested) return@withContext fallback.rewriteWithMeta(segments, mode, onProgress)
                        val displayName = "$shortName · $backendLabel"
                        val result = when (mode) {
                            RewriteMode.SMART_FAST -> {
                                val (rewritten, succeeded, lastErr) = polishChunksWithLlm(
                                    engine,
                                    segments,
                                    profile.downloadSizeMb >= 1500,
                                    displayName,
                                    onProgress,
                                    onChunkReady,
                                )
                                if (succeeded > 0) {
                                    RewriteResult(segments = rewritten, engineLabel = displayName, usedLlm = true)
                                } else {
                                    lastThrowable = lastErr
                                    Log.w(TAG, "Smart mode produced 0 accepted LLM chunks for ${profile.id} ($backendLabel): ${formatError(lastErr)}")
                                    null
                                }
                            }
                            RewriteMode.KEY_TAKEAWAYS -> {
                                val (summary, ok, lastErr) = buildBriefingSummary(engine, segments, profile.downloadSizeMb >= 1500, onProgress)
                                if (ok) {
                                    RewriteResult(segments = summary, engineLabel = displayName, usedLlm = true)
                                } else {
                                    lastThrowable = lastErr
                                    Log.w(TAG, "Briefing mode fell back for ${profile.id} ($backendLabel): ${formatError(lastErr)}")
                                    null
                                }
                            }
                            RewriteMode.FULL_READ -> fallback.rewriteWithMeta(segments, mode, onProgress)
                        }
                        if (result != null) return@withContext result
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastThrowable = e
                    Log.w(TAG, "LiteRT-LM failed on $backendLabel for ${profile.id}: ${e.message}", e)
                }
                // Don't double a 60s+ wait by retrying GPU/CPU after a watchdog timeout or user cancel.
                if (cancelRequested || isTimeoutError(lastThrowable)) break
            }
            val detail = formatError(lastThrowable) ?: "unknown error"
            val fb = fallback.rewriteWithMeta(segments, mode, onProgress)
            fb.copy(
                engineLabel = "Built-in Rules (LLM fallback: $detail)",
                usedLlm = false,
            )
        }
    }

    private fun isTimeoutError(t: Throwable?): Boolean {
        val msg = t?.message ?: return false
        return msg.contains("timed out", ignoreCase = true) || msg.contains("CANCELLED", ignoreCase = true)
    }

    private fun formatError(t: Throwable?): String? {
        if (t == null) return null
        val name = t.javaClass.simpleName
        val msg = t.message?.let { whitespaceCollapseRegex.replace(it, " ") }?.trim()?.take(90)
        return if (!msg.isNullOrEmpty() && !msg.equals(name, ignoreCase = true)) "$name: $msg" else name
    }

    private data class PolishOutcome(val segments: List<Segment>, val llmSuccessCount: Int, val lastError: Throwable?)
    private data class BriefingOutcome(val segments: List<Segment>, val usedLlm: Boolean, val lastError: Throwable?)

    private suspend fun polishChunksWithLlm(
        engine: Engine,
        segments: List<Segment>,
        isLargeModel: Boolean,
        displayName: String,
        onProgress: (done: Int, total: Int) -> Unit,
        onChunkReady: (partialSegments: List<Segment>, statusLabel: String) -> Unit,
    ): PolishOutcome = coroutineScope {
        val ordinalizedSegments = FormulaAndCodeCleaner.convertNumberedSegmentsForSpeech(segments)
        // For typical articles, send the whole text in 1 pass when it fits inside maxOutTokens headroom.
        // Use tighter chunks on compact models (0.6B–0.8B) so CPU prefill + decode finish well inside the 45s watchdog.
        val totalCleanChars = ordinalizedSegments.sumOf { it.text.length }
        val singleShotLimit = if (isLargeModel) 3_200 else 600
        val targetChars = if (isLargeModel) 1_100 else 320
        val maxLlmChunks = if (isLargeModel) 8 else 6
        val maxTokenCeiling = if (isLargeModel) 1_280 else 420

        val chunks = mutableListOf<List<Segment>>()
        if (totalCleanChars <= singleShotLimit) {
            chunks += ordinalizedSegments
        } else {
            val current = mutableListOf<Segment>()
            var currentLen = 0
            for (seg in ordinalizedSegments) {
                current += seg
                currentLen += seg.text.length
                if (currentLen >= targetChars && seg.endsParagraph) {
                    chunks += current.toList()
                    current.clear()
                    currentLen = 0
                }
            }
            if (current.isNotEmpty()) chunks += current.toList()
        }

        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(
                if (isLargeModel) NarratorGuidelines.CHUNK_POLISH_PROMPT
                else NarratorGuidelines.COMPACT_CHUNK_POLISH_PROMPT,
            ),
            thinkingConfig = ThinkingConfig(enableThinking = false),
        )
        val out = mutableListOf<Segment>()
        var llmSuccessCount = 0
        var lastError: Throwable? = null

        val totalLlmChunks = minOf(chunks.size, maxLlmChunks)
        chunks.forEachIndexed { chunkIdx, chunk ->
            ensureActive()
            val shouldRunLlm = chunkIdx < maxLlmChunks
            if (shouldRunLlm) onProgress(chunkIdx + 1, totalLlmChunks)
            val joined = chunk.joinToString(" ") { FormulaAndCodeCleaner.cleanForSpeech(it.text) }.trim()
            if (joined.isBlank()) return@forEachIndexed

            val polishedText = if (shouldRunLlm) {
                val maxOutTokens = ((joined.length / 3.0f) + 160).toInt().coerceIn(220, maxTokenCeiling)
                val replyResult = runCatching {
                    sendWithTimeout(engine, convConfig, joined, maxOutTokens, CHUNK_TIMEOUT_MS)
                }
                ensureActive()
                val reply = replyResult.getOrElse { err ->
                    lastError = err
                    Log.w(TAG, "Chunk ${chunkIdx + 1}/${chunks.size} LLM call failed", err)
                    null
                }
                if (reply != null && reply.isNotBlank()) {
                    val accepted = NarratorGuidelines.acceptPolishedChunk(joined, reply)
                    if (accepted == null) {
                        llmSuccessCount++
                        return@forEachIndexed
                    }
                    val cleanedReply = NarratorGuidelines.cleanModelOutput(reply)
                    if (accepted == cleanedReply) llmSuccessCount++
                    accepted
                } else {
                    joined
                }
            } else {
                joined
            }

            // Split the polished chunk back into sentence segments for accurate highlighting & seeking.
            val sentences = polishedText
                .split(sentenceSplitRegex)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val page = chunk.first().page
            sentences.forEachIndexed { sIdx, sentence ->
                out += Segment(
                    index = out.size,
                    text = sentence,
                    page = page,
                    endsParagraph = sIdx == sentences.lastIndex,
                )
            }
            // Stream multi-chunk Smart mode output only once at least one real LLM chunk succeeded.
            if (shouldRunLlm && totalLlmChunks > 1 && out.isNotEmpty() && chunkIdx < totalLlmChunks - 1 && llmSuccessCount > 0) {
                onChunkReady(out.toList(), "$displayName · ${chunkIdx + 1}/$totalLlmChunks")
            }
        }
        PolishOutcome(
            segments = if (out.isEmpty()) fallback.rewriteSegmentsBlocking(segments) else out,
            llmSuccessCount = llmSuccessCount,
            lastError = lastError,
        )
    }

    private suspend fun buildBriefingSummary(
        engine: Engine,
        segments: List<Segment>,
        isLargeModel: Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ): BriefingOutcome {
        val maxInput = if (isLargeModel) 5_000 else 1_600
        val sourceBuilder = StringBuilder(minOf(maxInput, 512))
        for (seg in FormulaAndCodeCleaner.convertNumberedSegmentsForSpeech(segments)) {
            if (sourceBuilder.length >= maxInput) break
            val cleanedSeg = FormulaAndCodeCleaner.cleanForSpeech(seg.text)
            if (cleanedSeg.isEmpty()) continue
            if (sourceBuilder.isNotEmpty()) sourceBuilder.append(' ')
            sourceBuilder.append(cleanedSeg)
        }
        val sourceText = if (sourceBuilder.length > maxInput) sourceBuilder.substring(0, maxInput) else sourceBuilder.toString()
        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(
                if (isLargeModel) NarratorGuidelines.BRIEFING_SUMMARY_PROMPT
                else NarratorGuidelines.COMPACT_BRIEFING_SUMMARY_PROMPT,
            ),
            thinkingConfig = ThinkingConfig(enableThinking = false),
        )
        onProgress(1, 2)
        val maxOut = if (isLargeModel) 512 else 240
        val replyResult = runCatching {
            sendWithTimeout(engine, convConfig, sourceText, maxOutputTokens = maxOut, timeoutMs = BRIEFING_TIMEOUT_MS)
        }
        onProgress(2, 2)
        val raw = replyResult.getOrElse { err ->
            Log.w(TAG, "Briefing LLM call failed", err)
            return BriefingOutcome(emptyList(), usedLlm = false, lastError = err)
        }
        val cleaned = NarratorGuidelines.cleanModelOutput(raw)
        if (cleaned.length < 30 || NarratorGuidelines.isSkipResponse(cleaned)) {
            return BriefingOutcome(emptyList(), usedLlm = false, lastError = null)
        }
        val summarySegments = cleaned
            .split(sentenceSplitRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapIndexed { i, sentence ->
                Segment(index = i, text = sentence, page = 0, endsParagraph = true)
            }
        return BriefingOutcome(summarySegments, usedLlm = summarySegments.isNotEmpty(), lastError = null)
    }

    /**
     * Runs one LiteRT-LM generation with a strict output-token cap, thinking disabled,
     * real cancellation propagation via [cancelActive], and a watchdog that calls
     * [Conversation.cancelProcess] if a model stalls/loops.
     */
    private suspend fun sendWithTimeout(
        engine: Engine,
        convConfig: ConversationConfig,
        prompt: String,
        maxOutputTokens: Int,
        timeoutMs: Long,
    ): String = coroutineScope {
        engine.createConversation(convConfig).use { conv ->
            activeConversation = conv
            val timedOut = AtomicBoolean(false)
            val watchdog = launch(Dispatchers.Default) {
                delay(timeoutMs)
                timedOut.set(true)
                runCatching { conv.cancelProcess() }
            }
            try {
                if (cancelRequested) {
                    runCatching { conv.cancelProcess() }
                    throw kotlinx.coroutines.CancellationException("Cancelled by user")
                }
                val msg = conv.sendMessage(
                    prompt,
                    emptyMap(),
                    null,
                    null,
                    null,
                    maxOutputTokens,
                    ThinkingConfig(enableThinking = false),
                    null,
                    null,
                )
                if (timedOut.get()) throw IllegalStateException("LLM timed out after ${timeoutMs / 1000}s")
                msg.toString()
            } finally {
                watchdog.cancel()
                if (activeConversation === conv) activeConversation = null
            }
        }
    }

    private fun DeterministicSpeechRewriter.rewriteSegmentsBlocking(segments: List<Segment>): List<Segment> =
        segments.mapIndexed { idx, seg ->
            val cleaned = FormulaAndCodeCleaner.cleanForSpeech(seg.text)
            seg.copy(index = idx, text = cleaned.ifBlank { seg.text })
        }

    companion object {
        private const val TAG = "LiteRtLlmRewriter"
        private const val CHUNK_TIMEOUT_MS = 60_000L
        private const val BRIEFING_TIMEOUT_MS = 75_000L
        private val sentenceSplitRegex = Regex("""(?<=[.!?])\s+""")
        private val whitespaceCollapseRegex = Regex("""\s+""")
    }
}
