package io.github.pdftts.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pdftts.R
import io.github.pdftts.data.DocumentState
import io.github.pdftts.data.LoadedDocument
import io.github.pdftts.playback.PlaybackStatus
import io.github.pdftts.playback.PlayerState
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.text.RewriteMode
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoiceRef
import kotlin.math.roundToInt

/**
 * Editorial Now Playing screen: serif header, subtle animated waveform,
 * Smart/Full/Briefing mode pills, Chapter & Bookmark drawers, synchronized
 * sentence highlight, and commute-friendly transport controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    viewModel: MainViewModel,
    onOpenVoices: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val documentState by viewModel.documentState.collectAsStateWithLifecycle()
    val player by viewModel.playerState.collectAsStateWithLifecycle()
    val packStates by viewModel.packStates.collectAsStateWithLifecycle()
    val installedVoices = remember(packStates) { viewModel.installedVoices() }

    val openPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openDocument(uri)
    }

    var showChapters by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val onPlayPause = {
        if (MainActivity.needsNotificationPermission && !askedNotifications) {
            askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        viewModel.togglePlayPause()
    }

    Column(Modifier.fillMaxSize()) {
        when (val state = documentState) {
            DocumentState.None -> EmptyPlayerState(
                onOpenPdf = { openPdf.launch(arrayOf("application/pdf")) },
                onOpenLibrary = onOpenLibrary,
            )
            is DocumentState.Loading -> LoadingPlayerState(state, onCancel = viewModel::cancelProcessing)
            is DocumentState.Error -> ErrorPlayerState(
                message = state.message,
                onOpenPdf = { openPdf.launch(arrayOf("application/pdf")) },
                onDismiss = viewModel::dismissDocumentError,
            )
            is DocumentState.Ready -> {
                val doc = state.document
                val isBookmarked = doc.bookmarks.any { it.segmentIndex == player.index }

                // Compact editorial header
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SourceBadge(doc.sourceType, doc.sourceLabel)
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (doc.usedLlm) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Text(
                                    text = if (doc.usedLlm) {
                                        doc.engineLabel
                                            .replace("Qwen 3 ", "Q3 ")
                                            .replace("Qwen 3.5 ", "Q3.5 ")
                                            .replace("Gemma 4 ", "G4 ")
                                            .replace(" IT", "")
                                    } else doc.engineLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (doc.usedLlm) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (!doc.usedLlm && doc.engineLabel.contains("fallback")) 2 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                            if (player.status == PlaybackStatus.PLAYING) {
                                Spacer(Modifier.width(8.dp))
                                MiniWaveform(Modifier.height(14.dp))
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = { showChapters = true },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_chapters),
                                    contentDescription = stringResource(R.string.chapters),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { showBookmarks = true },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    painterResource(
                                        if (doc.bookmarks.isNotEmpty()) R.drawable.ic_bookmark
                                        else R.drawable.ic_bookmark_outline,
                                    ),
                                    contentDescription = stringResource(R.string.bookmarks),
                                    tint = if (doc.bookmarks.isNotEmpty()) MaterialTheme.colorScheme.tertiary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = doc.title,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RewriteMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = doc.mode == mode,
                                    onClick = { viewModel.switchMode(mode) },
                                    label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    DocumentText(doc, player, onSeek = viewModel::seekTo)
                }

                ControlPanel(
                    document = doc,
                    player = player,
                    isBookmarked = isBookmarked,
                    installedVoices = installedVoices,
                    onPlayPause = onPlayPause,
                    onSkipBack = { viewModel.skipBy(-3) },
                    onSkipForward = { viewModel.skipBy(3) },
                    onToggleBookmark = { viewModel.toggleBookmark(player.index) },
                    onSeek = viewModel::seekTo,
                    onSpeed = viewModel::setSpeed,
                    onVoice = viewModel::setVoice,
                    onManageVoices = onOpenVoices,
                )

                if (showChapters) {
                    ModalBottomSheet(onDismissRequest = { showChapters = false }) {
                        SheetHeader("Sections", "${doc.sections.size} detected")
                        if (doc.sections.isEmpty()) {
                            Text(
                                "No formal section headings detected in this document.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                            )
                        } else {
                            LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
                                items(doc.sections) { section ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                viewModel.seekTo(section.segmentIndex)
                                                showChapters = false
                                            }
                                            .padding(horizontal = 24.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            section.title,
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            "p.${section.page + 1}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (showBookmarks) {
                    ModalBottomSheet(onDismissRequest = { showBookmarks = false }) {
                        SheetHeader("Bookmarks", "${doc.bookmarks.size} saved")
                        if (doc.bookmarks.isEmpty()) {
                            Text(
                                "Tap the bookmark icon while commuting to flag formulas or paragraphs to review later.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                            )
                        } else {
                            LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
                                items(doc.bookmarks, key = { it.id }) { bm ->
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                viewModel.seekTo(bm.segmentIndex)
                                                showBookmarks = false
                                            }
                                            .padding(horizontal = 24.dp, vertical = 12.dp),
                                    ) {
                                        Text(
                                            "Page ${bm.page + 1} · Sentence ${bm.segmentIndex + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.tertiary,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            bm.snippet,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    HorizontalDivider(
                                        Modifier.padding(horizontal = 24.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyPlayerState(onOpenPdf: () -> Unit, onOpenLibrary: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_headphones),
                null,
                Modifier.size(34.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("Nothing playing yet", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenPdf) { Text(stringResource(R.string.open_pdf)) }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onOpenLibrary) { Text("Browse offline queue") }
    }
}

@Composable
private fun LoadingPlayerState(state: DocumentState.Loading, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.pageCount > 0) {
            LinearProgressIndicator(
                progress = { state.pagesDone.toFloat() / state.pageCount },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "${state.label} (${state.pagesDone}/${state.pageCount})",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        } else {
            CircularProgressIndicator()
            Spacer(Modifier.height(14.dp))
            Text(state.label, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onCancel) {
            Text(stringResource(R.string.cancel))
        }
    }
}

@Composable
private fun ErrorPlayerState(message: String, onOpenPdf: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
            Button(onClick = onOpenPdf) { Text(stringResource(R.string.open_another)) }
        }
    }
}

@Composable
private fun DocumentText(document: LoadedDocument, player: PlayerState, onSeek: (Int) -> Unit) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (player.index - 2).coerceAtLeast(0))
    val current = player.index
    val bookmarkedSet = remember(document.bookmarks) { document.bookmarks.map { it.segmentIndex }.toSet() }
    val headingSet = remember(document.sections) { document.sections.map { it.segmentIndex }.toSet() }

    LaunchedEffect(current) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: 0
        val last = visible.lastOrNull()?.index ?: 0
        if (current < first || current > last - 1) listState.animateScrollToItem((current - 2).coerceAtLeast(0))
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (document.pagesWithoutText > 0) {
            item(key = "warning") {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                ) {
                    Text(
                        stringResource(R.string.pages_without_text, document.pagesWithoutText, document.pageCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
        itemsIndexed(document.segments, key = { _, s -> s.index }) { listIdx, segment ->
            val isCurrent = segment.index == current
            val isHeading = segment.index in headingSet
            val isBookmarked = segment.index in bookmarkedSet
            val pageBreak = listIdx > 0 && document.segments[listIdx - 1].page != segment.page
            if (pageBreak) PageDivider(segment.page)
            val rowBg by animateColorAsState(
                targetValue = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                animationSpec = tween(durationMillis = 200),
                label = "sentenceHighlight",
            )
            val textColor by animateColorAsState(
                targetValue = when {
                    isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
                    isHeading -> MaterialTheme.colorScheme.onBackground
                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f)
                },
                animationSpec = tween(durationMillis = 200),
                label = "sentenceTextColor",
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(rowBg)
                    .clickable { onSeek(segment.index) }
                    .padding(horizontal = 10.dp, vertical = if (isHeading) 8.dp else 5.dp)
                    .padding(bottom = if (segment.endsParagraph) 10.dp else 0.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (isCurrent) {
                    Box(
                        Modifier
                            .padding(top = 4.dp, end = 8.dp)
                            .width(3.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
                Text(
                    text = segment.text,
                    style = if (isHeading) {
                        MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif)
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    fontWeight = when {
                        isCurrent -> FontWeight.SemiBold
                        isHeading -> FontWeight.SemiBold
                        else -> FontWeight.Normal
                    },
                    color = textColor,
                    modifier = Modifier.weight(1f),
                )
                if (isBookmarked) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        painterResource(R.drawable.ic_bookmark),
                        contentDescription = "Bookmarked",
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PageDivider(page: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            stringResource(R.string.page_n, page + 1),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun ControlPanel(
    document: LoadedDocument,
    player: PlayerState,
    isBookmarked: Boolean,
    installedVoices: List<VoiceRef>,
    onPlayPause: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onToggleBookmark: () -> Unit,
    onSeek: (Int) -> Unit,
    onSpeed: (Float) -> Unit,
    onVoice: (VoiceRef) -> Unit,
    onManageVoices: () -> Unit,
) {
    val segments = document.segments
    val charsBefore = remember(document) {
        val acc = IntArray(segments.size + 1)
        segments.forEachIndexed { i, s -> acc[i + 1] = acc[i] + s.text.length }
        acc
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        tonalElevation = 4.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            StatusLine(player)

            var dragging by remember { mutableStateOf<Float?>(null) }
            val lastIndex = (segments.size - 1).coerceAtLeast(1)
            Slider(
                value = dragging ?: player.index.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { onSeek(it.roundToInt()) }
                    dragging = null
                },
                valueRange = 0f..lastIndex.toFloat(),
                modifier = Modifier.semantics { contentDescription = "Reading position" },
            )
            val shownIndex = (dragging?.roundToInt() ?: player.index).coerceIn(0, segments.lastIndex)
            val remainingSeconds =
                (charsBefore.last() - charsBefore[shownIndex]) / (CHARS_PER_SECOND * player.speed)
            Row(Modifier.fillMaxWidth()) {
                Text(
                    if (document.pageCount > 1) {
                        stringResource(R.string.page_of, segments[shownIndex].page + 1, document.pageCount)
                    } else {
                        "Part ${shownIndex + 1} of ${segments.size}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${(shownIndex + 1) * 100 / segments.size}% · ${formatDuration(remainingSeconds.toInt())} left",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onToggleBookmark) {
                    Icon(
                        painterResource(
                            if (isBookmarked) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline,
                        ),
                        contentDescription = stringResource(R.string.bookmark_moment),
                        tint = if (isBookmarked) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onSkipBack) {
                    Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.previous))
                }
                val busy = player.status == PlaybackStatus.LOADING_VOICE
                FilledIconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(64.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    when {
                        busy -> CircularProgressIndicator(
                            Modifier.size(26.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 3.dp,
                        )
                        player.isActive -> Icon(
                            painterResource(R.drawable.ic_pause),
                            stringResource(R.string.pause),
                            Modifier.size(32.dp),
                        )
                        else -> Icon(
                            painterResource(R.drawable.ic_play),
                            stringResource(R.string.play),
                            Modifier.size(32.dp),
                        )
                    }
                }
                IconButton(onClick = onSkipForward) {
                    Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next))
                }
                SpeedCycleButton(player.speed, onSpeed)
            }

            Spacer(Modifier.height(6.dp))
            VoicePicker(player.voice, installedVoices, onVoice, onManageVoices, Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun MiniWaveform(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "wave")
    val bars = listOf(0.35f, 0.9f, 0.55f, 0.75f).mapIndexed { i, peak ->
        transition.animateFloat(
            initialValue = 0.25f,
            targetValue = peak,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 360 + i * 90),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "bar$i",
        )
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        bars.forEach { frac ->
            Box(
                Modifier
                    .width(3.dp)
                    .height(14.dp)
                    .graphicsLayer { scaleY = frac.value }
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun SpeedCycleButton(speed: Float, onSpeed: (Float) -> Unit) {
    val presets = listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.8f, 2.0f)
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        onClick = {
            val nextIdx = (presets.indexOfFirst { kotlin.math.abs(it - speed) < 0.08f } + 1) % presets.size
            onSpeed(presets[nextIdx])
        },
    ) {
        Text(
            text = stringResource(R.string.speed_value, speed),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun StatusLine(player: PlayerState) {
    val text = when {
        player.status == PlaybackStatus.LOADING_VOICE -> stringResource(R.string.status_loading_voice)
        player.status == PlaybackStatus.BUFFERING -> {
            if (player.slowVoiceHint) "Buffering… Tip: switch to Piper for instant speed on this device"
            else stringResource(R.string.status_buffering)
        }
        player.status == PlaybackStatus.FINISHED -> stringResource(R.string.status_finished)
        player.status == PlaybackStatus.ERROR -> player.errorMessage ?: stringResource(R.string.status_error)
        player.status == PlaybackStatus.PLAYING && player.slowVoiceHint ->
            "Kokoro is slower than real-time here — Piper gives zero-lag playback"
        else -> null
    } ?: return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = when {
            player.status == PlaybackStatus.ERROR -> MaterialTheme.colorScheme.error
            player.slowVoiceHint -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        },
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

@Composable
private fun VoicePicker(
    selected: VoiceRef?,
    installed: List<VoiceRef>,
    onVoice: (VoiceRef) -> Unit,
    onManageVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(painterResource(R.drawable.ic_voice), null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                selected?.let { VoiceCatalog.speaker(it)?.name } ?: stringResource(R.string.choose_voice),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            installed.forEach { ref ->
                val speaker = VoiceCatalog.speaker(ref) ?: return@forEach
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(speaker.name, fontWeight = if (ref == selected) FontWeight.Bold else FontWeight.Normal)
                            Text(speaker.description, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = {
                        expanded = false
                        onVoice(ref)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.manage_voices)) },
                onClick = {
                    expanded = false
                    onManageVoices()
                },
            )
        }
    }
}

private const val CHARS_PER_SECOND = 15f

private fun formatDuration(totalSeconds: Int): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m} min"
        else -> "<1 min"
    }
}

internal fun PackState.label(): String = when (this) {
    PackState.NotInstalled -> "Not installed"
    is PackState.Downloading -> fraction?.let { "Downloading… ${(it * 100).roundToInt()}%" } ?: "Downloading…"
    PackState.Installing -> "Installing…"
    PackState.Installed -> "Installed"
    is PackState.Failed -> "Failed: $message"
}
