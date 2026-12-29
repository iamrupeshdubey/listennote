package io.github.pdftts.data

import android.net.Uri
import android.util.Log
import io.github.pdftts.pdf.PdfLoadException
import io.github.pdftts.pdf.PdfTextExtractor
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.text.DeterministicSpeechRewriter
import io.github.pdftts.text.DocumentSection
import io.github.pdftts.text.RewriteMode
import io.github.pdftts.text.SectionDetector
import io.github.pdftts.text.Segment
import io.github.pdftts.text.SentenceSegmenter
import io.github.pdftts.text.SpeechRewriter
import io.github.pdftts.web.ArticleExtractor
import io.github.pdftts.web.SourceType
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
import java.util.concurrent.atomic.AtomicBoolean

/** A PDF, web article, or pasted note ready to be read aloud. */
data class LoadedDocument(
    val key: String,
    val title: String,
    val sourceType: SourceType,
    val sourceLabel: String,
    val pageCount: Int,
    val rawSegments: List<Segment>,
    val segments: List<Segment>,
    val sections: List<DocumentSection>,
    val mode: RewriteMode,
    val engineLabel: String,
    val usedLlm: Boolean,
    val bookmarks: List<MomentBookmark>,
    /** Pages with no extractable text (scanned images, blank pages). */
    val pagesWithoutText: Int,
)

sealed interface DocumentState {
    data object None : DocumentState
    data class Loading(val label: String, val pagesDone: Int = 0, val pageCount: Int = 0) : DocumentState
    data class Ready(val document: LoadedDocument) : DocumentState
    data class Error(val message: String) : DocumentState
}

/**
 * Owns the currently open document and the offline [LibraryStore].
 * Lives in the application scope so UI and background playback always agree.
 */
