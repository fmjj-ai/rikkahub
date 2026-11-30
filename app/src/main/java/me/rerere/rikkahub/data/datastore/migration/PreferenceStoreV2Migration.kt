package me.rerere.rikkahub.data.datastore.migration

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.migrations.migrateMessagesElement
import me.rerere.rikkahub.utils.JsonInstant

class PreferenceStoreV2Migration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean {
        val version = currentData[SettingsStore.VERSION]
        return version == null || version < 2
    }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val prefs = currentData.toMutablePreferences()

        prefs[SettingsStore.ASSISTANTS] = prefs[SettingsStore.ASSISTANTS]?.let { json ->
            migrateAssistantsJson(json)
        } ?: "[]"

        prefs[SettingsStore.VERSION] = 2
        return prefs.toPreferences()
    }

    override suspend fun cleanUp() {}
}

internal fun migrateAssistantsJson(assistantsJson: String): String {
    return runCatching {
        val element = JsonInstant.parseToJsonElement(assistantsJson)
        val root = element as? JsonArray ?: return@runCatching assistantsJson
        val migrated = JsonArray(
            root.map { assistant ->
                val assistantObj = assistant as? JsonObject ?: return@map assistant
                val presetMessages = assistantObj["presetMessages"] as? JsonArray ?: return@map assistant
                val migratedPresetMessages = migrateMessagesElement(presetMessages)
                if (migratedPresetMessages == presetMessages) {
                    assistant
                } else {
                    JsonObject(assistantObj.toMutableMap().apply {
                        put("presetMessages", migratedPresetMessages)
                    })
                }
            }
        )
        if (migrated == root) assistantsJson else JsonInstant.encodeToString(migrated)
    }.getOrElse { assistantsJson }
}
