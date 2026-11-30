package me.rerere.rikkahub.ui.pages.setting.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.dokar.sonner.ToastType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.ClaudePromptCacheTtl
import me.rerere.ai.provider.ProviderProtocol
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.effectiveDefaultProtocol
import me.rerere.ai.provider.isConfigured
import me.rerere.ai.provider.withBaseUrl
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.DEFAULT_PROVIDERS
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.reflect.KClass

@Composable
fun ProviderConfigure(
    provider: ProviderSetting,
    modifier: Modifier = Modifier,
    onEdit: (provider: ProviderSetting) -> Unit
) {
    when (provider) {
        is ProviderSetting.ChatGPT -> ProviderConfigureChatGPT(provider, modifier, onEdit)
        is ProviderSetting.Account -> Unit
        is ProviderSetting.MultiProtocol -> ProviderConfigureMulti(provider, modifier, onEdit)
        is ProviderSetting.OpenAI,
        is ProviderSetting.Google,
        is ProviderSetting.Claude -> ProviderConfigureSingle(provider, modifier, onEdit)
    }
}

@Composable
private fun ProviderConfigureSingle(
    provider: ProviderSetting,
    modifier: Modifier = Modifier,
    onEdit: (provider: ProviderSetting) -> Unit
) {
    when (provider) {
        is ProviderSetting.Account,
        is ProviderSetting.MultiProtocol -> Unit

        is ProviderSetting.OpenAI -> ProviderConfigureSingleContainer(provider, modifier, onEdit) {
            ProviderConfigureOpenAI(provider, onEdit = onEdit)
        }

        is ProviderSetting.Google -> ProviderConfigureSingleContainer(provider, modifier, onEdit) {
            ProviderConfigureGoogle(provider, onEdit = onEdit)
        }

        is ProviderSetting.Claude -> ProviderConfigureSingleContainer(provider, modifier, onEdit) {
            ProviderConfigureClaude(provider, onEdit = onEdit)
        }
    }
}

@Composable
private fun ProviderConfigureSingleContainer(
    provider: ProviderSetting,
    modifier: Modifier = Modifier,
    onEdit: (provider: ProviderSetting) -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        if (!provider.builtIn) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ProviderSetting.Types.forEachIndexed { index, type ->
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = ProviderSetting.Types.size
                        ),
                        label = { Text(type.simpleName ?: "") },
                        selected = provider::class == type,
                        onClick = { onEdit(provider.convertTo(type)) }
                    )
                }
            }
        }

        content()
    }
}

