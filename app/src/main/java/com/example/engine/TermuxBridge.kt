package com.example.engine

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.model.TermuxEnvironmentStatus
import com.example.service.TermuxResultReceiver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TermuxCommandOutput(
    val executed: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val errorMessage: String? = null
)

/**
 * Official Termux RUN_COMMAND integration bridge.
 * Verifies real Termux installation, RUN_COMMAND permission, FFmpeg, yt-dlp, and Python
 * without assuming silent shell access.
 */
class TermuxBridge(private val context: Context) {

    fun isTermuxInstalled(): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    TERMUX_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun hasRunCommandPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            TERMUX_RUN_COMMAND_PERMISSION
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun runExecutable(
        executablePath: String,
        arguments: List<String>,
        workDir: String = TERMUX_HOME,
        background: Boolean = true,
        timeoutMs: Long = 15_000L
    ): TermuxCommandOutput {
        if (!isTermuxInstalled()) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = "Termux ($TERMUX_PACKAGE) is not installed on this device."
            )
        }
        if (!hasRunCommandPermission()) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = "Permission $TERMUX_RUN_COMMAND_PERMISSION has not been granted."
            )
        }

        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<TermuxCommandOutput>()
        pendingRequests[requestId] = deferred

        val resultIntent = Intent(context, TermuxResultReceiver::class.java).apply {
            putExtra(EXTRA_REQUEST_ID, requestId)
        }
        val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestId.hashCode(),
            resultIntent,
            flags
        )

        val runIntent = Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, executablePath)
            putExtra(EXTRA_ARGUMENTS, arguments.toTypedArray())
            putExtra(EXTRA_WORKDIR, workDir)
            putExtra(EXTRA_BACKGROUND, background)
            putExtra(EXTRA_PENDING_INTENT, pendingIntent)
        }

        val startError = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(runIntent)
            } else {
                context.startService(runIntent)
            }
            null
        }.getOrElse { it.message ?: "Failed to invoke Termux RUN_COMMAND service." }

        if (startError != null) {
            pendingRequests.remove(requestId)
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorMessage = "$startError Ensure allow-external-apps=true is set in ~/.termux/termux.properties."
            )
        }

        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingRequests.remove(requestId)
        return result ?: TermuxCommandOutput(
            executed = false,
            exitCode = -1,
            stdout = "",
            stderr = "",
            errorMessage = "Timed out waiting for Termux response. Verify allow-external-apps=true in ~/.termux/termux.properties."
        )
    }

    suspend fun inspectEnvironment(): TermuxEnvironmentStatus {
        val installed = isTermuxInstalled()
        val permission = hasRunCommandPermission()
        if (!installed) {
            return TermuxEnvironmentStatus(
                termuxInstalled = false,
                runCommandPermissionGranted = permission,
                lastCheckedAt = System.currentTimeMillis(),
                diagnosticMessage = "Termux is not installed. Install the F-Droid Termux build to enable Mobile Only processing."
            )
        }
        if (!permission) {
            return TermuxEnvironmentStatus(
                termuxInstalled = true,
                runCommandPermissionGranted = false,
                lastCheckedAt = System.currentTimeMillis(),
                diagnosticMessage = "Termux detected, but RUN_COMMAND permission is not granted yet. Grant permission and enable allow-external-apps=true."
            )
        }

        val probeFfmpeg = runExecutable(
            executablePath = "$TERMUX_BIN/ffmpeg",
            arguments = listOf("-version"),
            timeoutMs = 8000L
        )
        val ffmpegOk = probeFfmpeg.executed && probeFfmpeg.exitCode == 0
        val ffmpegVer = if (ffmpegOk) probeFfmpeg.stdout.lineSequence().firstOrNull()?.trim() else null

        val probeYtdlp = runExecutable(
            executablePath = "$TERMUX_BIN/yt-dlp",
            arguments = listOf("--version"),
            timeoutMs = 8000L
        )
        val ytdlpOk = probeYtdlp.executed && probeYtdlp.exitCode == 0
        val ytdlpVer = if (ytdlpOk) probeYtdlp.stdout.trim().take(32) else null

        val probePython = runExecutable(
            executablePath = "$TERMUX_BIN/python3",
            arguments = listOf("--version"),
            timeoutMs = 8000L
        )
        val pythonOk = probePython.executed && probePython.exitCode == 0
        val pythonVer = if (pythonOk) probePython.stdout.trim().take(32) else null

        val detectedEncoders = mutableListOf<String>()
        if (ffmpegOk) {
            val encProbe = runExecutable(
                executablePath = "$TERMUX_BIN/ffmpeg",
                arguments = listOf("-hide_banner", "-encoders"),
                timeoutMs = 8000L
            )
            if (encProbe.executed && encProbe.exitCode == 0) {
                listOf("h264_mediacodec", "hevc_mediacodec", "libx264", "libx265", "aac", "libmp3lame").forEach { enc ->
                    if (encProbe.stdout.contains(enc)) detectedEncoders += enc
                }
            }
        }

        val commOk = probeFfmpeg.executed || probeYtdlp.executed || probePython.executed
        val summary = when {
            ffmpegOk && ytdlpOk && pythonOk ->
                "Termux Mobile Engine verified and ready (${detectedEncoders.joinToString(", ").ifEmpty { "libx264" }})."
            !commOk ->
                probeFfmpeg.errorMessage ?: "Could not communicate with Termux. Enable allow-external-apps=true in ~/.termux/termux.properties."
            else -> buildString {
                append("Partial setup: ")
                if (!ffmpegOk) append("FFmpeg missing; ")
                if (!ytdlpOk) append("yt-dlp missing; ")
                if (!pythonOk) append("Python missing; ")
                append("run the bootstrap setup script inside Termux.")
            }
        }

        return TermuxEnvironmentStatus(
            termuxInstalled = true,
            runCommandPermissionGranted = true,
            ffmpegAvailable = ffmpegOk,
            ffmpegVersion = ffmpegVer,
            ytdlpAvailable = ytdlpOk,
            ytdlpVersion = ytdlpVer,
            pythonAvailable = pythonOk,
            pythonVersion = pythonVer,
            communicationVerified = commOk,
            detectedEncoders = detectedEncoders,
            lastCheckedAt = System.currentTimeMillis(),
            diagnosticMessage = summary
        )
    }

    fun getBootstrapScript(): String = """
        mkdir -p ~/.termux ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted
        grep -q "allow-external-apps" ~/.termux/termux.properties 2>/dev/null || echo "allow-external-apps = true" >> ~/.termux/termux.properties
        pkg update -y && pkg install -y ffmpeg python
        pip install -U yt-dlp
        termux-setup-storage
        termux-reload-settings
    """.trimIndent()

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val TERMUX_RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
        const val EXTRA_REQUEST_ID = "loopcast_request_id"
        const val TERMUX_BIN = "/data/data/com.termux/files/usr/bin"
        const val TERMUX_HOME = "/data/data/com.termux/files/home"

        private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<TermuxCommandOutput>>()

        fun deliverResult(
            requestId: String,
            exitCode: Int,
            stdout: String,
            stderr: String,
            errCode: Int,
            errMsg: String
        ) {
            val deferred = pendingRequests.remove(requestId) ?: return
            deferred.complete(
                TermuxCommandOutput(
                    executed = errCode == 0,
                    exitCode = exitCode,
                    stdout = stdout,
                    stderr = stderr,
                    errorMessage = if (errCode != 0) errMsg.ifBlank { "Termux error code $errCode" } else null
                )
            )
        }
    }
}
