package com.example.engine

import com.example.model.ActiveDownloadProgress
import com.example.model.DownloadMode
import com.example.storage.PersonalMediaStorageManager
import com.example.storage.VerifiedMediaInfo
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class TransferredMediaFile(
    val taskId: String,
    val localLibraryFile: File,
    val extension: String,
    val fileSizeBytes: Long,
    val sha256Hex: String,
    val verification: VerifiedMediaInfo
)

data class BridgeJobRegistration(
    val taskId: String,
    val bridgeBaseUrl: String,
    val bearerToken: String
)

/**
 * Loopback-only (`127.0.0.1`) authenticated Termux-to-LoopCast file transfer and live progress bridge.
 *
 * Why this architecture is required:
 * Android sandboxing prevents LoopCast APK from directly reading Termux's private filesystem
 * (`/data/data/com.termux/files/home/loopcast/downloads`). Instead, Termux's download worker:
 *  1. Streams real-time yt-dlp progress via `POST /progress/<taskId>` (and receives cancel signals).
 *  2. Streams the finished media file via `PUT /upload/<taskId>` with its SHA-256 checksum.
 *  3. LoopCast checks free storage, streams to `loopcast_temp_staging/<taskId>.part`, verifies
 *     byte count + SHA-256 + playable media container header, and atomically moves the verified file
 *     into LoopCast's private `loopcast_personal_library` directory before returning HTTP 200 OK.
 *
 * Security:
 * - Strictly bound to `InetAddress.getLoopbackAddress()` (127.0.0.1) — never exposed to Wi-Fi/LAN.
 * - Every job uses a fresh 256-bit `SecureRandom` Bearer token compared in constant time.
 */
