package com.clipvault.app.data.storage

import android.content.Context
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File

class SettingsRepository(context: Context) {

    private val storageFile = File(context.filesDir, "app_settings.json")
    private val json = HttpClientProvider.json
    private val mutex = Mutex()

    private val _settings = MutableStateFlow(loadInitial())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun loadInitial(): AppSettings {
        if (!storageFile.exists()) return AppSettings()
        return runCatching {
            val content = storageFile.readText()
            if (content.isBlank()) AppSettings()
            else json.decodeFromString<AppSettings>(content)
        }.getOrDefault(AppSettings())
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = transform(_settings.value)
            persist(updated)
            _settings.value = updated
        }
    }

    private fun persist(value: AppSettings) {
        val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmpFile.writeText(json.encodeToString(value))
        if (!tmpFile.renameTo(storageFile)) {
            storageFile.writeText(tmpFile.readText())
            tmpFile.delete()
        }
    }
}
