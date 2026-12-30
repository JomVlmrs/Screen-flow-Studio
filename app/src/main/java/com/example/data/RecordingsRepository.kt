package com.example.data

import android.content.Context
import android.os.Environment
import androidx.core.content.FileProvider
import com.example.service.RecordingIntegrityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class RecordingsRepository(private val context: Context) {

    suspend fun getRecordings(): List<RecordingItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<RecordingItem>()
        val storageDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        if (storageDir != null && storageDir.exists()) {
            // Automatically clean up any abandoned temp recordings from interrupted sessions
            RecordingIntegrityGuard.cleanupOrphanTempFiles(storageDir)

            val files = storageDir.listFiles { file ->
                file.isFile && file.extension.lowercase() == "mp4"
            }
            files?.sortedByDescending { it.lastModified() }?.forEach { file ->
                val validation = RecordingIntegrityGuard.validateMp4(file)
                if (!validation.isValid) {
                    return@forEach
                }
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                list.add(
                    RecordingItem(
                        id = file.lastModified(),
                        title = file.name,
                        uri = uri,
                        path = file.absolutePath,
                        durationMs = validation.durationMs,
                        sizeBytes = file.length(),
                        timestamp = file.lastModified()
                    )
                )
            }
        }
        list
    }

    suspend fun deleteRecording(path: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(path)
        if (file.exists()) {
            file.delete()
        } else {
            false
        }
    }
}