@Composable
private fun ProviderConfigureMulti(
    provider: ProviderSetting.MultiProtocol,
    modifier: Modifier = Modifier,
    onEdit: (provider: ProviderSetting) -> Unit
) {
    var selectedProtocol by rememberSaveable(provider.id) {
        mutableStateOf(provider.effectiveDefaultProtocol())
    }
    val endpoint = provider.endpointConfig(selectedProtocol)
        ?: provider.blankEndpoint(selectedProtocol)

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        ProviderNameField(
            value = provider.name,
            onValueChange = { onEdit(provider.copy(name = it)) },
        )

        ProviderBaseUrlField(
            value = provider.baseUrl,
            onValueChange = { onEdit(provider.withBaseUrl(it)) },
        )

        ProviderSwitchRow(
            label = stringResource(R.string.setting_provider_page_enable),
            checked = provider.enabled,
            onCheckedChange = { onEdit(provider.copy(enabled = it)) },
        )

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            ProviderProtocol.entries.forEachIndexed { index, protocol ->
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(index, ProviderProtocol.entries.size),
                    label = { Text(protocol.displayName) },
                    selected = selectedProtocol == protocol,
                    onClick = { selectedProtocol = protocol },
                )
            }
        }

        when (selectedProtocol) {
            ProviderProtocol.OPENAI -> ProviderConfigureOpenAI(
                provider = endpoint as ProviderSetting.OpenAI,
                showName = false,
                showBaseUrl = false,
                showEnabled = false,
                onEdit = { onEdit(provider.storeEndpoint(ProviderProtocol.OPENAI, it)) },
            )

            ProviderProtocol.GOOGLE -> ProviderConfigureGoogle(
                provider = endpoint as ProviderSetting.Google,
                showName = false,
                showBaseUrl = false,
                showEnabled = false,
                onEdit = { onEdit(provider.storeEndpoint(ProviderProtocol.GOOGLE, it)) },
            )

            ProviderProtocol.CLAUDE -> ProviderConfigureClaude(
                provider = endpoint as ProviderSetting.Claude,
                showName = false,
                showBaseUrl = false,
                showEnabled = false,
                onEdit = { onEdit(provider.storeEndpoint(ProviderProtocol.CLAUDE, it)) },
            )
        }

        if (provider.endpointConfig(selectedProtocol) == null || !endpoint.isConfigured()) {
            Text(
                text = stringResource(
                    R.string.setting_provider_page_protocol_not_configured,
                    selectedProtocol.displayName
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun ProviderSetting.MultiProtocol.blankEndpoint(protocol: ProviderProtocol): ProviderSetting {
    return when (protocol) {
        ProviderProtocol.OPENAI -> ProviderSetting.OpenAI(
            id = id,
            name = name,
            baseUrl = baseUrl,
            models = emptyList(),
            description = {},
            shortDescription = {},
        )

        ProviderProtocol.GOOGLE -> ProviderSetting.Google(
            id = id,
            name = name,
            baseUrl = baseUrl,
            models = emptyList(),
            description = {},
            shortDescription = {},
        )

        ProviderProtocol.CLAUDE -> ProviderSetting.Claude(
            id = id,
            name = name,
            baseUrl = baseUrl,
            models = emptyList(),
            description = {},
            shortDescription = {},
        )
    }
}

private fun ProviderSetting.MultiProtocol.storeEndpoint(
    protocol: ProviderProtocol,
    endpoint: ProviderSetting,
): ProviderSetting {
    val synced = when (endpoint) {
        is ProviderSetting.OpenAI -> endpoint.copy(
            id = id,
            name = name,
            models = emptyList(),
            balanceOption = balanceOption,
            baseUrl = baseUrl.ifBlank { endpoint.baseUrl },
            builtIn = false,
            description = {},
            shortDescription = {},
        )

        is ProviderSetting.Google -> endpoint.copy(
            id = id,
            name = name,
            models = emptyList(),
            balanceOption = balanceOption,
            baseUrl = baseUrl.ifBlank { endpoint.baseUrl },
            builtIn = false,
            description = {},
            shortDescription = {},
        )

        is ProviderSetting.Claude -> endpoint.copy(
            id = id,
            name = name,
            models = emptyList(),
            balanceOption = balanceOption,
            baseUrl = baseUrl.ifBlank { endpoint.baseUrl },
            builtIn = false,
            description = {},
            shortDescription = {},
        )

        is ProviderSetting.MultiProtocol -> endpoint
        is ProviderSetting.Account -> error("账号提供商不支持多协议端点")
    }
    return withEndpoint(protocol, synced)
}

fun ProviderSetting.convertTo(type: KClass<out ProviderSetting>): ProviderSetting {
    if (this::class == type) return this
    val (apiKey, sourceBaseUrl) = when (this) {
        is ProviderSetting.Account -> return this
        is ProviderSetting.MultiProtocol -> return this
        is ProviderSetting.OpenAI -> this.apiKey to this.baseUrl
        is ProviderSetting.Google -> this.apiKey to this.baseUrl
        is ProviderSetting.Claude -> this.apiKey to this.baseUrl
    }
    val targetDefaultBaseUrl = when (type) {
        ProviderSetting.OpenAI::class -> ProviderSetting.OpenAI().baseUrl
        ProviderSetting.Google::class -> ProviderSetting.Google().baseUrl
        ProviderSetting.Claude::class -> ProviderSetting.Claude().baseUrl
        else -> error("Unsupported provider type: $type")
    }
    val convertedBaseUrl = sourceBaseUrl.convertToTargetBaseUrl(targetDefaultBaseUrl)

    return when (type) {
        ProviderSetting.OpenAI::class -> ProviderSetting.OpenAI(
            id = this.id, enabled = this.enabled, name = this.name, models = this.models,
            balanceOption = this.balanceOption, builtIn = this.builtIn,
            description = this.description, shortDescription = this.shortDescription,
            apiKey = apiKey, baseUrl = convertedBaseUrl
        )
        ProviderSetting.Google::class -> ProviderSetting.Google(
            id = this.id, enabled = this.enabled, name = this.name, models = this.models,
            balanceOption = this.balanceOption, builtIn = this.builtIn,
            description = this.description, shortDescription = this.shortDescription,
            apiKey = apiKey, baseUrl = convertedBaseUrl
        )
        ProviderSetting.Claude::class -> ProviderSetting.Claude(
            id = this.id, enabled = this.enabled, name = this.name, models = this.models,
            balanceOption = this.balanceOption, builtIn = this.builtIn,
            description = this.description, shortDescription = this.shortDescription,
            apiKey = apiKey, baseUrl = convertedBaseUrl
        )
        else -> error("Unsupported provider type: $type")
    }
}

internal fun ProviderSetting.defaultBaseUrlForReset(): String = when (this) {
    is ProviderSetting.Account -> ""
    is ProviderSetting.MultiProtocol -> baseUrl
    is ProviderSetting.OpenAI -> (DEFAULT_PROVIDERS.find { it.id == id } as? ProviderSetting.OpenAI)?.baseUrl
        ?: ProviderSetting.OpenAI().baseUrl
    is ProviderSetting.Google -> (DEFAULT_PROVIDERS.find { it.id == id } as? ProviderSetting.Google)?.baseUrl
        ?: ProviderSetting.Google().baseUrl
    is ProviderSetting.Claude -> (DEFAULT_PROVIDERS.find { it.id == id } as? ProviderSetting.Claude)?.baseUrl
        ?: ProviderSetting.Claude().baseUrl
}

internal fun ProviderSetting.resetBaseUrlToDefault(): ProviderSetting = when (this) {
    is ProviderSetting.Account,
    is ProviderSetting.MultiProtocol -> this
    is ProviderSetting.OpenAI -> copy(baseUrl = defaultBaseUrlForReset())
    is ProviderSetting.Google -> copy(baseUrl = defaultBaseUrlForReset())
    is ProviderSetting.Claude -> copy(baseUrl = defaultBaseUrlForReset())
}

internal fun ProviderSetting.isUsingDefaultBaseUrl(): Boolean = when (this) {
    is ProviderSetting.Account -> true
    is ProviderSetting.MultiProtocol -> false
    is ProviderSetting.OpenAI -> baseUrl == defaultBaseUrlForReset()
    is ProviderSetting.Google -> baseUrl == defaultBaseUrlForReset()
    is ProviderSetting.Claude -> baseUrl == defaultBaseUrlForReset()
}

private fun String.convertToTargetBaseUrl(targetDefaultBaseUrl: String): String {
    val sourceUrl = this.toHttpUrlOrNull() ?: return this
    val sourceHost = sourceUrl.host.lowercase()
    if (sourceHost in OFFICIAL_PROVIDER_HOSTS) return targetDefaultBaseUrl
    val targetUrl = targetDefaultBaseUrl.toHttpUrlOrNull() ?: return this
    val convertedPath = sourceUrl.encodedPath.convertToTargetPath(targetUrl.encodedPath)
    return sourceUrl.newBuilder().encodedPath(convertedPath).build().toString()
}

private fun String.convertToTargetPath(targetPath: String): String {
    val source = this.normalizePath()
    val target = targetPath.normalizePath()
    val replaced = when {
        source.lowercase().endsWith(V1_BETA_SUFFIX) -> source.dropLast(V1_BETA_SUFFIX.length) + target
        source.lowercase().endsWith(V1_SUFFIX) -> source.dropLast(V1_SUFFIX.length) + target
        source.isBlank() -> target
        else -> source + target
    }
    return replaced.normalizePath()
}

private fun String.normalizePath(): String {
    val value = this.trim()
    if (value.isEmpty() || value == "/") return ""
    val path = if (value.startsWith("/")) value else "/$value"
    return path.trimEnd('/')
}

private fun String.isValidBaseUrl(): Boolean = this.toHttpUrlOrNull() != null

private const val OPENAI_OFFICIAL_HOST = "api.openai.com"
private const val GOOGLE_OFFICIAL_HOST = "generativelanguage.googleapis.com"
private const val CLAUDE_OFFICIAL_HOST = "api.anthropic.com"
private const val V1_SUFFIX = "/v1"
private const val V1_BETA_SUFFIX = "/v1beta"
private val OFFICIAL_PROVIDER_HOSTS = setOf(
    OPENAI_OFFICIAL_HOST,
    GOOGLE_OFFICIAL_HOST,
    CLAUDE_OFFICIAL_HOST
)

@Composable
private fun ProviderNameField(
    value: String,
    maxLines: Int = Int.MAX_VALUE,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.setting_provider_page_name)) },
        modifier = Modifier.fillMaxWidth(),
        maxLines = maxLines,
    )
}

