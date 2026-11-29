package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloaderScreen(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val probed by viewModel.probedDownload.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbingUrl.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val history by viewModel.downloadHistory.collectAsStateWithLifecycle()

    var urlInput by remember { mutableStateOf("") }
    var batchUrls by remember { mutableStateOf("") }
    var selectedFormatId by remember(probed) { mutableStateOf(probed?.formats?.firstOrNull()?.formatId ?: "") }
    var audioOnly by remember { mutableStateOf(false) }
    var extractMp3 by remember { mutableStateOf(false) }
    var remuxMp4 by remember { mutableStateOf(true) }
    var showFullDescription by remember(probed) { mutableStateOf(false) }
    var showAllAutoCaptions by remember(probed) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "yt-dlp Media Downloader",
                subtitle = "Active engine: ${settings.operatingMode.label} • Respects DRM & site access controls",
                trailing = {
                    OutlinedButton(
                        onClick = { viewModel.updateYtDlpEngine() },
                        enabled = !isBusy,
                        modifier = Modifier.testTag("update_ytdlp_button")
                    ) {
                        Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Update yt-dlp", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Update")
                    }
                }
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Media URL (http:// or https://)") },
                placeholder = { Text("https://...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("downloader_url_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.probeDownloadUrl(urlInput) },
                    enabled = !isProbing && urlInput.isNotBlank(),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("downloader_probe_button")
                ) {
                    if (isProbing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Search, contentDescription = "Extract Formats", modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Extract Info")
                }

                Button(
                    onClick = {
                        val selectedFmt = probed?.formats?.firstOrNull { it.formatId == selectedFormatId }
                        val resolvedFormatArg = when {
                            selectedFormatId.isBlank() -> ""
                            !audioOnly && selectedFmt?.isVideoOnly == true ->
                                "${selectedFmt.formatId}+bestaudio/${selectedFmt.formatId}"
                            else -> selectedFormatId
                        }
                        viewModel.startDownloadTask(
                            url = urlInput.trim(),
                            title = probed?.title ?: urlInput.trim(),
                            formatId = resolvedFormatArg,
                            audioOnly = audioOnly,
                            extractMp3 = extractMp3,
                            remuxMp4 = remuxMp4
                        )
                    },
                    enabled = urlInput.isNotBlank(),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("downloader_start_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Start Download", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Audio Only", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = audioOnly, onCheckedChange = { audioOnly = it })
            }
            if (audioOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Extract to MP3 (FFmpeg)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = extractMp3, onCheckedChange = { extractMp3 = it })
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Remux / Convert to MP4", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = remuxMp4, onCheckedChange = { remuxMp4 = it })
                }
            }
        }

        // Probed Media Information & Real Format Selection
        if (probed != null) {
            val info = probed!!
            val videoFormats = info.videoFormats
            val audioFormats = info.audioFormats

            StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.6f)) {
                if (!info.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = info.thumbnailUrl,
                        contentDescription = "Thumbnail for ${info.title}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .testTag("downloader_thumbnail")
                    )
                }

                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("downloader_video_title")
                )

                val metaLine = buildList {
                    add(info.channelName.ifBlank { info.uploader })
                    if (info.durationSeconds > 0L) add(formatDuration(info.durationSeconds))
                    if (info.videoId.isNotBlank()) add("ID: ${info.videoId}")
                    add(info.extractor)
                }.joinToString(" • ")
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )

                if (info.description.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = info.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (showFullDescription) 24 else 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (info.description.length > 160) {
                            TextButton(
                                onClick = { showFullDescription = !showFullDescription },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text(if (showFullDescription) "Show Less" else "Show Description")
                            }
                        }
                    }
                }

                if (videoFormats.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = "Video Formats",
                            tint = ElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Video Formats (${videoFormats.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    if (info.availableResolutions.isNotEmpty()) {
                        Text(
                            "Resolutions: ${info.availableResolutions.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        videoFormats.take(24).forEach { fmt ->
                            val sizeStr = fmt.filesizeBytes?.let { " • ${formatBytes(it)}" } ?: ""
                            val muxHint = if (fmt.isVideoOnly) " +A" else ""
                            FilterChip(
                                selected = selectedFormatId == fmt.formatId && !audioOnly,
                                onClick = {
                                    selectedFormatId = fmt.formatId
                                    audioOnly = false
                                },
                                label = {
                                    Text("${fmt.displayResolutionLabel} ${fmt.ext.uppercase()}$muxHint$sizeStr")
                                }
                            )
                        }
                    }
                }

                if (audioFormats.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = "Audio Formats",
                            tint = StudioEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Audio Tracks (${audioFormats.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        audioFormats.take(18).forEach { fmt ->
                            val sizeStr = fmt.filesizeBytes?.let { " • ${formatBytes(it)}" } ?: ""
                            FilterChip(
                                selected = selectedFormatId == fmt.formatId && audioOnly,
                                onClick = {
                                    selectedFormatId = fmt.formatId
                                    audioOnly = true
                                },
                                label = {
                                    Text("${fmt.displayResolutionLabel} ${fmt.ext.uppercase()}$sizeStr")
                                }
                            )
                        }
                    }
                }

                if (info.subtitles.isNotEmpty() || info.automaticCaptions.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.ClosedCaption,
                            contentDescription = "Subtitles and Captions",
                            tint = SignalAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Subtitles (${info.subtitles.size}) • Auto-Captions (${info.automaticCaptions.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    if (info.subtitles.isNotEmpty()) {
                        Text(
                            "Subtitles: " + info.subtitles.take(12).joinToString(", ") { track ->
                                if (track.name.equals(track.languageCode, ignoreCase = true)) {
                                    track.languageCode
                                } else {
                                    "${track.name} (${track.languageCode})"
                                }
                            } + if (info.subtitles.size > 12) " +${info.subtitles.size - 12} more" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (info.automaticCaptions.isNotEmpty()) {
                        val visibleAuto = if (showAllAutoCaptions) info.automaticCaptions else info.automaticCaptions.take(10)
                        Text(
                            "Auto-captions: " + visibleAuto.joinToString(", ") { track ->
                                if (track.name.equals(track.languageCode, ignoreCase = true)) {
                                    track.languageCode
                                } else {
                                    "${track.name} (${track.languageCode})"
                                }
                            } + if (!showAllAutoCaptions && info.automaticCaptions.size > 10) {
                                " +${info.automaticCaptions.size - 10} more"
                            } else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (info.automaticCaptions.size > 10) {
                            TextButton(
                                onClick = { showAllAutoCaptions = !showAllAutoCaptions },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text(
                                    if (showAllAutoCaptions) "Collapse Caption List"
                                    else "Show All ${info.automaticCaptions.size} Auto-Captions"
                                )
                            }
                        }
                    }
                }
            }
        }

        // Batch Download Queue
        StudioPanelCard {
            StudioSectionHeader(
                title = "Batch Download Queue",
                subtitle = "Paste one URL per line to enqueue multiple downloads"
            )
            OutlinedTextField(
                value = batchUrls,
                onValueChange = { batchUrls = it },
                label = { Text("Batch URLs (one per line)") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    val urls = batchUrls.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
                    urls.forEach { u ->
                        viewModel.startDownloadTask(
                            url = u,
                            title = u,
                            formatId = "",
                            audioOnly = audioOnly,
                            extractMp3 = extractMp3,
                            remuxMp4 = remuxMp4
                        )
                    }
                    batchUrls = ""
                },
                enabled = batchUrls.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("downloader_batch_start")
            ) {
                Text("Start Batch Queue")
            }
        }

        // Download History
        StudioPanelCard {
            StudioSectionHeader(title = "Download History", subtitle = "${history.size} recorded item(s)")
            if (history.isEmpty()) {
                Text("No downloads executed yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                history.take(15).forEach { dl ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(dl.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                StatusLedBadge(
                                    label = dl.status,
                                    color = when (dl.status) {
                                        "COMPLETED" -> StudioEmerald
                                        "FAILED" -> BroadcastCrimson
                                        else -> SignalAmber
                                    }
                                )
                            }
                            Text("${dl.engineDevice} • Format: ${dl.formatId} • ${dl.outputPath}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!dl.errorMessage.isNullOrBlank()) {
                                Text(dl.errorMessage, style = MaterialTheme.typography.labelSmall, color = BroadcastCrimson)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
