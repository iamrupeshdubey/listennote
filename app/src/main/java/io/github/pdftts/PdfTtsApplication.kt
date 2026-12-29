package io.github.pdftts

import android.app.Application
import android.content.ComponentCallbacks2
import io.github.pdftts.ai.LiteRtLlmRewriter
import io.github.pdftts.ai.LocalLlmRepository
import io.github.pdftts.data.DocumentRepository
import io.github.pdftts.data.LibraryStore
import io.github.pdftts.data.Settings
import io.github.pdftts.pdf.PdfTextExtractor
import io.github.pdftts.playback.AudioPreRenderJobService
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.text.DeviceMemoryInfo
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.tts.VoiceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency injection: one instance of each long-lived component for
 * the whole process. Keeps ListenNote fast and lightweight on 6 GB RAM phones.
 */
class AppContainer(app: Application) {
    /** Process-wide scope on the main thread; components switch dispatchers internally. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = Settings(app)
    val library = LibraryStore(app)
    val deviceMemory: DeviceMemoryInfo = LocalLlmCatalog.inspectDevice(app)
    val llmModels = LocalLlmRepository(app, scope)
    val rewriter = LiteRtLlmRewriter(
        models = llmModels,
        settings = settings,
        cacheDirPath = java.io.File(app.cacheDir, "litertlm").apply { mkdirs() }.absolutePath,
    )
    val voices = VoiceRepository(app, scope)
    val player = ReaderPlayer(app, voices, settings, scope)
    val documents = DocumentRepository(
        extractor = PdfTextExtractor(app),
        player = player,
        settings = settings,
        library = library,
        rewriter = rewriter,
        scope = scope,
        onQueueUpdated = { AudioPreRenderJobService.schedule(app, settings.preRenderWhileCharging) },
    )
}

class PdfTtsApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        AudioPreRenderJobService.schedule(this, container.settings.preRenderWhileCharging)
    }

    @Suppress("DEPRECATION") // still delivered on all API levels; there's no replacement for "UI hidden"
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) container.player.releaseEngineIfIdle()
    }
}