@Composable
private fun ProviderApiKeyField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    var keyVisible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.setting_provider_page_api_key)) },
        modifier = Modifier.fillMaxWidth(),
        maxLines = 3,
        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { keyVisible = !keyVisible }) {
                Icon(if (keyVisible) HugeIcons.ViewOff else HugeIcons.View, contentDescription = null)
            }
        },
    )
}

@Composable
private fun ProviderBaseUrlField(
    value: String,
    isError: Boolean = value.isNotBlank() && !value.isValidBaseUrl(),
    supportingText: (@Composable () -> Unit)? = null,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.trim()) },
        label = { Text(stringResource(R.string.setting_provider_page_api_base_url)) },
        modifier = Modifier.fillMaxWidth(),
        isError = isError,
        supportingText = supportingText,
    )
}

@Composable
private fun ProviderSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun ProviderConfigureOpenAI(
    provider: ProviderSetting.OpenAI,
    showName: Boolean = true,
    showBaseUrl: Boolean = true,
    showEnabled: Boolean = true,
    onEdit: (provider: ProviderSetting.OpenAI) -> Unit,
) {
    val toaster = LocalToaster.current

    provider.description()

    if (showName) {
        ProviderNameField(
            value = provider.name,
            onValueChange = { onEdit(provider.copy(name = it)) },
        )
    }

    ProviderApiKeyField(
        value = provider.apiKey,
        onValueChange = { onEdit(provider.copy(apiKey = it)) },
    )

    if (showBaseUrl) {
        ProviderBaseUrlField(
            value = provider.baseUrl,
            onValueChange = { onEdit(provider.copy(baseUrl = it)) },
        )
    }

    if (!provider.useResponseApi) {
        OutlinedTextField(
            value = provider.chatCompletionsPath,
            onValueChange = { onEdit(provider.copy(chatCompletionsPath = it.trim())) },
            label = { Text(stringResource(R.string.setting_provider_page_api_path)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !provider.builtIn,
        )
    }

    if (showEnabled) {
        ProviderSwitchRow(
            label = stringResource(R.string.setting_provider_page_enable),
            checked = provider.enabled,
            onCheckedChange = { onEdit(provider.copy(enabled = it)) },
        )
    }

    val responseAPIWarning = stringResource(R.string.setting_provider_page_response_api_warning)
    ProviderSwitchRow(
        label = stringResource(R.string.setting_provider_page_response_api),
        checked = provider.useResponseApi,
        onCheckedChange = {
            onEdit(provider.copy(useResponseApi = it))
            if (!it) {
                toaster.show(message = responseAPIWarning, type = ToastType.Warning)
            }
        }
    )

    ProviderSwitchRow(
        label = stringResource(R.string.setting_provider_page_include_history_reasoning),
        checked = provider.includeHistoryReasoning,
        onCheckedChange = { onEdit(provider.copy(includeHistoryReasoning = it)) },
    )
}

@Composable
private fun ProviderConfigureClaude(
    provider: ProviderSetting.Claude,
    showName: Boolean = true,
    showBaseUrl: Boolean = true,
    showEnabled: Boolean = true,
    onEdit: (provider: ProviderSetting.Claude) -> Unit,
) {
    provider.description()

    if (showName) {
        ProviderNameField(
            value = provider.name,
            maxLines = 3,
            onValueChange = { onEdit(provider.copy(name = it)) },
        )
    }

    ProviderApiKeyField(
        value = provider.apiKey,
        onValueChange = { onEdit(provider.copy(apiKey = it)) },
    )

    if (showBaseUrl) {
        ProviderBaseUrlField(
            value = provider.baseUrl,
            onValueChange = { onEdit(provider.copy(baseUrl = it)) },
        )
    }

    if (showEnabled) {
        ProviderSwitchRow(
            label = stringResource(R.string.setting_provider_page_enable),
            checked = provider.enabled,
            onCheckedChange = { onEdit(provider.copy(enabled = it)) },
        )
    }

    ProviderSwitchRow(
        label = stringResource(R.string.setting_provider_page_claude_prompt_caching),
        checked = provider.promptCaching,
        onCheckedChange = { onEdit(provider.copy(promptCaching = it)) },
    )

    if (provider.promptCaching) {
        Text(stringResource(R.string.setting_provider_page_claude_prompt_cache_ttl))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            ClaudePromptCacheTtl.entries.forEachIndexed { index, ttl ->
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = ClaudePromptCacheTtl.entries.size
                    ),
                    label = {
                        Text(
                            when (ttl) {
                                ClaudePromptCacheTtl.FIVE_MINUTES -> stringResource(R.string.setting_provider_page_claude_prompt_cache_ttl_5m)
                                ClaudePromptCacheTtl.ONE_HOUR -> stringResource(R.string.setting_provider_page_claude_prompt_cache_ttl_1h)
                            }
                        )
                    },
                    selected = provider.promptCacheTtl == ttl,
                    onClick = { onEdit(provider.copy(promptCacheTtl = ttl)) }
                )
            }
        }
    }
}

