package me.rerere.rikkahub.ui.pages.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.sync.S3BackupItem
import me.rerere.rikkahub.data.sync.S3Sync
import me.rerere.rikkahub.data.sync.importer.ChatboxImporter
import me.rerere.rikkahub.data.sync.importer.CherryStudioProviderImporter
import me.rerere.rikkahub.data.sync.webdav.WebDavBackupItem
import me.rerere.rikkahub.data.sync.webdav.WebDavSync
import me.rerere.rikkahub.utils.UiState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

private const val TAG = "BackupVM"

enum class LocalImportType {
    LOCAL,
    CHATBOX,
    CHERRY,
}

class BackupVM(
    private val settingsStore: SettingsStore,
    private val webDavSync: WebDavSync,
    private val s3Sync: S3Sync,
    private val conversationRepository: ConversationRepository,
) : ViewModel() {
    val settings: StateFlow<Settings> = settingsStore.settingsFlow

    val webDavBackupItems = MutableStateFlow<UiState<List<WebDavBackupItem>>>(UiState.Idle)
    val s3BackupItems = MutableStateFlow<UiState<List<S3BackupItem>>>(UiState.Idle)

    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val _restoringImportType = MutableStateFlow<LocalImportType?>(null)
    val restoringImportType: StateFlow<LocalImportType?> = _restoringImportType.asStateFlow()

    private val _isWebDavBackingUp = MutableStateFlow(false)
    val isWebDavBackingUp: StateFlow<Boolean> = _isWebDavBackingUp.asStateFlow()

    private val _webDavRestoringItemId = MutableStateFlow<String?>(null)
    val webDavRestoringItemId: StateFlow<String?> = _webDavRestoringItemId.asStateFlow()

    private val _isS3BackingUp = MutableStateFlow(false)
    val isS3BackingUp: StateFlow<Boolean> = _isS3BackingUp.asStateFlow()

    private val _s3RestoringItemId = MutableStateFlow<String?>(null)
    val s3RestoringItemId: StateFlow<String?> = _s3RestoringItemId.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = settingsStore.awaitLoaded()
            if (loaded.webDavConfig.url.isNotBlank()) {
                loadBackupFileItems()
            }
            if (loaded.s3Config.endpoint.isNotBlank()) {
                loadS3BackupFileItems()
            }
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        viewModelScope.launch { settingsStore.update(transform) }
    }

    fun loadBackupFileItems() {
        viewModelScope.launch {
            webDavBackupItems.value = UiState.Loading
            runCatching {
                val currentSettings = settingsStore.awaitLoaded()
                webDavSync.listBackupFiles(
                    config = currentSettings.webDavConfig
                ).sortedByDescending { it.lastModified }
            }.onSuccess { items ->
                webDavBackupItems.value = UiState.Success(items)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                webDavBackupItems.value = UiState.Error(error)
            }
        }
    }

    suspend fun testWebDav() {
        val currentSettings = settingsStore.awaitLoaded()
        webDavSync.testConnection(currentSettings.webDavConfig)
    }

    fun testWebDavConnection(onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            try {
                testWebDav()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "testWebDavConnection failed", e)
                onResult(Result.failure(e))
            }
        }
    }

    suspend fun backup() {
        val currentSettings = settingsStore.awaitLoaded()
        webDavSync.backup(currentSettings.webDavConfig)
        recordBackupTime()
    }

    fun performWebDavBackup(onResult: (Result<Unit>) -> Unit) {
        if (_isWebDavBackingUp.value) return
        _isWebDavBackingUp.value = true
        viewModelScope.launch {
            try {
                backup()
                loadBackupFileItems()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performWebDavBackup failed", e)
                onResult(Result.failure(e))
            } finally {
                _isWebDavBackingUp.value = false
            }
        }
    }

    suspend fun restore(item: WebDavBackupItem) {
        val currentSettings = settingsStore.awaitLoaded()
        webDavSync.restore(config = currentSettings.webDavConfig, item = item)
    }

    fun performWebDavRestore(item: WebDavBackupItem, onResult: (Result<Unit>) -> Unit) {
        if (_webDavRestoringItemId.value != null) return
        _webDavRestoringItemId.value = item.href
        viewModelScope.launch {
            try {
                restore(item)
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performWebDavRestore failed", e)
                onResult(Result.failure(e))
            } finally {
                _webDavRestoringItemId.value = null
            }
        }
    }

    suspend fun deleteWebDavBackupFile(item: WebDavBackupItem) {
        val currentSettings = settingsStore.awaitLoaded()
        webDavSync.deleteBackupFile(currentSettings.webDavConfig, item)
    }

    fun performWebDavDelete(item: WebDavBackupItem, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            try {
                deleteWebDavBackupFile(item)
                loadBackupFileItems()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performWebDavDelete failed", e)
                onResult(Result.failure(e))
            }
        }
    }

    suspend fun exportToFile(): File {
        val currentSettings = settingsStore.awaitLoaded()
        val file = webDavSync.prepareBackupFile(
            currentSettings.webDavConfig.copy(items = WebDavConfig.BackupItem.entries)
        )
        recordBackupTime()
        return file
    }

    fun exportToUri(context: Context, targetUri: Uri, onResult: (Result<Unit>) -> Unit) {
        if (_isExporting.value) return
        _isExporting.value = true
        val appContext = context.applicationContext
        viewModelScope.launch {
            var exportFile: File? = null
            try {
                withContext(Dispatchers.IO) {
                    val file = exportToFile()
                    exportFile = file
                    val outputStream = appContext.contentResolver.openOutputStream(targetUri)
                        ?: throw IOException("Unable to open output stream")
                    outputStream.use { out ->
                        FileInputStream(file).use { input ->
                            input.copyTo(out)
                        }
                    }
                }
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "exportToUri failed", e)
                onResult(Result.failure(e))
            } finally {
                exportFile?.delete()
                _isExporting.value = false
            }
        }
    }

    suspend fun restoreFromLocalFile(file: File) {
        val currentSettings = settingsStore.awaitLoaded()
        webDavSync.restoreFromLocalFile(
            file,
            currentSettings.webDavConfig.copy(items = WebDavConfig.BackupItem.entries),
        )
    }

    suspend fun restoreFromChatBox(file: File): ChatboxRestoreResult {
        val importSettings = settingsStore.awaitLoaded()
        val targetAssistantId = importSettings.assistantId
        var importedConversations = 0
        var skippedExistingConversations = 0
        val result = ChatboxImporter.importStreaming(
            file = file,
            assistantId = targetAssistantId,
            providers = importSettings.providers,
            onConversation = { conversation ->
                if (conversationRepository.existsConversationById(conversation.id)) {
                    skippedExistingConversations++
                } else {
                    conversationRepository.insertConversation(conversation)
                    importedConversations++
                }
            }
        )

        settingsStore.update { latest ->
            latest.copy(
                providers = result.providers + latest.providers,
                assistants = latest.assistants.map { assistant ->
                    if (result.hasConversationSystemPrompt && assistant.id == targetAssistantId) {
                        assistant.copy(allowConversationSystemPrompt = true)
                    } else assistant
                },
            )
        }

        Log.i(
            TAG,
            "restoreFromChatBox: import ${result.providers.size} providers, " +
                "$importedConversations conversations, skip $skippedExistingConversations existing, " +
                "drop ${result.skippedImageParts} images"
        )
        return ChatboxRestoreResult(
            importedProviders = result.providers.size,
            importedConversations = importedConversations,
            skippedExistingConversations = skippedExistingConversations,
            skippedImageParts = result.skippedImageParts,
            skippedEmptyMessages = result.skippedEmptyMessages,
        )
    }

    fun restoreFromCherryStudio(file: File) {
        val importProviders = parseCherryStudioProviders(file)
        updateSettings { latest -> latest.copy(providers = importProviders + latest.providers) }
    }

    private suspend fun restoreFromCherryStudioSuspend(file: File) {
        val importProviders = parseCherryStudioProviders(file)
        settingsStore.update { latest -> latest.copy(providers = importProviders + latest.providers) }
    }

    private fun parseCherryStudioProviders(file: File) =
        CherryStudioProviderImporter.importProviders(file).also { importProviders ->
            if (importProviders.isEmpty()) {
                throw IllegalArgumentException("No importable providers found in Cherry Studio backup")
            }
            Log.i(TAG, "restoreFromCherryStudio: import ${importProviders.size} providers: $importProviders")
        }

    fun importFromUri(
        context: Context,
        sourceUri: Uri,
        type: LocalImportType,
        onResult: (Result<Unit>) -> Unit,
    ) {
        if (_restoringImportType.value != null) return
        _restoringImportType.value = type
        val appContext = context.applicationContext
        viewModelScope.launch {
            var tempFile: File? = null
            try {
                withContext(Dispatchers.IO) {
                    val (prefix, ext) = when (type) {
                        LocalImportType.LOCAL -> "temp_restore_" to ".zip"
                        LocalImportType.CHATBOX -> "temp_chatbox_" to ".json"
                        LocalImportType.CHERRY -> "temp_cherry_" to ".zip"
                    }
                    val file = File(appContext.cacheDir, "$prefix${System.currentTimeMillis()}$ext")
                    tempFile = file
                    val inputStream = appContext.contentResolver.openInputStream(sourceUri)
                        ?: throw IOException("Unable to open input stream")
                    inputStream.use { input ->
                        FileOutputStream(file).use { output ->
                            input.copyTo(output)
                        }
                    }
                    when (type) {
                        LocalImportType.LOCAL -> restoreFromLocalFile(file)
                        LocalImportType.CHATBOX -> restoreFromChatBox(file)
                        LocalImportType.CHERRY -> restoreFromCherryStudioSuspend(file)
                    }
                }
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "importFromUri($type) failed", e)
                onResult(Result.failure(e))
            } finally {
                tempFile?.delete()
                _restoringImportType.value = null
            }
        }
    }

    // S3 Backup methods
    fun loadS3BackupFileItems() {
        viewModelScope.launch {
            s3BackupItems.value = UiState.Loading
            runCatching {
                val currentSettings = settingsStore.awaitLoaded()
                s3Sync.listBackupFiles(
                    config = currentSettings.s3Config
                )
            }.onSuccess { items ->
                s3BackupItems.value = UiState.Success(items)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                s3BackupItems.value = UiState.Error(error)
            }
        }
    }

    suspend fun testS3() {
        val currentSettings = settingsStore.awaitLoaded()
        s3Sync.testS3(currentSettings.s3Config)
    }

    fun testS3Connection(onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            try {
                testS3()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "testS3Connection failed", e)
                onResult(Result.failure(e))
            }
        }
    }

    suspend fun backupToS3() {
        val currentSettings = settingsStore.awaitLoaded()
        s3Sync.backupToS3(currentSettings.s3Config)
        recordBackupTime()
    }

    fun performS3Backup(onResult: (Result<Unit>) -> Unit) {
        if (_isS3BackingUp.value) return
        _isS3BackingUp.value = true
        viewModelScope.launch {
            try {
                backupToS3()
                loadS3BackupFileItems()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performS3Backup failed", e)
                onResult(Result.failure(e))
            } finally {
                _isS3BackingUp.value = false
            }
        }
    }

    suspend fun restoreFromS3(item: S3BackupItem) {
        val currentSettings = settingsStore.awaitLoaded()
        s3Sync.restoreFromS3(config = currentSettings.s3Config, item = item)
    }

    fun performS3Restore(item: S3BackupItem, onResult: (Result<Unit>) -> Unit) {
        if (_s3RestoringItemId.value != null) return
        _s3RestoringItemId.value = item.key
        viewModelScope.launch {
            try {
                restoreFromS3(item)
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performS3Restore failed", e)
                onResult(Result.failure(e))
            } finally {
                _s3RestoringItemId.value = null
            }
        }
    }

    suspend fun deleteS3BackupFile(item: S3BackupItem) {
        val currentSettings = settingsStore.awaitLoaded()
        s3Sync.deleteS3BackupFile(currentSettings.s3Config, item)
    }

    fun performS3Delete(item: S3BackupItem, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            try {
                deleteS3BackupFile(item)
                loadS3BackupFileItems()
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "performS3Delete failed", e)
                onResult(Result.failure(e))
            }
        }
    }

    private suspend fun recordBackupTime() {
        settingsStore.update { settings ->
            settings.copy(
                backupReminderConfig = settings.backupReminderConfig.copy(
                    lastBackupTime = System.currentTimeMillis()
                )
            )
        }
    }
}

data class ChatboxRestoreResult(
    val importedProviders: Int,
    val importedConversations: Int,
    val skippedExistingConversations: Int,
    val skippedImageParts: Int,
    val skippedEmptyMessages: Int,
)
