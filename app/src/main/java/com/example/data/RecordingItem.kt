package com.example.data

import android.net.Uri

data class RecordingItem(
    val id: Long,
    val title: String,
    val uri: Uri,
    val path: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val timestamp: Long
)
