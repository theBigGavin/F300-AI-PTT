package com.f300.aiptt

/** What to do with an existing partial APK and the server's response to a Range request. */
internal enum class DownloadAction {
    /** No usable partial file (or server ignored Range with 200): truncate and download from byte 0. */
    START_FRESH,

    /** Server accepted `Range: bytes=<existing>-` with a matching 206 Content-Range: append. */
    RESUME,

    /** Server answered 206 but the range does not match our partial file: discard it and restart. */
    RESTART_FRESH,
}

/**
 * Pure, JVM-testable decisions for resumable OTA downloads. Keeping this Android-free lets the
 * range-validation rules be unit tested without a device or a real HTTP server.
 */
internal object UpdateDownloadPlan {
    /** Extra headroom reserved beyond the APK itself so the final rename/install is not starved. */
    const val SPACE_MARGIN_BYTES: Long = 8L * 1024L * 1024L

    /**
     * @param existingBytes bytes already present in the `.part` file (0 when none)
     * @param totalSize signed manifest size
     * @param responseCode HTTP status of the download request
     * @param contentRange Content-Range response header (may be null/malformed)
     */
    fun actionFor(existingBytes: Long, totalSize: Long, responseCode: Int, contentRange: String?): DownloadAction {
        if (totalSize <= 0L) return DownloadAction.RESTART_FRESH
        val usablePartial = existingBytes in 1 until totalSize
        return when (responseCode) {
            200 -> DownloadAction.START_FRESH
            206 -> {
                if (!usablePartial) return DownloadAction.RESTART_FRESH
                val match = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$").find(contentRange.orEmpty().trim())
                    ?: return DownloadAction.RESTART_FRESH
                val start = match.groupValues[1].toLongOrNull() ?: return DownloadAction.RESTART_FRESH
                val end = match.groupValues[2].toLongOrNull() ?: return DownloadAction.RESTART_FRESH
                val total = match.groupValues[3].toLongOrNull()
                if (start != existingBytes || end != totalSize - 1L) return DownloadAction.RESTART_FRESH
                if (total != null && total != totalSize) return DownloadAction.RESTART_FRESH
                DownloadAction.RESUME
            }
            // 416 / other non-success statuses are handled by the caller as failures. Treat them as
            // "do not append" so a stale partial file can never be mixed into a fresh response.
            else -> DownloadAction.RESTART_FRESH
        }
    }

    /** Returns a friendly Chinese error when the target volume cannot hold the APK plus margin. */
    fun freeSpaceError(usableBytes: Long, requiredBytes: Long, marginBytes: Long = SPACE_MARGIN_BYTES): String? {
        if (requiredBytes <= 0L) return null
        val needed = requiredBytes + marginBytes
        if (usableBytes >= needed) return null
        return "存储空间不足：需要约 ${megabytes(needed)} MB，当前可用 ${megabytes(usableBytes)} MB，请清理空间后重试"
    }

    /** Whole megabytes rounded up (for user-facing storage copy). */
    fun megabytes(bytes: Long): Long {
        if (bytes <= 0L) return 0L
        return (bytes + 1024L * 1024L - 1L) / (1024L * 1024L)
    }
}
