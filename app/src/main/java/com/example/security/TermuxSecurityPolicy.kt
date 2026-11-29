package com.example.security

import com.example.engine.TermuxConstants

/**
 * Security policy governing all Termux RUN_COMMAND invocations from LoopCast Studio.
 *
 * Guarantees:
 * - Only explicitly allowlisted Termux executables can be invoked.
 * - Arbitrary shell commands from untrusted inputs are never executed.
 * - Arguments are passed strictly as argument arrays and validated against null bytes / invalid paths.
 * - Sensitive Termux configuration files (~/.termux) are never exposed or modified directly.
 * - Explicit user consent is required before any external command execution occurs.
 */
object TermuxSecurityPolicy {

    private val ALLOWED_PUBLIC_EXECUTABLES = setOf(
        TermuxConstants.FFMPEG_PATH,
        TermuxConstants.PYTHON_PATH,
        TermuxConstants.YT_DLP_PATH,
        TermuxConstants.PIP_PATH,
        TermuxConstants.PKILL_PATH
    )

    private val ALLOWED_STOP_TARGETS = setOf("ffmpeg", "yt-dlp")

    sealed class ValidationResult {
        data object Valid : ValidationResult()
        data class Rejected(val reason: String) : ValidationResult()
    }

    fun validateApprovedCommand(
        executablePath: String,
        arguments: List<String>,
        workDir: String,
        userConsentGranted: Boolean,
        isInternalDiagnosticScript: Boolean = false,
        isInternalMetadataProbe: Boolean = false
    ): ValidationResult {
        if (!userConsentGranted) {
            return ValidationResult.Rejected(
                "Explicit user consent is required before LoopCast can execute commands in Termux."
            )
        }

        if (executablePath.isBlank() || executablePath.contains('\u0000') || executablePath.contains("..")) {
            return ValidationResult.Rejected("Invalid executable path.")
        }

        if (isInternalDiagnosticScript) {
            if (executablePath != TermuxConstants.SH_PATH) {
                return ValidationResult.Rejected("Internal diagnostic probe must use ${TermuxConstants.SH_PATH}.")
            }
        } else if (isInternalMetadataProbe) {
            if (executablePath != TermuxConstants.PYTHON_PATH) {
                return ValidationResult.Rejected("Internal metadata probe must use ${TermuxConstants.PYTHON_PATH}.")
            }
        } else if (executablePath !in ALLOWED_PUBLIC_EXECUTABLES) {
            return ValidationResult.Rejected(
                "Blocked unapproved executable '$executablePath'. Only LoopCast allowlisted Termux binaries are permitted."
            )
        }

        if (!isValidTermuxWorkDir(workDir)) {
            return ValidationResult.Rejected(
                "Blocked unsafe working directory '$workDir'. Must reside inside ${TermuxConstants.TERMUX_HOME}."
            )
        }

        if (arguments.any { it.contains('\u0000') }) {
            return ValidationResult.Rejected("Command arguments contain illegal null bytes.")
        }

        // Strict operation-specific allowlists for management tools
        when (executablePath) {
            TermuxConstants.PKILL_PATH -> {
                if (arguments.size != 2 || arguments[0] != "-INT" || arguments[1] !in ALLOWED_STOP_TARGETS) {
                    return ValidationResult.Rejected(
                        "pkill is strictly restricted to stopping managed ffmpeg or yt-dlp processes."
                    )
                }
            }
            TermuxConstants.PIP_PATH -> {
                val allowed = listOf("install", "-U", "yt-dlp")
                if (arguments != allowed) {
                    return ValidationResult.Rejected(
                        "pip is strictly restricted to updating yt-dlp."
                    )
                }
            }
            TermuxConstants.PYTHON_PATH -> {
                if (isInternalMetadataProbe) {
                    val validStaticProbe = arguments.size == 4 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_YTDLP_METADATA_PROBE_PY &&
                        arguments[2] == TermuxConstants.YT_DLP_PATH &&
                        InputValidator.isValidDownloadUrl(arguments[3])
                    if (!validStaticProbe) {
                        return ValidationResult.Rejected(
                            "Blocked invalid metadata probe arguments. Only LoopCast's static yt-dlp extractor with a validated URL is permitted."
                        )
                    }
                } else {
                    // Only version check is permitted directly unless an approved LoopCast script path is provided
                    val isVersionCheck = arguments == listOf("--version")
                    val isApprovedScript = arguments.isNotEmpty() &&
                        isSafeLoopCastFilePath(arguments.first()) &&
                        arguments.first().startsWith("${TermuxConstants.LOOPCAST_ROOT_DIR}/")
                    if (!isVersionCheck && !isApprovedScript) {
                        return ValidationResult.Rejected(
                            "Direct Python execution is restricted to version checks and approved LoopCast scripts."
                        )
                    }
                }
            }
        }

        return ValidationResult.Valid
    }

    fun isValidTermuxWorkDir(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000') || trimmed.contains('\n') || trimmed.contains('\r')) {
            return false
        }
        val segments = trimmed.split('/')
        if (segments.any { it == ".." }) return false
        return trimmed == TermuxConstants.TERMUX_HOME ||
            trimmed.startsWith("${TermuxConstants.TERMUX_HOME}/")
    }

    fun isSafeLoopCastFilePath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.length > 1024) return false
        if (trimmed.contains('\u0000') || trimmed.contains('\n') || trimmed.contains('\r')) return false
        if (trimmed.split('/').any { it == ".." }) return false
        // Never allow targeting Termux private configuration or SSH/key directories
        val forbiddenPrefixes = listOf(
            "${TermuxConstants.TERMUX_HOME}/.termux",
            "${TermuxConstants.TERMUX_HOME}/.ssh",
            "/data/data/com.termux/files/usr/etc"
        )
        if (forbiddenPrefixes.any { trimmed == it || trimmed.startsWith("$it/") }) {
            return false
        }
        return trimmed.startsWith("/") && !trimmed.startsWith("/proc/") && !trimmed.startsWith("/sys/")
    }

    fun sanitizeTermuxWorkspaceDir(candidate: String): String {
        val cleaned = candidate.trim().trimEnd('/')
        return if (isValidTermuxWorkDir(cleaned) && !cleaned.startsWith("${TermuxConstants.TERMUX_HOME}/.termux")) {
            cleaned
        } else {
            TermuxConstants.LOOPCAST_ROOT_DIR
        }
    }
}
