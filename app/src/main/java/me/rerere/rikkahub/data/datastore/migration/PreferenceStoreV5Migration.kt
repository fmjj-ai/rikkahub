package me.rerere.rikkahub.data.datastore.migration

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.utils.JsonInstant

internal const val CURRENT_SETTINGS_DATA_VERSION = 5

/**
 * 将既有 OpenAI 协议配置（含单协议、多协议下的 openai 端点及模型级 providerOverwrite）
 * 一次性升级开启 Response API；升级完成后用户仍可手动关闭并持久保存。
 */
class PreferenceStoreV5Migration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean {
        val version = currentData[SettingsStore.VERSION]
        return version == null || version < CURRENT_SETTINGS_DATA_VERSION
    }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val prefs = currentData.toMutablePreferences()
        prefs[SettingsStore.PROVIDERS]?.let { rawProviders ->
            prefs[SettingsStore.PROVIDERS] = migrateProvidersResponseApiDefault(rawProviders)
        }
        prefs[SettingsStore.VERSION] = CURRENT_SETTINGS_DATA_VERSION
        return prefs.toPreferences()
    }

    override suspend fun cleanUp() {}
}

internal fun migrateProvidersResponseApiDefault(providersJson: String): String {
    return runCatching {
        val parsed = JsonInstant.parseToJsonElement(providersJson)
        val migrated = migrateProvidersElementResponseApiDefault(parsed)
        if (migrated === parsed) providersJson else JsonInstant.encodeToString(migrated)
    }.getOrElse { providersJson }
}

internal fun migrateProvidersElementResponseApiDefault(element: JsonElement): JsonElement {
    val root = element as? JsonArray ?: return element
    var changed = false
    val migratedItems = root.map { item ->
        val obj = item as? JsonObject ?: return@map item
        val next = migrateProviderObjectResponseApiDefault(obj)
        if (next !== obj) changed = true
        next
    }
    return if (changed) JsonArray(migratedItems) else element
}

private fun migrateProviderObjectResponseApiDefault(providerObj: JsonObject): JsonObject {
    var changed = false
    val updated = providerObj.toMutableMap()

    when (providerObj["type"]?.jsonPrimitive?.contentOrNull) {
        "openai" -> {
            if (providerObj["useResponseApi"]?.jsonPrimitive?.booleanOrNull != true) {
                updated["useResponseApi"] = JsonPrimitive(true)
                changed = true
            }
        }

        "multi" -> {
            val openaiObj = providerObj["openai"] as? JsonObject
            if (openaiObj != null && openaiObj["useResponseApi"]?.jsonPrimitive?.booleanOrNull != true) {
                updated["openai"] = JsonObject(
                    openaiObj.toMutableMap().apply {
                        put("useResponseApi", JsonPrimitive(true))
                    }
                )
                changed = true
            }
        }
    }

    val models = providerObj["models"] as? JsonArray
    if (models != null) {
        var modelsChanged = false
        val migratedModels = models.map { modelElement ->
            val modelObj = modelElement as? JsonObject ?: return@map modelElement
            val overwriteObj = modelObj["providerOverwrite"] as? JsonObject ?: return@map modelElement
            val migratedOverwrite = migrateProviderObjectResponseApiDefault(overwriteObj)
            if (migratedOverwrite !== overwriteObj) {
                modelsChanged = true
                JsonObject(
                    modelObj.toMutableMap().apply {
                        put("providerOverwrite", migratedOverwrite)
                    }
                )
            } else {
                modelElement
            }
        }
        if (modelsChanged) {
            updated["models"] = JsonArray(migratedModels)
            changed = true
        }
    }

    return if (changed) JsonObject(updated) else providerObj
}
