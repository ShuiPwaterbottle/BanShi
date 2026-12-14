package com.clipvault.app.data.download

import com.clipvault.app.domain.model.DownloadRecord

sealed interface DownloadProgress {
    data object Idle : DownloadProgress

    data class Downloading(
        val bytesRead: Long,
        val totalBytes: Long,
        val progressFraction: Float?
    ) : DownloadProgress

    data class Completed(val record: DownloadRecord) : DownloadProgress

    data object Cancelled : DownloadProgress

    data class Failed(val message: String) : DownloadProgress
}
