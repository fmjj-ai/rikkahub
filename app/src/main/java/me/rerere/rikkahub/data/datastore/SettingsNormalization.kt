package me.rerere.rikkahub.data.datastore

import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.utils.mapPreservingIdentity

private inline fun <T, K> List<T>.distinctByPreservingIdentity(keySelector: (T) -> K): List<T> {
    if (size <= 1) return this
    val seen = HashSet<K>(size)
    for (item in this) {
        if (!seen.add(keySelector(item))) {
            return distinctBy(keySelector)
        }
    }
    return this
}

private fun <T> Set<T>.retainValidPreservingIdentity(validIds: Set<T>): Set<T> {
    if (isEmpty() || all { it in validIds }) return this
    return filterTo(LinkedHashSet()) { it in validIds }
}

internal fun Settings.normalized(): Settings = this
    .let {
        var providers = if (it.providers.isEmpty()) DEFAULT_PROVIDERS else it.providers
        val missingProviders = DEFAULT_PROVIDERS.filter { def -> providers.none { p -> p.id == def.id } }
        if (missingProviders.isNotEmpty()) {
            providers = providers + missingProviders.map { def -> def.copyProvider() }
        }
        providers = providers.mapPreservingIdentity { provider ->
            val defaultProvider = DEFAULT_PROVIDERS.find { def -> def.id == provider.id }
            if (defaultProvider != null && (
                    provider.builtIn != defaultProvider.builtIn ||
                        provider.description !== defaultProvider.description ||
                        provider.shortDescription !== defaultProvider.shortDescription
                    )
            ) {
                provider.copyProvider(
                    builtIn = defaultProvider.builtIn,
                    description = defaultProvider.description,
                    shortDescription = defaultProvider.shortDescription,
                )
            } else {
                provider
            }
        }

        var assistants = if (it.assistants.isEmpty()) DEFAULT_ASSISTANTS else it.assistants
        val missingAssistants = DEFAULT_ASSISTANTS.filter { def -> assistants.none { a -> a.id == def.id } }
        if (missingAssistants.isNotEmpty()) {
            assistants = assistants + missingAssistants.map { def -> def.copy() }
        }
        assistants = assistants.mapPreservingIdentity { assistant -> assistant.withOfficialDefaultPrompt() }

        var ttsProviders = if (it.ttsProviders.isEmpty()) DEFAULT_TTS_PROVIDERS else it.ttsProviders
        val missingTts = DEFAULT_TTS_PROVIDERS.filter { def -> ttsProviders.none { p -> p.id == def.id } }
        if (missingTts.isNotEmpty()) {
            ttsProviders = ttsProviders + missingTts.map { def -> def.copyProvider() }
        }

        val migratedCompressPrompt = officialDefaultCompressPrompt(it.compressPrompt)
        if (providers === it.providers &&
            assistants === it.assistants &&
            ttsProviders === it.ttsProviders &&
            migratedCompressPrompt == it.compressPrompt
        ) {
            it
        } else {
            it.copy(
                providers = providers,
                assistants = assistants,
                compressPrompt = migratedCompressPrompt,
                ttsProviders = ttsProviders,
            )
        }
    }
    .let { settings ->
        // 去重并清理无效引用（无变更时完整保留原列表与元素引用身份）
        val validMcpServerIds = settings.mcpServers.mapTo(HashSet()) { it.id }
        val validModeInjectionIds = settings.modeInjections.mapTo(HashSet()) { it.id }
        val validLorebookIds = settings.lorebooks.mapTo(HashSet()) { it.id }
        val validQuickMessageIds = settings.quickMessages.mapTo(HashSet()) { it.id }

        val normalizedProviders = settings.providers
            .distinctByPreservingIdentity { it.id }
            .mapPreservingIdentity { provider ->
                val dedupedModels = provider.models.distinctByPreservingIdentity { model -> model.id }
                if (dedupedModels === provider.models) {
                    provider
                } else {
                    when (provider) {
                        is ProviderSetting.Account -> provider.copyProvider(models = dedupedModels)
                        is ProviderSetting.OpenAI -> provider.copy(models = dedupedModels)
                        is ProviderSetting.Google -> provider.copy(models = dedupedModels)
                        is ProviderSetting.Claude -> provider.copy(models = dedupedModels)
                        is ProviderSetting.MultiProtocol -> provider.copy(models = dedupedModels)
                    }
                }
            }

        val normalizedAssistants = settings.assistants
            .distinctByPreservingIdentity { it.id }
            .mapPreservingIdentity { assistant ->
                val mcpServers = assistant.mcpServers.retainValidPreservingIdentity(validMcpServerIds)
                val modeIds = assistant.modeInjectionIds.retainValidPreservingIdentity(validModeInjectionIds)
                val loreIds = assistant.lorebookIds.retainValidPreservingIdentity(validLorebookIds)
                val quickIds = assistant.quickMessageIds.retainValidPreservingIdentity(validQuickMessageIds)
                if (mcpServers === assistant.mcpServers &&
                    modeIds === assistant.modeInjectionIds &&
                    loreIds === assistant.lorebookIds &&
                    quickIds === assistant.quickMessageIds
                ) {
                    assistant
                } else {
                    assistant.copy(
                        mcpServers = mcpServers,
                        modeInjectionIds = modeIds,
                        lorebookIds = loreIds,
                        quickMessageIds = quickIds,
                    )
                }
            }

        val normalizedTtsProviders = settings.ttsProviders.distinctByPreservingIdentity { it.id }
        val asrProviders = settings.asrProviders.distinctByPreservingIdentity { it.id }
        val selectedAsrId = settings.selectedASRProviderId
            ?.takeIf { id -> asrProviders.any { provider -> provider.id == id } }
            ?: asrProviders.firstOrNull()?.id
        val selectedSearchIndex = settings.searchServiceSelected.coerceIn(
            0, (settings.searchServices.size - 1).coerceAtLeast(0),
        )
        val normalizedFavorites = if (settings.favoriteModels.isEmpty()) {
            settings.favoriteModels
        } else {
            val validModelIds = normalizedProviders.asSequence()
                .flatMap { it.models.asSequence() }
                .mapTo(HashSet()) { it.id }
            if (settings.favoriteModels.all { it in validModelIds }) {
                settings.favoriteModels
            } else {
                settings.favoriteModels.filter { it in validModelIds }
            }
        }
        val normalizedModeInjections = settings.modeInjections.distinctByPreservingIdentity { it.id }
        val normalizedLorebooks = settings.lorebooks.distinctByPreservingIdentity { it.id }
        val normalizedQuickMessages = settings.quickMessages.distinctByPreservingIdentity { it.id }

        if (normalizedProviders === settings.providers &&
            normalizedAssistants === settings.assistants &&
            normalizedTtsProviders === settings.ttsProviders &&
            asrProviders === settings.asrProviders &&
            selectedAsrId == settings.selectedASRProviderId &&
            selectedSearchIndex == settings.searchServiceSelected &&
            normalizedFavorites === settings.favoriteModels &&
            normalizedModeInjections === settings.modeInjections &&
            normalizedLorebooks === settings.lorebooks &&
            normalizedQuickMessages === settings.quickMessages
        ) {
            settings
        } else {
            settings.copy(
                providers = normalizedProviders,
                assistants = normalizedAssistants,
                ttsProviders = normalizedTtsProviders,
                asrProviders = asrProviders,
                selectedASRProviderId = selectedAsrId,
                searchServiceSelected = selectedSearchIndex,
                favoriteModels = normalizedFavorites,
                modeInjections = normalizedModeInjections,
                lorebooks = normalizedLorebooks,
                quickMessages = normalizedQuickMessages,
            )
        }
    }
