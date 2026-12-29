package io.github.pdftts.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pdftts.R
import io.github.pdftts.ai.LlmModelState
import io.github.pdftts.text.LocalLlmCatalog
import io.github.pdftts.text.LocalLlmProfile
import io.github.pdftts.tts.EngineType
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef
import kotlin.math.roundToInt

/**
 * ListenNote's Voices & On-Device AI screen: RAM-aware local LLM catalog
 * (2–4 GB, 6 GB, 8 GB, 12 GB+) with resumable `.litertlm` downloads + import,
 * plus Sherpa-ONNX offline neural voice packs (Piper & Kokoro-82M).
 */
@Composable
fun VoicesScreen(viewModel: MainViewModel) {
    val packStates by viewModel.packStates.collectAsStateWithLifecycle()
    val llmStates by viewModel.llmStates.collectAsStateWithLifecycle()
    val activeLlmId by viewModel.activeLlmId.collectAsStateWithLifecycle()
    val preRenderWhileCharging by viewModel.preRenderWhileCharging.collectAsStateWithLifecycle()
    val audioCacheBytes by viewModel.audioCacheBytes.collectAsStateWithLifecycle()
    val player by viewModel.playerState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshAudioCacheBytes() }
    val previewingVoice by viewModel.previewingVoice.collectAsStateWithLifecycle()
    val memory = viewModel.deviceMemory
    var confirmDeleteVoice by remember { mutableStateOf<VoicePack?>(null) }
    var confirmDeleteLlm by remember { mutableStateOf<LocalLlmProfile?>(null) }

    val importVoiceArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importVoice(uri)
    }
    val importLlmFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importLlm(uri, memory.recommendedProfile)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Voices & AI", style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(R.string.voices_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Pre-render while charging",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Caches recent saved articles offline only when plugged in — zero battery drain, no Wi-Fi needed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = preRenderWhileCharging,
                            onCheckedChange = viewModel::setPreRenderWhileCharging,
                        )
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val cacheMb = audioCacheBytes / (1024f * 1024f)
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Offline Audio Cache",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                "${String.format("%.1f", cacheMb)} / 250 MB lossless PCM (keeps voices & AI)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = viewModel::clearAudioCache,
                            enabled = audioCacheBytes > 0L,
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }
        }

        // On-Device AI Brain Card (RAM-tiered downloadable LiteRT-LM models)
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_sparkle),
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "On-Device AI Brain",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Detected ~${memory.totalRamGb.roundToInt()} GB RAM · Best fit: ${memory.recommendedProfile.name}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Models unload from RAM before TTS speaks. Use Built-in Rules anytime for 0 MB instant playback.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                    Spacer(Modifier.height(10.dp))

                    // Option: Built-in zero-download rules
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.selectLlm(null) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                if (activeLlmId == null) "✓ Built-in Rules (Active)" else "Use Built-in Rules",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                        OutlinedButton(
                            onClick = { importLlmFile.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Import .litertlm", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    // Show recommended model first, then the remaining RAM tiers.
                    val ordered = listOf(memory.recommendedProfile) +
                        LocalLlmCatalog.profiles.filterNot { it.id == memory.recommendedProfile.id }
                    ordered.forEach { profile ->
                        LlmProfileCard(
                            profile = profile,
                            state = llmStates[profile.id] ?: LlmModelState.NotInstalled,
                            isRecommended = profile.id == memory.recommendedProfile.id,
                            isActive = activeLlmId == profile.id,
                            onDownload = { viewModel.downloadLlm(profile) },
                            onCancel = { viewModel.cancelLlmDownload(profile) },
                            onUse = { viewModel.selectLlm(profile) },
                            onDelete = { confirmDeleteLlm = profile },
                        )
                    }
                }
            }
        }

        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Offline Neural Voices", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        importVoiceArchive.launch(
                            arrayOf("application/x-bzip2", "application/x-bzip", "application/octet-stream", "*/*"),
                        )
                    },
                ) { Text("Import") }
            }
        }

        items(VoiceCatalog.packs, key = { it.id }) { pack ->
            VoicePackCard(
                pack = pack,
                state = packStates[pack.id] ?: PackState.NotInstalled,
                selected = player.voice,
                previewing = previewingVoice,
                onDownload = { viewModel.download(pack) },
                onCancel = { viewModel.cancelDownload(pack) },
                onDelete = { confirmDeleteVoice = pack },
                onSelect = { viewModel.setVoice(it) },
                onPreview = { viewModel.previewVoice(it) },
            )
        }

        item { Spacer(Modifier.height(80.dp)) }
    }

    confirmDeleteVoice?.let { pack ->
        AlertDialog(
            onDismissRequest = { confirmDeleteVoice = null },
            title = { Text(stringResource(R.string.delete_voice_title, pack.title)) },
            text = { Text(stringResource(R.string.delete_voice_text, pack.downloadSizeMb)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteVoice(pack)
                    confirmDeleteVoice = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteVoice = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    confirmDeleteLlm?.let { profile ->
        AlertDialog(
            onDismissRequest = { confirmDeleteLlm = null },
            title = { Text("Delete ${profile.name}?") },
            text = { Text("This frees about ${profile.sizeLabel}. You can re-download it anytime.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteLlm(profile)
                    confirmDeleteLlm = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteLlm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun LlmProfileCard(
    profile: LocalLlmProfile,
    state: LlmModelState,
    isRecommended: Boolean,
    isActive: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onUse: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = if (isRecommended || isActive) 0.96f else 0.72f),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (isActive || isRecommended) FontWeight.Bold else FontWeight.SemiBold,
                    )
                    Text(
                        "${profile.tierLabel} · ${profile.sizeLabel} · ${profile.ramBudgetLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (isRecommended) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            "FOR YOU",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                profile.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            when (state) {
                is LlmModelState.Downloading -> {
                    val frac = state.fraction
                    if (frac != null) {
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val doneMb = state.downloadedBytes / (1024 * 1024)
                        val totalMb = (state.totalBytes / (1024 * 1024)).coerceAtLeast(1)
                        val pct = ((doneMb * 100) / totalMb).coerceIn(0, 100)
                        Text(
                            "$doneMb / $totalMb MB ($pct%)",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                }
                LlmModelState.Installed -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onUse,
                            shape = RoundedCornerShape(10.dp),
                            enabled = !isActive,
                        ) {
                            Text(if (isActive) "✓ Active" else "Use model")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDelete) {
                            Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.delete))
                        }
                    }
                }
                LlmModelState.NotInstalled, is LlmModelState.Failed -> {
                    if (state is LlmModelState.Failed) {
                        Text(
                            state.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Button(onClick = onDownload, shape = RoundedCornerShape(10.dp)) {
                        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download · ${profile.sizeLabel}")
                    }
                }
            }
        }
    }
}

@Composable
private fun VoicePackCard(
    pack: VoicePack,
    state: PackState,
    selected: VoiceRef?,
    previewing: VoiceRef?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSelect: (VoiceRef) -> Unit,
    onPreview: (VoiceRef) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pack.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (pack.recommended || pack.engine == EngineType.KOKORO) {
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                if (pack.engine == EngineType.KOKORO) "Studio" else "Fast",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
            Text(pack.description, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${pack.downloadSizeMb} MB · ${if (pack.engine == EngineType.KOKORO) "Kokoro-82M" else "Piper"} · ${pack.license}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            when (state) {
                is PackState.Downloading -> {
                    val fraction = state.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(state.label(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                }
                PackState.Installing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
                    Text(state.label(), style = MaterialTheme.typography.bodySmall)
                }
                PackState.Installed -> {
                    pack.speakers.forEach { speaker ->
                        val ref = VoiceRef(pack.id, speaker.id)
                        val isSelected = ref == selected
                        val isPreviewing = ref == previewing
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { onSelect(ref) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    (if (isSelected) "✓ " else "") + speaker.name +
                                        if (pack.speakers.size > 1) " — ${speaker.description}" else "",
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            IconButton(
                                onClick = { onPreview(ref) },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painterResource(if (isPreviewing) R.drawable.ic_pause else R.drawable.ic_play),
                                    contentDescription = if (isPreviewing) "Stop preview" else "Preview ${speaker.name}",
                                    tint = if (isPreviewing) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDelete) {
                            Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.delete))
                        }
                    }
                }
                PackState.NotInstalled, is PackState.Failed -> {
                    if (state is PackState.Failed) {
                        Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                    }
                    Button(onClick = onDownload, shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.ic_download), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.download_size, pack.downloadSizeMb))
                    }
                }
            }
        }
    }
}
