package io.github.pdftts.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pdftts.R
import io.github.pdftts.data.DocumentState
import io.github.pdftts.ui.theme.PdfTtsTheme

enum class ListenNoteTab { LIBRARY, PLAYER, VOICES }

/**
 * Single activity hosting ListenNote's 3-tab shell (Library, Listen, Voices & AI)
 * with a persistent floating Mini-Player and Share Sheet intake for PDFs, URLs, and text.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var openPlayerOnIncoming by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            PdfTtsTheme {
                var activeTab by rememberSaveable {
                    mutableStateOf(if (openPlayerOnIncoming) ListenNoteTab.PLAYER else ListenNoteTab.LIBRARY)
                }
                val docState by viewModel.documentState.collectAsStateWithLifecycle()
                val playerState by viewModel.playerState.collectAsStateWithLifecycle()
                val libraryItems by viewModel.libraryItems.collectAsStateWithLifecycle()
                val packStates by viewModel.packStates.collectAsStateWithLifecycle()
                val installedVoices = remember(packStates) { viewModel.installedVoices() }
                val snackbar = remember { SnackbarHostState() }

                val openPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) {
                        viewModel.openDocument(uri)
                        activeTab = ListenNoteTab.PLAYER
                    }
                }

                LaunchedEffect(openPlayerOnIncoming) {
                    if (openPlayerOnIncoming) {
                        activeTab = ListenNoteTab.PLAYER
                        openPlayerOnIncoming = false
                    }
                }
                LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

                val activeDoc = (docState as? DocumentState.Ready)?.document

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    bottomBar = {
                        Column {
                            AnimatedVisibility(
                                visible = activeTab != ListenNoteTab.PLAYER && activeDoc != null,
                                enter = slideInVertically { it / 2 } + fadeIn(tween(180)),
                                exit = slideOutVertically { it / 2 } + fadeOut(tween(150)),
                            ) {
                                if (activeDoc != null) {
                                    val progress = if (playerState.segmentCount > 1) {
                                        (playerState.index.toFloat() / (playerState.segmentCount - 1)).coerceIn(0f, 1f)
                                    } else 0f
                                    MiniPlayerBar(
                                        title = activeDoc.title,
                                        progress = progress,
                                        isPlaying = playerState.isActive,
                                        onPlayPause = { viewModel.togglePlayPause() },
                                        onOpenPlayer = { activeTab = ListenNoteTab.PLAYER },
                                    )
                                }
                            }
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                                NavigationBarItem(
                                    selected = activeTab == ListenNoteTab.LIBRARY,
                                    onClick = { activeTab = ListenNoteTab.LIBRARY },
                                    icon = { Icon(painterResource(R.drawable.ic_library), null) },
                                    label = { Text(stringResource(R.string.tab_library)) },
                                )
                                NavigationBarItem(
                                    selected = activeTab == ListenNoteTab.PLAYER,
                                    onClick = { activeTab = ListenNoteTab.PLAYER },
                                    icon = { Icon(painterResource(R.drawable.ic_headphones), null) },
                                    label = { Text(stringResource(R.string.tab_player)) },
                                )
                                NavigationBarItem(
                                    selected = activeTab == ListenNoteTab.VOICES,
                                    onClick = { activeTab = ListenNoteTab.VOICES },
                                    icon = { Icon(painterResource(R.drawable.ic_voice), null) },
                                    label = { Text(stringResource(R.string.tab_voices)) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    Crossfade(
                        targetState = activeTab,
                        animationSpec = tween(durationMillis = 180),
                        label = "tabTransition",
                        modifier = Modifier.fillMaxSize().padding(padding),
                    ) { tab ->
                        when (tab) {
                            ListenNoteTab.LIBRARY -> LibraryScreen(
                                items = libraryItems,
                                activeKey = activeDoc?.key,
                                hasInstalledVoice = installedVoices.isNotEmpty(),
                                deviceMemory = viewModel.deviceMemory,
                                onOpenPdf = { openPdf.launch(arrayOf("application/pdf")) },
                                onPasteSharedText = { raw ->
                                    viewModel.openSharedText(raw)
                                    activeTab = ListenNoteTab.PLAYER
                                },
                                onSelectItem = { item ->
                                    viewModel.openLibraryItem(item)
                                    activeTab = ListenNoteTab.PLAYER
                                },
                                onDeleteItem = { viewModel.deleteLibraryItem(it.key) },
                                onOpenVoices = { activeTab = ListenNoteTab.VOICES },
                            )
                            ListenNoteTab.PLAYER -> ReaderScreen(
                                viewModel = viewModel,
                                onOpenVoices = { activeTab = ListenNoteTab.VOICES },
                                onOpenLibrary = { activeTab = ListenNoteTab.LIBRARY },
                            )
                            ListenNoteTab.VOICES -> VoicesScreen(viewModel = viewModel)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    /** Handles shared PDFs, article URLs, documentation links, and selected text. */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.data?.let {
                    viewModel.openDocument(it)
                    openPlayerOnIncoming = true
                }
            }
            Intent.ACTION_SEND -> {
                val streamUri: Uri? = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (streamUri != null && intent.type == "application/pdf") {
                    viewModel.openDocument(streamUri)
                    openPlayerOnIncoming = true
                    return
                }
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!sharedText.isNullOrBlank()) {
                    viewModel.openSharedText(
                        raw = sharedText,
                        subjectHint = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                    )
                    openPlayerOnIncoming = true
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
                if (!selected.isNullOrBlank()) {
                    viewModel.openSharedText(raw = selected)
                    openPlayerOnIncoming = true
                }
            }
        }
    }

    companion object {
        val needsNotificationPermission: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}

@Composable
private fun MiniPlayerBar(
    title: String,
    progress: Float,
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onOpenPlayer: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onOpenPlayer),
    ) {
        Column {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.1f),
            )
            Row(
                Modifier.padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isPlaying) {
                    MiniWaveform(Modifier.height(14.dp))
                    Spacer(Modifier.width(10.dp))
                } else {
                    Icon(
                        painterResource(R.drawable.ic_headphones),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPlayPause) {
                    Icon(
                        painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
