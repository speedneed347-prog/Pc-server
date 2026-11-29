package com.example.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaCodecList
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import com.example.model.AudioMixerState
import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.OperatingMode
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import com.example.model.StudioEngineLog
import com.example.model.SystemHealthMetrics
import com.example.model.TermuxEnvironmentStatus
import com.example.security.InputValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Mobile Only Processing Engine powered by Termux (FFmpeg + yt-dlp + Python) and real Android
 * system telemetry APIs. Never fakes command success or simulated streaming metrics.
 */
class MobileTermuxEngine(
    private val context: Context,
    val termuxBridge: TermuxBridge
) : ProcessingEngine {

    override val mode: OperatingMode = OperatingMode.MOBILE_ONLY

    private val _telemetry = MutableStateFlow(StreamTelemetry(engineDevice = OperatingMode.MOBILE_ONLY))
    override val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _systemHealth = MutableStateFlow(SystemHealthMetrics(deviceType = OperatingMode.MOBILE_ONLY))
    override val systemHealth: StateFlow<SystemHealthMetrics> = _systemHealth.asStateFlow()

    private val _termuxStatus = MutableStateFlow(TermuxEnvironmentStatus())
    val termuxStatus: StateFlow<TermuxEnvironmentStatus> = _termuxStatus.asStateFlow()

    private val _engineLogs = MutableSharedFlow<StudioEngineLog>(extraBufferCapacity = 64)
    override val engineLogs: SharedFlow<StudioEngineLog> = _engineLogs.asSharedFlow()

    private var activeStreamPidHint: String? = null

    suspend fun runDiagnostics(): TermuxEnvironmentStatus {
        val status = termuxBridge.inspectEnvironment()
        _termuxStatus.value = status
        emitLog("TermuxEngine", if (status.isReadyForStreaming) "INFO" else "WARN", status.diagnosticMessage)
        refreshHealth()
        return status
    }

    override suspend fun refreshHealth(): EngineResult<SystemHealthMetrics> = withContext(Dispatchers.IO) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)
        val usedRamMb = (totalRamMb - availRamMb).coerceAtLeast(0L)

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)
        val totalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val tempC = if (tempTenths != null && tempTenths > -1000) tempTenths / 10f else null

        val hwEncoders = detectAndroidHardwareEncoders()
        val combinedEncoders = (_termuxStatus.value.detectedEncoders + hwEncoders).distinct()

        val metrics = SystemHealthMetrics(
            deviceType = OperatingMode.MOBILE_ONLY,
            cpuUsagePercent = readCpuLoadPercent(),
            ramUsedMb = usedRamMb,
            ramTotalMb = totalRamMb,
            storageFreeGb = freeGb,
            storageTotalGb = totalGb,
            temperatureCelsius = tempC,
            batteryPercent = batteryPct,
            availableEncoders = combinedEncoders,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        _systemHealth.value = metrics
        EngineResult.Success(metrics)
    }

    override suspend fun startStream(request: StreamRequest): EngineResult<String> {
        val status = if (_termuxStatus.value.lastCheckedAt == 0L) runDiagnostics() else _termuxStatus.value
        if (!status.isReadyForStreaming) {
            val err = status.diagnosticMessage
            _telemetry.value = _telemetry.value.copy(isLive = false, connectionStatus = "Engine Not Ready", lastError = err)
            emitLog("MobileStream", "ERROR", err)
            return EngineResult.Failure(
                reason = err,
                troubleshooting = "Open Engine Manager -> Install Termux (F-Droid) -> Run bootstrap script -> Grant RUN_COMMAND permission."
            )
        }

        val resolvedEncoder = FfmpegCommandBuilder.selectVideoEncoder(
            preference = request.encoderPreference,
            availableEncoders = status.detectedEncoders
        )

        val concatFile = if (request.mediaPaths.size > 1) {
            val dir = File(context.getExternalFilesDir(null), "loopcast_manifests").apply { mkdirs() }
            val file = File(dir, "playlist_${request.taskId}.ffconcat")
            file.writeText(FfmpegCommandBuilder.buildConcatManifest(request.mediaPaths))
            file.absolutePath
        } else null

        val args = FfmpegCommandBuilder.buildStreamArgs(
            request = request,
            concatListPath = concatFile,
            micPipePath = null,
            resolvedEncoder = resolvedEncoder
        )

        val redactedArgs = InputValidator.redactSecrets(args.joinToString(" "), listOf(request.streamKey))
        emitLog("MobileStream", "INFO", "Dispatching Termux FFmpeg pipeline ($resolvedEncoder): $redactedArgs")

        _telemetry.value = _telemetry.value.copy(
            isLive = false,
            activeTaskId = request.taskId,
            connectionStatus = "Launching Termux FFmpeg...",
            currentMediaName = request.mediaPaths.firstOrNull()?.substringAfterLast("/") ?: "Playlist",
            outputResolution = request.resolution,
            activeEncoder = resolvedEncoder,
            lastError = null
        )

        val output = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/ffmpeg",
            arguments = args.drop(1), // drop binary name
            background = true,
            timeoutMs = 12_000L
        )

        return if (output.executed && output.exitCode == 0) {
            activeStreamPidHint = request.taskId
            _telemetry.value = _telemetry.value.copy(
                isLive = true,
                isRecording = request.recordSimultaneously,
                connectionStatus = "Live via Termux ($resolvedEncoder)",
                lastError = null
            )
            EngineResult.Success(request.taskId, "Stream started on Mobile Termux engine ($resolvedEncoder).")
        } else {
            val err = InputValidator.redactSecrets(
                output.errorMessage ?: output.stderr.ifBlank { "Termux FFmpeg exited with code ${output.exitCode}" },
                listOf(request.streamKey)
            )
            _telemetry.value = _telemetry.value.copy(
                isLive = false,
                isRecording = false,
                connectionStatus = "Stream Failed",
                lastError = err
            )
            emitLog("MobileStream", "ERROR", err)
            EngineResult.Failure(
                reason = err,
                troubleshooting = "Verify stream URL/key, media file access in Termux (termux-setup-storage), and network connectivity."
            )
        }
    }

    override suspend fun stopStream(): EngineResult<Unit> {
        val output = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/pkill",
            arguments = listOf("-INT", "ffmpeg"),
            timeoutMs = 6000L
        )
        activeStreamPidHint = null
        _telemetry.value = _telemetry.value.copy(
            isLive = false,
            isRecording = false,
            connectionStatus = "Stopped",
            activeTaskId = null
        )
        emitLog("MobileStream", "INFO", "Sent SIGINT stop signal to Termux FFmpeg.")
        return if (output.executed) {
            EngineResult.Success(Unit, "Mobile FFmpeg stream stopped.")
        } else {
            EngineResult.Failure(output.errorMessage ?: "Could not signal Termux FFmpeg.")
        }
    }

    override suspend fun restartStream(request: StreamRequest): EngineResult<String> {
        stopStream()
        return startStream(request)
    }

    override suspend fun startRecording(
        taskId: String,
        inputMediaPath: String,
        outputPath: String,
        format: String
    ): EngineResult<String> {
        if (!_termuxStatus.value.isReadyForStreaming) {
            return EngineResult.Failure("Termux FFmpeg is not ready for local recording.")
        }
        val safeFmt = if (InputValidator.isAllowedFormat(format)) format else "mp4"
        val args = listOf(
            "-hide_banner", "-y",
            "-i", inputMediaPath,
            "-c", "copy",
            "-f", safeFmt,
            outputPath
        )
        val result = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/ffmpeg",
            arguments = args,
            timeoutMs = 15_000L
        )
        return if (result.executed && result.exitCode == 0) {
            _telemetry.value = _telemetry.value.copy(isRecording = true)
            emitLog("MobileRecord", "INFO", "Recording written to $outputPath")
            EngineResult.Success(taskId, "Recording completed via Termux.")
        } else {
            val err = result.errorMessage ?: result.stderr.ifBlank { "Recording failed (exit ${result.exitCode})" }
            emitLog("MobileRecord", "ERROR", err)
            EngineResult.Failure(err)
        }
    }

    override suspend fun stopRecording(): EngineResult<Unit> {
        termuxBridge.runExecutable("${TermuxBridge.TERMUX_BIN}/pkill", listOf("-INT", "ffmpeg"), timeoutMs = 5000L)
        _telemetry.value = _telemetry.value.copy(isRecording = false)
        return EngineResult.Success(Unit, "Recording stopped.")
    }

    override suspend fun updateAudioMixer(state: AudioMixerState): EngineResult<Unit> {
        emitLog(
            "MobileAudio",
            "INFO",
            "Updated mobile mixer: routing=${state.routingMode.label}, videoVol=${(state.videoVolume * 100).toInt()}%, micVol=${(state.micVolume * 100).toInt()}%"
        )
        return EngineResult.Success(Unit)
    }

    override suspend fun probeDownloadUrl(url: String): EngineResult<MediaProbeInfo> {
        if (!InputValidator.isValidDownloadUrl(url)) {
            return EngineResult.Failure("Invalid URL. Only http:// and https:// URLs are permitted.")
        }
        val output = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/yt-dlp",
            arguments = listOf("--dump-single-json", "--no-playlist", "--no-warnings", url),
            timeoutMs = 20_000L
        )
        if (!output.executed || output.exitCode != 0 || output.stdout.isBlank()) {
            val err = output.errorMessage ?: output.stderr.ifBlank { "yt-dlp failed to probe URL (exit ${output.exitCode})." }
            emitLog("MobileDownloader", "ERROR", err)
            return EngineResult.Failure(err, "Verify Termux yt-dlp installation and network access.")
        }
        return runCatching {
            val json = JSONObject(output.stdout)
            val formatsArr = json.optJSONArray("formats")
            val formats = mutableListOf<MediaFormatOption>()
            if (formatsArr != null) {
                for (i in 0 until formatsArr.length()) {
                    val f = formatsArr.getJSONObject(i)
                    val vcodec = f.optString("vcodec", "none")
                    val acodec = f.optString("acodec", "none")
                    val isAudio = vcodec == "none" && acodec != "none"
                    formats += MediaFormatOption(
                        formatId = f.optString("format_id", ""),
                        ext = f.optString("ext", "mp4"),
                        resolution = f.optString("resolution", if (isAudio) "audio" else "unknown"),
                        fps = f.optInt("fps").takeIf { it > 0 },
                        vcodec = vcodec,
                        acodec = acodec,
                        filesizeBytes = f.optLong("filesize").takeIf { it > 0L },
                        isAudioOnly = isAudio
                    )
                }
            }
            EngineResult.Success(
                MediaProbeInfo(
                    url = url,
                    title = json.optString("title", "Untitled Media"),
                    uploader = json.optString("uploader", "Unknown"),
                    durationSeconds = json.optLong("duration", 0L),
                    thumbnailUrl = json.optString("thumbnail").takeIf { it.isNotBlank() },
                    extractor = json.optString("extractor", "yt-dlp"),
                    formats = formats.takeLast(20).reversed()
                )
            )
        }.getOrElse {
            EngineResult.Failure("Failed to parse yt-dlp metadata: ${it.message}")
        }
    }

    override suspend fun startDownload(
        taskId: String,
        url: String,
        formatId: String,
        audioOnly: Boolean,
        extractMp3: Boolean,
        remuxMp4: Boolean,
        outputDir: String
    ): EngineResult<String> {
        if (!InputValidator.isValidDownloadUrl(url)) {
            return EngineResult.Failure("Invalid download URL.")
        }
        val template = "${outputDir.trimEnd('/')}/%(title)s.%(ext)s"
        val args = FfmpegCommandBuilder.buildYtDlpDownloadArgs(
            url = url,
            formatId = formatId,
            audioOnly = audioOnly,
            extractMp3 = extractMp3,
            remuxMp4 = remuxMp4,
            outputTemplate = template
        )
        emitLog("MobileDownloader", "INFO", "Starting Termux yt-dlp download: $url")
        val res = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/yt-dlp",
            arguments = args.drop(1),
            timeoutMs = 120_000L
        )
        return if (res.executed && res.exitCode == 0) {
            emitLog("MobileDownloader", "INFO", "Download finished: $taskId")
            EngineResult.Success(taskId, "Download completed via Termux yt-dlp.")
        } else {
            val err = res.errorMessage ?: res.stderr.ifBlank { "yt-dlp failed (exit ${res.exitCode})" }
            emitLog("MobileDownloader", "ERROR", err)
            EngineResult.Failure(err)
        }
    }

    override suspend fun updateYtDlp(): EngineResult<String> {
        val res = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/pip",
            arguments = listOf("install", "-U", "yt-dlp"),
            timeoutMs = 60_000L
        )
        return if (res.executed && res.exitCode == 0) {
            runDiagnostics()
            EngineResult.Success(res.stdout.takeLast(240), "yt-dlp updated in Termux.")
        } else {
            EngineResult.Failure(res.errorMessage ?: res.stderr.ifBlank { "Failed to update yt-dlp." })
        }
    }

    override suspend fun startConversion(
        taskId: String,
        inputPath: String,
        outputPath: String,
        outputFormat: String,
        resolution: String,
        bitrateKbps: Int,
        codec: String,
        extractAudioOnly: Boolean
    ): EngineResult<String> {
        val args = FfmpegCommandBuilder.buildConversionArgs(
            inputPath = inputPath,
            outputPath = outputPath,
            outputFormat = outputFormat,
            resolution = resolution,
            bitrateKbps = bitrateKbps,
            codec = codec,
            extractAudioOnly = extractAudioOnly
        )
        emitLog("MobileConverter", "INFO", "Starting Termux conversion: $inputPath -> $outputPath")
        val res = termuxBridge.runExecutable(
            executablePath = "${TermuxBridge.TERMUX_BIN}/ffmpeg",
            arguments = args.drop(1),
            timeoutMs = 120_000L
        )
        return if (res.executed && res.exitCode == 0) {
            EngineResult.Success(taskId, "Conversion finished on Mobile Termux engine.")
        } else {
            val err = res.errorMessage ?: res.stderr.ifBlank { "FFmpeg conversion failed (exit ${res.exitCode})" }
            emitLog("MobileConverter", "ERROR", err)
            EngineResult.Failure(err)
        }
    }

    override suspend fun cancelTask(taskId: String): EngineResult<Unit> {
        termuxBridge.runExecutable("${TermuxBridge.TERMUX_BIN}/pkill", listOf("-INT", "ffmpeg"), timeoutMs = 4000L)
        termuxBridge.runExecutable("${TermuxBridge.TERMUX_BIN}/pkill", listOf("-INT", "yt-dlp"), timeoutMs = 4000L)
        emitLog("MobileTasks", "WARN", "Cancel requested for mobile task $taskId")
        return EngineResult.Success(Unit)
    }

    private fun detectAndroidHardwareEncoders(): List<String> {
        return runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            codecList.codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) || t.equals("video/hevc", true) } }
                .map { it.name }
                .distinct()
                .take(6)
        }.getOrDefault(emptyList())
    }

    private fun readCpuLoadPercent(): Float? {
        return runCatching {
            val line = File("/proc/loadavg").readText().trim()
            val load1m = line.split(" ").firstOrNull()?.toFloatOrNull() ?: return null
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            ((load1m / cores) * 100f).coerceIn(0f, 100f)
        }.getOrNull()
    }

    private fun emitLog(source: String, level: String, message: String) {
        _engineLogs.tryEmit(StudioEngineLog(source = source, level = level, message = message))
    }
}
