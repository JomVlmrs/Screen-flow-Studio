package com.example.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.example.service.RecordingIntegrityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class RecordingsRepository(private val context: Context) {

    suspend fun getRecordings(customTreeUriString: String = ""): List<RecordingItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<RecordingItem>()
        val storageDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        if (storageDir != null && storageDir.exists()) {
            // Never delete active staging .mp4.tmp files while a recording or export is in progress!
            val activeTempPath = com.example.service.ScreenRecordService.activeTempFilePath
            if (!com.example.service.ScreenRecordService.isRecordingFlow.value &&
                !com.example.service.ScreenRecordService.isSavingFlow.value
            ) {
                RecordingIntegrityGuard.cleanupOrphanTempFiles(storageDir, excludePath = activeTempPath)
            }

            val files = storageDir.listFiles { file ->
                file.isFile && file.extension.lowercase() == "mp4"
            }
            files?.forEach { file ->
                val validation = RecordingIntegrityGuard.validateMp4(file)
                if (!validation.isValid) {
                    return@forEach
                }
                val uri = try {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                } catch (_: Exception) {
                    return@forEach
                }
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

        if (customTreeUriString.isNotBlank()) {
            val treeUri = runCatching { Uri.parse(customTreeUriString) }.getOrNull()
            if (treeUri != null) {
                val customItems = SaveDirectoryHelper.listMp4Documents(context, treeUri)
                list.addAll(customItems)
            }
        }

        list.distinctBy { it.path }.sortedByDescending { it.timestamp }
    }

    suspend fun deleteRecording(path: String): Boolean = withContext(Dispatchers.IO) {
        val safResult = SaveDirectoryHelper.deleteDocumentIfSaf(context, path)
        if (safResult != null) {
            safResult
        } else {
            val file = File(path)
            if (file.exists()) {
                file.delete()
            } else {
                false
            }
        }
    }
}