class TermuxDownloadBridgeServer(
    private val storageManager: PersonalMediaStorageManager
) {
    private data class ActiveJobContext(
        val taskId: String,
        val title: String,
        val url: String,
        val mode: DownloadMode,
        val resolutionLabel: String,
        val bearerTokenBytes: ByteArray,
        val onProgress: (ActiveDownloadProgress) -> Unit,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var transferredFile: TransferredMediaFile? = null,
        @Volatile var transferError: String? = null
    )

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)
    private val jobs = ConcurrentHashMap<String, ActiveJobContext>()
    private val secureRandom = SecureRandom()

    val isRunning: Boolean
        get() = running.get()

    val port: Int
        get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun ensureStarted(): Int {
        if (running.get() && serverSocket != null && !serverSocket!!.isClosed) {
            return serverSocket!!.localPort
        }
        val socket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        serverSocket = socket
        running.set(true)
        executor.execute { acceptLoop(socket) }
        return socket.localPort
    }

    fun registerJob(
        taskId: String,
        title: String,
        url: String,
        mode: DownloadMode,
        resolutionLabel: String,
        onProgress: (ActiveDownloadProgress) -> Unit
    ): BridgeJobRegistration {
        val listenPort = ensureStarted()
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val tokenHex = tokenBytes.joinToString("") { "%02x".format(it) }
        jobs[taskId] = ActiveJobContext(
            taskId = taskId,
            title = title,
            url = url,
            mode = mode,
            resolutionLabel = resolutionLabel,
            bearerTokenBytes = tokenHex.toByteArray(Charsets.UTF_8),
            onProgress = onProgress
        )
        return BridgeJobRegistration(
            taskId = taskId,
            bridgeBaseUrl = "http://127.0.0.1:$listenPort",
            bearerToken = tokenHex
        )
    }

    fun requestCancel(taskId: String) {
        jobs[taskId]?.cancelled?.set(true)
    }

    fun isCancelled(taskId: String): Boolean = jobs[taskId]?.cancelled?.get() == true

    fun consumeTransferredFile(taskId: String): Pair<TransferredMediaFile?, String?> {
        val job = jobs.remove(taskId) ?: return null to "Download transfer session not found."
        return job.transferredFile to job.transferError
    }

    fun unregisterJob(taskId: String) {
        jobs.remove(taskId)
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        jobs.clear()
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            try {
                val client = server.accept()
                executor.execute { handleClient(client) }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 180_000
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val output = client.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeJsonResponse(output, 400, "Bad Request", """{"ok":false,"error":"Malformed request line"}""")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val path = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            val segments = path.trimStart('/').split('/')
            if (segments.size != 2) {
                writeJsonResponse(output, 404, "Not Found", """{"ok":false,"error":"Unknown endpoint"}""")
                return
            }
            val action = segments[0]
            val taskId = segments[1]
            val job = jobs[taskId]
            if (job == null) {
                writeJsonResponse(output, 404, "Not Found", """{"ok":false,"error":"Unknown task session"}""")
                return
            }

            // Constant-time Bearer token validation
            val authHeader = headers["authorization"].orEmpty()
            val suppliedToken = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                authHeader.substring(7).trim()
            } else ""
            val authorized = suppliedToken.isNotEmpty() && MessageDigest.isEqual(
                suppliedToken.toByteArray(Charsets.UTF_8),
                job.bearerTokenBytes
            )
            if (!authorized) {
                writeJsonResponse(output, 401, "Unauthorized", """{"ok":false,"error":"Invalid bridge token"}""")
                return
            }

            when {
                method == "POST" && action == "progress" -> handleProgressPost(input, output, headers, job)
                method == "PUT" && action == "upload" -> handleMediaUploadPut(input, output, headers, job)
                else -> writeJsonResponse(output, 405, "Method Not Allowed", """{"ok":false,"error":"Method not allowed"}""")
            }
        }
    }

    private fun handleProgressPost(
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        job: ActiveJobContext
    ) {
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_PROGRESS_BODY_BYTES) ?: 0
        val bodyBytes = readExactBytes(input, contentLength)
        runCatching {
            val bodyText = bodyBytes.toString(Charsets.UTF_8)
            if (bodyText.isNotBlank()) {
                val json = JSONObject(bodyText)
                val progress = ActiveDownloadProgress(
                    taskId = job.taskId,
                    title = job.title,
                    url = job.url,
                    mode = job.mode,
                    resolutionLabel = job.resolutionLabel,
                    stage = json.optString("stage", "Downloading").ifBlank { "Downloading" },
                    progressPercent = json.optDouble("percent", 0.0).toFloat().coerceIn(0f, 100f),
                    downloadedBytes = json.optLong("downloaded_bytes", 0L).coerceAtLeast(0L),
                    totalBytes = json.optLong("total_bytes", 0L).coerceAtLeast(0L),
                    speedBytesPerSec = json.optLong("speed_bps", 0L).coerceAtLeast(0L),
                    etaSeconds = json.optLong("eta_sec", -1L),
                    isCancellable = !job.cancelled.get()
                )
                job.onProgress(progress)
            }
        }
        val cancelFlag = job.cancelled.get()
        writeJsonResponse(output, 200, "OK", """{"ok":true,"cancel":$cancelFlag}""")
    }

    private fun handleMediaUploadPut(
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        job: ActiveJobContext
    ) {
        if (job.cancelled.get()) {
            job.transferError = "Download cancelled by user."
            writeJsonResponse(output, 499, "Client Closed Request", """{"ok":false,"error":"Cancelled"}""")
            return
        }

        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength <= 0L || contentLength > MAX_UPLOAD_BYTES) {
            val msg = "Invalid upload Content-Length ($contentLength)."
            job.transferError = msg
            writeJsonResponse(output, 400, "Bad Request", """{"ok":false,"error":"$msg"}""")
            return
        }

        if (!storageManager.hasSufficientSpace(contentLength)) {
            val msg = "Insufficient device storage to save downloaded file (${contentLength / (1024 * 1024)} MB required plus headroom)."
            job.transferError = msg
            writeJsonResponse(output, 507, "Insufficient Storage", """{"ok":false,"error":"$msg"}""")
            return
        }

        val rawExt = headers["x-file-ext"].orEmpty().trim().trimStart('.').lowercase(Locale.US)
        val rawTitleHeader = headers["x-file-title"]?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
        }?.takeIf { it.isNotBlank() } ?: job.title
        val expectedSha256 = headers["x-file-sha256"]?.trim()?.takeIf { it.length == 64 }

        val partFile = storageManager.createStagingPartFile(job.taskId)
        val digest = MessageDigest.getInstance("SHA-256")
        var totalRead = 0L

        val streamResult = runCatching {
            FileOutputStream(partFile).use { fos ->
                val buffer = ByteArray(64 * 1024)
                var lastProgressEmitMs = 0L
                while (totalRead < contentLength) {
                    if (job.cancelled.get()) {
                        throw InterruptedException("Download cancelled during transfer.")
                    }
                    val toRead = minOf(buffer.size.toLong(), contentLength - totalRead).toInt()
                    val n = input.read(buffer, 0, toRead)
                    if (n <= 0) break
                    fos.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    totalRead += n

                    val now = System.currentTimeMillis()
                    if (now - lastProgressEmitMs >= 250L || totalRead == contentLength) {
                        lastProgressEmitMs = now
                        val pct = ((totalRead.toDouble() / contentLength.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
                        job.onProgress(
                            ActiveDownloadProgress(
                                taskId = job.taskId,
                                title = job.title,
                                url = job.url,
                                mode = job.mode,
                                resolutionLabel = job.resolutionLabel,
                                stage = "Saving to LoopCast Library",
                                progressPercent = pct,
                                downloadedBytes = totalRead,
                                totalBytes = contentLength,
                                speedBytesPerSec = 0L,
                                etaSeconds = 0L,
                                isCancellable = false
                            )
                        )
                    }
                }
                fos.flush()
            }
        }

        if (streamResult.isFailure || totalRead != contentLength) {
            runCatching { partFile.delete() }
            val reason = streamResult.exceptionOrNull()?.message
                ?: "Incomplete file transfer ($totalRead of $contentLength bytes received)."
            job.transferError = reason
            writeJsonResponse(output, 400, "Bad Request", """{"ok":false,"error":"Transfer incomplete"}""")
            return
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (expectedSha256 != null && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            runCatching { partFile.delete() }
            val reason = "File transfer integrity mismatch (SHA-256 verification failed)."
            job.transferError = reason
            writeJsonResponse(output, 422, "Unprocessable Entity", """{"ok":false,"error":"SHA-256 mismatch"}""")
            return
        }

        val resolvedExt = rawExt.ifBlank { "mp4" }
        val (promotedFile, verification) = storageManager.promoteStagingFileToLibrary(
            stagingPartFile = partFile,
            desiredTitle = rawTitleHeader,
            extension = resolvedExt,
            expectedSha256 = actualSha
        )

        if (promotedFile == null || !verification.isValid) {
            val reason = verification.failureReason ?: "Downloaded file failed media verification."
            job.transferError = reason
            writeJsonResponse(output, 422, "Unprocessable Entity", """{"ok":false,"error":"Media verification failed"}""")
            return
        }

        job.transferredFile = TransferredMediaFile(
            taskId = job.taskId,
            localLibraryFile = promotedFile,
            extension = resolvedExt,
            fileSizeBytes = verification.fileSizeBytes,
            sha256Hex = actualSha,
            verification = verification
        )
        writeJsonResponse(output, 200, "OK", """{"ok":true,"bytes":${verification.fileSizeBytes}}""")
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var gotAny = false
        while (true) {
            val b = input.read()
            if (b == -1) return if (gotAny) baos.toString(Charsets.UTF_8.name()).trimEnd('\r') else null
            gotAny = true
            if (b == '\n'.code) break
            if (baos.size() < 8192) baos.write(b)
        }
        return baos.toString(Charsets.UTF_8.name()).trimEnd('\r')
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun writeJsonResponse(output: OutputStream, statusCode: Int, reason: String, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        runCatching {
            output.write(header)
            output.write(bodyBytes)
            output.flush()
        }
    }

    companion object {
        private const val MAX_PROGRESS_BODY_BYTES = 16 * 1024
        private const val MAX_UPLOAD_BYTES = 16L * 1024L * 1024L * 1024L // 16 GB cap
    }
}