class DocumentRepository(
    private val extractor: PdfTextExtractor,
    private val player: ReaderPlayer,
    private val settings: Settings,
    private val library: LibraryStore,
    private val rewriter: SpeechRewriter = DeterministicSpeechRewriter(),
    private val scope: CoroutineScope, // main-thread scope
    private val onQueueUpdated: () -> Unit = {},
) {
    private val _state = MutableStateFlow<DocumentState>(DocumentState.None)
    val state: StateFlow<DocumentState> = _state.asStateFlow()

    private val _libraryItems = MutableStateFlow<List<LibraryItem>>(library.loadAll())
    val libraryItems: StateFlow<List<LibraryItem>> = _libraryItems.asStateFlow()

    private var loadJob: Job? = null
    private var previousReadyDoc: LoadedDocument? = null

    val currentTitle: String?
        get() = (_state.value as? DocumentState.Ready)?.document?.title

    init {
        // Mirror playback progress back into the offline library index off the main thread (throttled to cut flash/CPU churn).
        scope.launch {
            var lastKey: String? = null
            var lastIndex = -1
            var lastWriteMs = 0L
            player.state.collect { ps ->
                val doc = (_state.value as? DocumentState.Ready)?.document ?: return@collect
                if (ps.segmentCount != doc.segments.size || ps.segmentCount <= 0) return@collect
                val indexChanged = doc.key != lastKey || ps.index != lastIndex
                val stoppedOrPaused = !ps.isActive
                if (!indexChanged) return@collect
                val now = System.currentTimeMillis()
                if (!stoppedOrPaused && doc.key == lastKey && now - lastWriteMs < PROGRESS_FLUSH_INTERVAL_MS) return@collect
                lastKey = doc.key
                lastIndex = ps.index
                lastWriteMs = now
                val keyToSave = doc.key
                val idxToSave = ps.index
                withContext(Dispatchers.IO) { library.updateProgress(keyToSave, idxToSave) }
                refreshLibrary()
            }
        }
    }

    /** Opens a local or shared PDF file. */
    fun open(uri: Uri) {
        previousReadyDoc = null
        loadJob?.cancel()
        player.stop()
        _state.value = DocumentState.Loading("Opening PDF…")
        loadJob = scope.launch {
            try {
                val pdf = extractor.extract(uri) { done, total ->
                    _state.value = DocumentState.Loading("Extracting PDF…", done, total)
                }
                val key = uri.toString()
                finishLoading(
                    key = key,
                    title = pdf.title,
                    sourceType = SourceType.PDF,
                    sourceLabel = "PDF",
                    pages = pdf.paragraphs,
                    pageCount = pdf.pageCount,
                    pagesWithoutText = pdf.pagesWithoutText,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: PdfLoadException) {
                _state.value = DocumentState.Error(e.message ?: "Could not open this PDF.")
            } catch (e: OutOfMemoryError) {
                _state.value = DocumentState.Error("This PDF is too large to process on this device.")
            } catch (e: Exception) {
                Log.e("DocumentRepository", "Failed to open $uri", e)
                _state.value = DocumentState.Error("Could not open this PDF: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Opens shared text, a documentation link, or a news article URL. */
    fun openSharedText(raw: String, subjectHint: String? = null) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        previousReadyDoc = null
        loadJob?.cancel()
        player.stop()
        val isUrl = ArticleExtractor.extractFirstUrl(trimmed) != null
        _state.value = DocumentState.Loading(if (isUrl) "Fetching article…" else "Preparing note…")
        loadJob = scope.launch {
            try {
                val extracted = ArticleExtractor.extractFromSharedText(trimmed, subjectHint)
                finishLoading(
                    key = extracted.key,
                    title = extracted.title,
                    sourceType = extracted.sourceType,
                    sourceLabel = extracted.sourceLabel,
                    pages = listOf(extracted.paragraphs),
                    pageCount = 1,
                    pagesWithoutText = 0,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DocumentRepository", "Failed to open shared text", e)
                _state.value = DocumentState.Error(e.message ?: "Could not load this content.")
            }
        }
    }

    /** Reopens a previously saved item offline from the local cache (no network required). */
    fun openLibraryItem(item: LibraryItem) {
        val cachedPages = library.loadCachedPages(item.key)
        if (cachedPages == null) {
            if (item.sourceType == SourceType.PDF) {
                open(Uri.parse(item.key))
            } else {
                _state.value = DocumentState.Error("Offline cache is missing for \"${item.title}\".")
            }
            return
        }
        loadJob?.cancel()
        player.stop()
        _state.value = DocumentState.Loading("Opening from offline library…")
        loadJob = scope.launch {
            finishLoading(
                key = item.key,
                title = item.title,
                sourceType = item.sourceType,
                sourceLabel = item.sourceLabel,
                pages = cachedPages,
                pageCount = item.pageCount,
                pagesWithoutText = 0,
                saveCache = false,
            )
        }
    }

    /** Switches between Smart, Full, and Briefing listening modes for the active document. */
    fun switchMode(mode: RewriteMode) {
        val ready = _state.value as? DocumentState.Ready ?: return
        if (ready.document.mode == mode) return
        val doc = ready.document
        previousReadyDoc = doc
        rewriter.cancelActive()
        loadJob?.cancel()
        player.stop()
        _state.value = DocumentState.Loading(
            when (mode) {
                RewriteMode.FULL_READ -> "Preparing clean Full article…"
                RewriteMode.KEY_TAKEAWAYS -> "Summarizing with ${rewriter.engineName}…"
                RewriteMode.SMART_FAST -> "Polishing with ${rewriter.engineName}…"
            },
        )
        loadJob = scope.launch {
            val engineName = rewriter.engineName
            val cached = withContext(Dispatchers.IO) { library.loadRewrittenScript(doc.key, mode, engineName) }
            val streamedAny = AtomicBoolean(false)
            val completed = AtomicBoolean(false)
            val myJob = loadJob
            try {
                val result = cached ?: withContext(Dispatchers.Default) {
                    rewriter.rewriteWithMeta(
                        segments = doc.rawSegments,
                        mode = mode,
                        onProgress = { done, total ->
                            if (mode != RewriteMode.FULL_READ && !streamedAny.get()) {
                                _state.value = DocumentState.Loading(
                                    label = if (mode == RewriteMode.KEY_TAKEAWAYS) "Summarizing with $engineName…"
                                    else "Polishing with $engineName…",
                                    pagesDone = done,
                                    pageCount = total,
                                )
                            }
                        },
                        onChunkReady = { partial, statusLabel ->
                            if (mode == RewriteMode.SMART_FAST && partial.isNotEmpty()) {
                                scope.launch {
                                    if (completed.get() || loadJob !== myJob) return@launch
                                    val sections = SectionDetector.detect(partial)
                                    val partialDoc = doc.copy(
                                        segments = partial,
                                        sections = sections,
                                        mode = mode,
                                        engineLabel = statusLabel,
                                        usedLlm = true,
                                    )
                                    if (streamedAny.compareAndSet(false, true)) {
                                        player.setDocument(doc.key, partial, 0, isStreaming = true)
                                    } else {
                                        player.updateStreamingSegments(doc.key, partial, isFinal = false)
                                    }
                                    _state.value = DocumentState.Ready(partialDoc)
                                }
                            }
                        },
                    ).also { res ->
                        // Never cache failed LLM fallbacks — retry the real model next time the user taps Briefing/Smart.
                        if (res.usedLlm) {
                            library.saveRewrittenScript(doc.key, mode, engineName, res)
                        }
                    }
                }
                completed.set(true)
                val rewritten = result.segments
                val sections = withContext(Dispatchers.Default) { SectionDetector.detect(rewritten) }
                val updated = doc.copy(
                    segments = rewritten,
                    sections = sections,
                    mode = mode,
                    engineLabel = result.engineLabel,
                    usedLlm = result.usedLlm,
                )
                library.updateMode(doc.key, mode)
                refreshLibrary()
                onQueueUpdated()
                if (streamedAny.get()) {
                    player.updateStreamingSegments(doc.key, rewritten, isFinal = true)
                } else {
                    player.setDocument(doc.key, rewritten, 0)
                }
                previousReadyDoc = null
                _state.value = DocumentState.Ready(updated)
            } finally {
                completed.set(true)
                player.finishStreaming(doc.key)
            }
        }
    }

    /** Toggles a bookmark on the current (or tapped) sentence. */
    fun toggleBookmark(segmentIndex: Int) {
        val ready = _state.value as? DocumentState.Ready ?: return
        val doc = ready.document
        val seg = doc.segments.getOrNull(segmentIndex) ?: return
        val updatedBookmarks = library.toggleBookmark(doc.key, seg.index, seg.text, seg.page)
        refreshLibrary()
        _state.update {
            if (it is DocumentState.Ready && it.document.key == doc.key) {
                DocumentState.Ready(it.document.copy(bookmarks = updatedBookmarks))
            } else it
        }
    }

    fun deleteLibraryItem(key: String) {
        val active = (_state.value as? DocumentState.Ready)?.document?.key == key
        if (active) {
            player.stop()
            _state.value = DocumentState.None
        }
        library.delete(key)
        refreshLibrary()
    }

    /** Cancels an active load or AI rewrite and restores the previous document when switching modes. */
    fun cancelProcessing() {
        rewriter.cancelActive()
        loadJob?.cancel()
        loadJob = null
        val restore = previousReadyDoc
        previousReadyDoc = null
        if (restore != null) {
            player.setDocument(restore.key, restore.segments, 0)
            _state.value = DocumentState.Ready(restore)
        } else if (_state.value is DocumentState.Loading) {
            _state.value = DocumentState.None
        }
    }

    fun dismissError() {
        if (_state.value is DocumentState.Error) _state.value = DocumentState.None
    }

    private suspend fun finishLoading(
        key: String,
        title: String,
        sourceType: SourceType,
        sourceLabel: String,
        pages: List<List<String>>,
        pageCount: Int,
        pagesWithoutText: Int,
        saveCache: Boolean = true,
    ) {
        val rawSegments = withContext(Dispatchers.Default) {
            SentenceSegmenter.segmentDocument(pages)
        }
        if (rawSegments.isEmpty()) throw PdfLoadException("No readable text found.")

        val existing = library.loadAll().firstOrNull { it.key == key }
        // Open new articles/PDFs in instant ad-free Full mode (0 LLM wait); users can tap Smart or Briefing anytime.
        val mode = existing?.lastMode ?: RewriteMode.FULL_READ
        val engineName = rewriter.engineName
        val cachedScript = withContext(Dispatchers.IO) { library.loadRewrittenScript(key, mode, engineName) }
        val result = cachedScript ?: withContext(Dispatchers.Default) {
            rewriter.rewriteWithMeta(
                segments = rawSegments,
                mode = mode,
                onProgress = { done, total ->
                    if (mode != RewriteMode.FULL_READ) {
                        _state.value = DocumentState.Loading(
                            label = if (mode == RewriteMode.KEY_TAKEAWAYS) "Summarizing with $engineName…"
                            else "Polishing with $engineName…",
                            pagesDone = done,
                            pageCount = total,
                        )
                    }
                },
            ).also { res ->
                if (res.usedLlm) {
                    library.saveRewrittenScript(key, mode, engineName, res)
                }
            }
        }
        val rewritten = result.segments
        val sections = withContext(Dispatchers.Default) { SectionDetector.detect(rewritten) }
        val startIndex = (existing?.lastSegmentIndex ?: settings.position(key))
            .coerceIn(0, (rewritten.size - 1).coerceAtLeast(0))

        val totalChars = rewritten.sumOf { it.text.length }
        val item = LibraryItem(
            key = key,
            title = title,
            sourceType = sourceType,
            sourceLabel = sourceLabel,
            pageCount = pageCount,
            segmentCount = rewritten.size,
            totalChars = totalChars,
            lastSegmentIndex = startIndex,
            addedAtMs = existing?.addedAtMs ?: System.currentTimeMillis(),
            lastOpenedAtMs = System.currentTimeMillis(),
            lastMode = mode,
            bookmarks = existing?.bookmarks ?: emptyList(),
        )
        library.upsert(item, paragraphsByPage = if (saveCache) pages else null)
        refreshLibrary()
        onQueueUpdated()

        val doc = LoadedDocument(
            key = key,
            title = title,
            sourceType = sourceType,
            sourceLabel = sourceLabel,
            pageCount = pageCount,
            rawSegments = rawSegments,
            segments = rewritten,
            sections = sections,
            mode = mode,
            engineLabel = result.engineLabel,
            usedLlm = result.usedLlm,
            bookmarks = item.bookmarks,
            pagesWithoutText = pagesWithoutText,
        )
        player.setDocument(key, rewritten, startIndex)
        settings.lastDocument = key to title
        _state.value = DocumentState.Ready(doc)
    }

    private fun refreshLibrary() {
        _libraryItems.value = library.loadAll()
    }

    private companion object {
        const val PROGRESS_FLUSH_INTERVAL_MS = 5_000L
    }
}
