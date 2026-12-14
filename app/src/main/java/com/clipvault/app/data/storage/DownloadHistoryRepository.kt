package com.clipvault.app.data.storage

import android.content.Context
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.DownloadRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File

class DownloadHistoryRepository(context: Context) {

    private val storageFile = File(context.filesDir, "download_history.json")
    private val json = HttpClientProvider.json
    private val mutex = Mutex()

    private val _records = MutableStateFlow(loadInitial())
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

    private fun loadInitial(): List<DownloadRecord> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            val content = storageFile.readText()
            if (content.isBlank()) emptyList()
            else json.decodeFromString<List<DownloadRecord>>(content)
        }.getOrDefault(emptyList())
    }

    suspend fun addRecord(record: DownloadRecord) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = listOf(record) + _records.value.filterNot { it.id == record.id }
            persist(updated)
            _records.value = updated
        }
    }

    suspend fun removeRecord(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _records.value.filterNot { it.id == id }
            persist(updated)
            _records.value = updated
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            persist(emptyList())
            _records.value = emptyList()
        }
    }

    private fun persist(list: List<DownloadRecord>) {
        val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmpFile.writeText(json.encodeToString(list))
        if (!tmpFile.renameTo(storageFile)) {
            storageFile.writeText(tmpFile.readText())
            tmpFile.delete()
        }
    }
}
