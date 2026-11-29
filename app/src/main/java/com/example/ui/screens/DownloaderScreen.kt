package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
                        viewModel.startDownloadTask(
                            url = urlInput.trim(),
                            title = probed?.title ?: urlInput.trim(),
                            formatId = selectedFormatId,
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
            StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.6f)) {
                Text(info.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${info.uploader} • ${formatDuration(info.durationSeconds)} • Extractor: ${info.extractor}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Text("Available Formats (${info.formats.size})", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    info.formats.forEach { fmt ->
                        val sizeStr = fmt.filesizeBytes?.let { " • ${formatBytes(it)}" } ?: ""
                        FilterChip(
                            selected = selectedFormatId == fmt.formatId,
                            onClick = {
                                selectedFormatId = fmt.formatId
                                audioOnly = fmt.isAudioOnly
                            },
                            label = { Text("${fmt.resolution} ${fmt.ext.uppercase()}$sizeStr") }
                        )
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