@Composable
private fun ProviderConfigureGoogle(
    provider: ProviderSetting.Google,
    showName: Boolean = true,
    showBaseUrl: Boolean = true,
    showEnabled: Boolean = true,
    onEdit: (provider: ProviderSetting.Google) -> Unit,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val serviceAccountJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        try {
            val content = context.contentResolver.openInputStream(uri)
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: return@rememberLauncherForActivityResult
            val json = Json.parseToJsonElement(content).jsonObject
            onEdit(
                provider.copy(
                    projectId = json["project_id"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null } ?: provider.projectId,
                    serviceAccountEmail = json["client_email"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null } ?: provider.serviceAccountEmail,
                    privateKey = json["private_key"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null } ?: provider.privateKey,
                )
            )
            toaster.show("Service account imported", type = ToastType.Success)
        } catch (e: Exception) {
            toaster.show("Failed to import: ${e.message}", type = ToastType.Error)
        }
    }

    provider.description()

    if (showName) {
        ProviderNameField(
            value = provider.name,
            onValueChange = { onEdit(provider.copy(name = it)) },
        )
    }

    if (!(provider.vertexAI && provider.useServiceAccount)) {
        ProviderApiKeyField(
            value = provider.apiKey,
            onValueChange = { onEdit(provider.copy(apiKey = it)) },
        )
    }

    if (showBaseUrl && !provider.vertexAI) {
        ProviderBaseUrlField(
            value = provider.baseUrl,
            isError = provider.baseUrl.isNotBlank() && (
                !provider.baseUrl.isValidBaseUrl() || !provider.baseUrl.endsWith(V1_BETA_SUFFIX)
            ),
            supportingText = if (!provider.baseUrl.endsWith(V1_BETA_SUFFIX)) {
                { Text("The base URL usually ends with `/v1beta`") }
            } else null,
            onValueChange = { onEdit(provider.copy(baseUrl = it)) },
        )
    }

    if (showEnabled) {
        ProviderSwitchRow(
            label = stringResource(R.string.setting_provider_page_enable),
            checked = provider.enabled,
            onCheckedChange = { onEdit(provider.copy(enabled = it)) },
        )
    }

    ProviderSwitchRow(
        label = stringResource(R.string.setting_provider_page_vertex_ai),
        checked = provider.vertexAI,
        onCheckedChange = { onEdit(provider.copy(vertexAI = it)) },
    )

    if (provider.vertexAI) {
        ProviderSwitchRow(
            label = stringResource(R.string.setting_provider_page_use_service_account),
            checked = provider.useServiceAccount,
            onCheckedChange = { onEdit(provider.copy(useServiceAccount = it)) },
        )
    }

    if (provider.vertexAI && provider.useServiceAccount) {
        OutlinedButton(
            onClick = { serviceAccountJsonLauncher.launch(arrayOf("application/json", "*/*")) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.setting_provider_page_import_service_account_json))
        }

        OutlinedTextField(
            value = provider.serviceAccountEmail,
            onValueChange = { onEdit(provider.copy(serviceAccountEmail = it.trim())) },
            label = { Text(stringResource(R.string.setting_provider_page_service_account_email)) },
            modifier = Modifier.fillMaxWidth(),
        )

        var privateKeyVisible by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = provider.privateKey,
            onValueChange = { onEdit(provider.copy(privateKey = it)) },
            label = { Text(stringResource(R.string.setting_provider_page_private_key)) },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 6,
            minLines = 3,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetbrainsMono),
            visualTransformation = if (privateKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { privateKeyVisible = !privateKeyVisible }) {
                    Icon(if (privateKeyVisible) HugeIcons.ViewOff else HugeIcons.View, contentDescription = null)
                }
            },
        )

        OutlinedTextField(
            value = provider.location,
            onValueChange = { onEdit(provider.copy(location = it.trim())) },
            label = { Text(stringResource(R.string.setting_provider_page_location)) },
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = provider.projectId,
            onValueChange = { onEdit(provider.copy(projectId = it.trim())) },
            label = { Text(stringResource(R.string.setting_provider_page_project_id)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
