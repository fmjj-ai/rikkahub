package me.rerere.rikkahub.data.sync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.migration.CURRENT_SETTINGS_DATA_VERSION
import me.rerere.rikkahub.data.datastore.migration.SettingsJsonMigrator
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.SkillPaths
import me.rerere.rikkahub.utils.fileSizeToString
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val TAG = "BackupArchiveManager"
private val BACKUP_TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

internal class BackupArchiveManager(
    private val settingsStore: SettingsStore,
    private val json: Json,
    private val context: Context,
) {
    suspend fun prepareBackupFile(
        includeDatabase: Boolean,
        includeFiles: Boolean,
    ): File = withContext(Dispatchers.IO) {
        val timestamp = LocalDateTime.now().format(BACKUP_TIMESTAMP_FORMAT)
        val backupFile = File(context.cacheDir, "backup_$timestamp.zip")
        if (backupFile.exists()) {
            backupFile.delete()
        }

        try {
            ZipOutputStream(FileOutputStream(backupFile)).use { zipOut ->
                val settingsObj = json.encodeToJsonElement(
                    Settings.serializer(),
                    settingsStore.settingsFlow.value
                ).jsonObject
                val versionedSettings = JsonObject(
                    settingsObj + ("dataVersion" to JsonPrimitive(CURRENT_SETTINGS_DATA_VERSION))
                )
                addVirtualFileToZip(
                    zipOut = zipOut,
                    name = "settings.json",
                    content = json.encodeToString(JsonObject.serializer(), versionedSettings),
                )

                if (includeDatabase) {
                    val dbFile = context.getDatabasePath("rikka_hub")
                    if (dbFile.exists()) {
                        addFileToZip(zipOut, dbFile, "rikka_hub.db")
                    }
                    val walFile = File(dbFile.parentFile, "rikka_hub-wal")
                    if (walFile.exists()) {
                        addFileToZip(zipOut, walFile, "rikka_hub-wal")
                    }
                    val shmFile = File(dbFile.parentFile, "rikka_hub-shm")
                    if (shmFile.exists()) {
                        addFileToZip(zipOut, shmFile, "rikka_hub-shm")
                    }
                }

                if (includeFiles) {
                    val uploadFolder = File(context.filesDir, FileFolders.UPLOAD)
                    if (uploadFolder.isDirectory) {
                        uploadFolder.listFiles()?.forEach { file ->
                            if (file.isFile) {
                                addFileToZip(zipOut, file, "${FileFolders.UPLOAD}/${file.name}")
                            }
                        }
                    }

                    val skillsFolder = File(context.filesDir, FileFolders.SKILLS)
                    if (skillsFolder.isDirectory) {
                        addDirectoryToZip(
                            zipOut = zipOut,
                            rootDir = skillsFolder,
                            currentDir = skillsFolder,
                            entryPrefix = "${FileFolders.SKILLS}/",
                        )
                    }

                    val fontsFolder = File(context.filesDir, FileFolders.FONTS)
                    if (fontsFolder.isDirectory) {
                        fontsFolder.listFiles()?.forEach { file ->
                            if (file.isFile) {
                                addFileToZip(zipOut, file, "${FileFolders.FONTS}/${file.name}")
                            }
                        }
                    }
                }
            }
            Log.i(TAG, "Created backup file ${backupFile.name} (${backupFile.length().fileSizeToString()})")
            backupFile
        } catch (t: Throwable) {
            backupFile.delete()
            throw t
        }
    }

    suspend fun restoreFromBackupFile(
        backupFile: File,
        includeDatabase: Boolean,
        includeFiles: Boolean,
    ) = withContext(Dispatchers.IO) {
        Log.i(TAG, "Starting restore from ${backupFile.absolutePath}")

        ZipInputStream(FileInputStream(backupFile)).use { zipIn ->
            var entry: ZipEntry?
            while (zipIn.nextEntry.also { entry = it } != null) {
                currentCoroutineContext().ensureActive()
                val zipEntry = entry ?: continue
                when (zipEntry.name) {
                    "settings.json" -> {
                        val settingsJson = zipIn.readBytes().toString(Charsets.UTF_8)
                        try {
                            val migratedJson = SettingsJsonMigrator.migrate(settingsJson)
                            val settings = json.decodeFromString<Settings>(migratedJson)
                            settingsStore.replace(settings)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to restore settings", e)
                            throw IOException("Failed to restore settings: ${e.message}", e)
                        }
                    }

                    "rikka_hub.db", "rikka_hub-wal", "rikka_hub-shm" -> {
                        if (includeDatabase) {
                            val baseDbFile = context.getDatabasePath("rikka_hub")
                            val targetFile = when (zipEntry.name) {
                                "rikka_hub.db" -> baseDbFile
                                "rikka_hub-wal" -> File(baseDbFile.parentFile, "rikka_hub-wal")
                                "rikka_hub-shm" -> File(baseDbFile.parentFile, "rikka_hub-shm")
                                else -> null
                            }
                            targetFile?.let { file ->
                                file.parentFile?.mkdirs()
                                FileOutputStream(file).use { zipIn.copyTo(it) }
                            }
                        }
                    }

                    else -> {
                        if (includeFiles && zipEntry.name.startsWith("${FileFolders.UPLOAD}/")) {
                            val relativeName = zipEntry.name.substringAfter("${FileFolders.UPLOAD}/")
                            if (relativeName.isNotEmpty() && !zipEntry.isDirectory) {
                                val uploadFolder = File(context.filesDir, FileFolders.UPLOAD).apply { mkdirs() }
                                val targetFile = resolveSafeChildFile(uploadFolder, relativeName, zipEntry.name)
                                targetFile.parentFile?.mkdirs()
                                try {
                                    FileOutputStream(targetFile).use { zipIn.copyTo(it) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed to restore file ${zipEntry.name}", e)
                                    throw IOException("Failed to restore file ${zipEntry.name}: ${e.message}", e)
                                }
                            }
                        } else if (includeFiles && zipEntry.name.startsWith("${FileFolders.SKILLS}/")) {
                            restoreSkillEntry(zipIn, zipEntry.name)
                        } else if (includeFiles && zipEntry.name.startsWith("${FileFolders.FONTS}/")) {
                            val fileName = zipEntry.name.substringAfter("${FileFolders.FONTS}/")
                            if (fileName.isNotEmpty() && !fileName.contains('/') && !zipEntry.isDirectory) {
                                val fontsFolder = File(context.filesDir, FileFolders.FONTS).apply { mkdirs() }
                                val targetFile = resolveSafeChildFile(fontsFolder, fileName, zipEntry.name)
                                FileOutputStream(targetFile).use { zipIn.copyTo(it) }
                            }
                        }
                    }
                }
                zipIn.closeEntry()
            }
        }
        Log.i(TAG, "Restore completed successfully")
    }

    private fun resolveSafeChildFile(rootDir: File, relativePath: String, entryName: String): File {
        val canonicalRoot = rootDir.canonicalFile
        val canonicalTarget = File(canonicalRoot, relativePath).canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
        if (!canonicalTarget.path.startsWith(rootPrefix)) {
            throw IOException("Invalid zip entry path outside target directory: $entryName")
        }
        return canonicalTarget
    }

    private fun addFileToZip(zipOut: ZipOutputStream, file: File, entryName: String) {
        FileInputStream(file).use { fis ->
            zipOut.putNextEntry(ZipEntry(entryName))
            fis.copyTo(zipOut)
            zipOut.closeEntry()
        }
    }

    private fun addDirectoryToZip(
        zipOut: ZipOutputStream,
        rootDir: File,
        currentDir: File,
        entryPrefix: String,
    ) {
        currentDir.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                addDirectoryToZip(
                    zipOut = zipOut,
                    rootDir = rootDir,
                    currentDir = file,
                    entryPrefix = entryPrefix,
                )
            } else if (file.isFile) {
                val relativePath = file.relativeTo(rootDir).invariantSeparatorsPath
                addFileToZip(zipOut, file, "$entryPrefix$relativePath")
            }
        }
    }

    private fun restoreSkillEntry(zipIn: ZipInputStream, entryName: String) {
        val relativePath = entryName.substringAfter("${FileFolders.SKILLS}/")
        val skillName = relativePath.substringBefore('/', missingDelimiterValue = "")
        val skillRelativePath = relativePath.substringAfter('/', missingDelimiterValue = "")
        if (skillName.isBlank() || skillRelativePath.isBlank()) {
            Log.w(TAG, "Skipping directory or invalid skill entry $entryName")
            return
        }

        val skillsRoot = File(context.filesDir, FileFolders.SKILLS).apply { mkdirs() }
        val skillDir = SkillPaths.resolveSkillDir(skillsRoot, skillName)
            ?: throw IOException("Invalid skill directory: $entryName")
        val targetFile = SkillPaths.resolveSkillFile(skillDir, skillRelativePath)
            ?: throw IOException("Invalid skill file path: $entryName")

        skillDir.mkdirs()
        targetFile.parentFile?.mkdirs()

        try {
            FileOutputStream(targetFile).use { zipIn.copyTo(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore skill file $entryName", e)
            throw IOException("Failed to restore skill file $entryName: ${e.message}", e)
        }
    }

    private fun addVirtualFileToZip(zipOut: ZipOutputStream, name: String, content: String) {
        zipOut.putNextEntry(ZipEntry(name))
        zipOut.write(content.toByteArray())
        zipOut.closeEntry()
    }
}
