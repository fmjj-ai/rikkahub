package me.rerere.rikkahub.data.datastore.migration

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.ProviderProtocol
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.DEFAULT_PROVIDERS
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.datastore.putSettings
import me.rerere.rikkahub.data.datastore.toSettings
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class PreferenceStoreV5MigrationTest {
    @Test
    fun `existing openai multi-protocol and model overwrite configs are upgraded to response api`() {
        val input = """
            [
              {
                "type": "openai",
                "id": "11111111-1111-1111-1111-111111111111",
                "name": "Legacy OpenAI",
                "useResponseApi": false,
                "unknownField": "keep",
                "models": [
                  {
                    "id": "22222222-2222-2222-2222-222222222222",
                    "modelId": "gpt-5",
                    "providerOverwrite": {
                      "type": "openai",
                      "id": "33333333-3333-3333-3333-333333333333",
                      "name": "Override OpenAI",
                      "useResponseApi": false
                    }
                  }
                ]
              },
              {
                "type": "multi",
                "id": "44444444-4444-4444-4444-444444444444",
                "name": "Custom Relay",
                "baseUrl": "https://relay.example.com/v1",
                "openai": {
                  "id": "44444444-4444-4444-4444-444444444444",
                  "name": "Custom Relay",
                  "apiKey": "sk-relay",
                  "baseUrl": "https://relay.example.com/v1",
                  "useResponseApi": false
                }
              },
              {
                "type": "multi",
                "id": "55555555-5555-5555-5555-555555555555",
                "name": "Claude Only Relay",
                "baseUrl": "https://claude.example.com/v1",
                "antigravity": {
                  "id": "55555555-5555-5555-5555-555555555555",
                  "name": "Claude Only Relay",
                  "apiKey": "sk-claude",
                  "baseUrl": "https://claude.example.com/v1"
                }
              }
            ]
        """.trimIndent()

        val migrated = migrateProvidersResponseApiDefault(input)
        val providers = JsonInstant.parseToJsonElement(migrated).jsonArray

        val singleOpenAi = providers[0].jsonObject
        assertTrue(singleOpenAi["useResponseApi"]!!.jsonPrimitive.boolean)
        assertEquals("keep", singleOpenAi["unknownField"]!!.jsonPrimitive.content)
        val overwrite = singleOpenAi["models"]!!.jsonArray[0].jsonObject["providerOverwrite"]!!.jsonObject
        assertTrue(overwrite["useResponseApi"]!!.jsonPrimitive.boolean)

        val multiWithOpenAi = providers[1].jsonObject
        assertTrue(multiWithOpenAi["openai"]!!.jsonObject["useResponseApi"]!!.jsonPrimitive.boolean)

        val claudeOnlyMulti = providers[2].jsonObject
        assertNull(claudeOnlyMulti["openai"])

        // 幂等性验证
        assertEquals(migrated, migrateProvidersResponseApiDefault(migrated))
    }

    @Test
    fun `migration overrides once on upgrade and preserves subsequent manual disable`() = runBlocking {
        val migration = PreferenceStoreV5Migration()
        val builtInOpenAiId = DEFAULT_PROVIDERS.filterIsInstance<ProviderSetting.OpenAI>().first().id
        val customMultiId = Uuid.random()

        val preUpgradeProviders = listOf(
            ProviderSetting.OpenAI(
                id = builtInOpenAiId,
                name = "RikkaHub",
                baseUrl = "https://api.rikka-ai.com/v1",
                useResponseApi = false,
            ),
            ProviderSetting.MultiProtocol(
                id = customMultiId,
                name = "My Relay",
                baseUrl = "https://relay.example.com/v1",
                defaultProtocol = ProviderProtocol.OPENAI,
                openai = ProviderSetting.OpenAI(
                    id = customMultiId,
                    name = "My Relay",
                    apiKey = "sk-test",
                    baseUrl = "https://relay.example.com/v1",
                    useResponseApi = false,
                ),
            ),
        )

        val v4Prefs = mutablePreferencesOf(
            SettingsStore.VERSION to 4,
            SettingsStore.PROVIDERS to JsonInstant.encodeToString(preUpgradeProviders),
        )

        assertTrue(migration.shouldMigrate(v4Prefs))
        val upgradedPrefs = migration.migrate(v4Prefs).toMutablePreferences()
        assertEquals(CURRENT_SETTINGS_DATA_VERSION, upgradedPrefs[SettingsStore.VERSION])
        assertFalse(migration.shouldMigrate(upgradedPrefs))

        val upgradedSettings = upgradedPrefs.toSettings().normalized()
        val upgradedBuiltIn = upgradedSettings.providers.single { it.id == builtInOpenAiId } as ProviderSetting.OpenAI
        val upgradedMulti = upgradedSettings.providers.single { it.id == customMultiId } as ProviderSetting.MultiProtocol
        assertTrue(upgradedBuiltIn.useResponseApi)
        assertTrue(upgradedMulti.openai!!.useResponseApi)

        // 升级后用户手动关闭 Response API，再次启动不应被重新覆盖
        val manuallyDisabledSettings = upgradedSettings.copy(
            providers = upgradedSettings.providers.map { provider ->
                when (provider.id) {
                    builtInOpenAiId -> (provider as ProviderSetting.OpenAI).copy(useResponseApi = false)
                    customMultiId -> (provider as ProviderSetting.MultiProtocol).copy(
                        openai = provider.openai?.copy(useResponseApi = false)
                    )
                    else -> provider
                }
            }
        )
        upgradedPrefs.putSettings(manuallyDisabledSettings, upgradedSettings)

        assertFalse(migration.shouldMigrate(upgradedPrefs))
        val reloadedSettings = upgradedPrefs.toSettings().normalized()
        val reloadedBuiltIn = reloadedSettings.providers.single { it.id == builtInOpenAiId } as ProviderSetting.OpenAI
        val reloadedMulti = reloadedSettings.providers.single { it.id == customMultiId } as ProviderSetting.MultiProtocol
        assertFalse(reloadedBuiltIn.useResponseApi)
        assertFalse(reloadedMulti.openai!!.useResponseApi)
    }

    @Test
    fun `backup json migrator upgrades legacy backups once and keeps v5 manual disables`() {
        val legacySettingsJson = """
            {
              "providers": [
                {
                  "type": "openai",
                  "id": "11111111-1111-1111-1111-111111111111",
                  "name": "Legacy Backup OpenAI",
                  "useResponseApi": false
                }
              ]
            }
        """.trimIndent()

        val migratedLegacy = SettingsJsonMigrator.migrate(legacySettingsJson)
        val migratedLegacyRoot = JsonInstant.parseToJsonElement(migratedLegacy).jsonObject
        assertEquals(CURRENT_SETTINGS_DATA_VERSION, migratedLegacyRoot["dataVersion"]!!.jsonPrimitive.int)
        val decodedLegacy = JsonInstant.decodeFromString<Settings>(migratedLegacy)
        assertTrue((decodedLegacy.providers.single() as ProviderSetting.OpenAI).useResponseApi)

        val v5ManualDisableJson = """
            {
              "dataVersion": 5,
              "providers": [
                {
                  "type": "openai",
                  "id": "11111111-1111-1111-1111-111111111111",
                  "name": "V5 Manual Disable",
                  "useResponseApi": false
                }
              ]
            }
        """.trimIndent()

        val migratedV5 = SettingsJsonMigrator.migrate(v5ManualDisableJson)
        val decodedV5 = JsonInstant.decodeFromString<Settings>(migratedV5)
        assertFalse((decodedV5.providers.single() as ProviderSetting.OpenAI).useResponseApi)
    }
}
