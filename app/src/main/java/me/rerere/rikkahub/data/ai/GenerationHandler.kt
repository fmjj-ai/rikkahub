package me.rerere.rikkahub.data.ai

import me.rerere.rikkahub.data.ai.transformers.OutputMessageProjection
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.core.merge
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.DEFAULT_CLAUDE_MAX_TOKENS
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.handleMessageChunk
import me.rerere.ai.ui.limitContext
import me.rerere.ai.ui.contextMessages
import me.rerere.ai.ui.contextFingerprint
import me.rerere.ai.ui.contextUsage
import me.rerere.ai.ui.estimateTokens
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.MessageTransformer
import me.rerere.rikkahub.data.ai.transformers.OutputMessageTransformer
import me.rerere.rikkahub.data.files.FileFolders
import java.io.File
import me.rerere.rikkahub.data.ai.transformers.onGenerationFinish
import me.rerere.rikkahub.data.ai.transformers.transforms
import me.rerere.rikkahub.data.ai.transformers.visualTransforms
import me.rerere.rikkahub.data.ai.tools.ToolCallContext
import me.rerere.rikkahub.data.ai.tools.buildMemoryTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.resolveEndpoint
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantMemory
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.utils.applyPlaceholders
import java.util.Locale
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val TAG = "GenerationHandler"
private const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

@Serializable
sealed interface GenerationChunk {
    data class Messages(
        val messages: List<UIMessage>
    ) : GenerationChunk
}

class GenerationHandler(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val json: Json,
    private val memoryRepo: MemoryRepository,
) {
    private fun completeTools(assistant: Assistant, tools: List<Tool>): List<Tool> = buildList {
        if (assistant.enableMemory) {
            val memoryAssistantId = if (assistant.useGlobalMemory) {
                MemoryRepository.GLOBAL_MEMORY_ID
            } else {
                assistant.id.toString()
            }
            addAll(buildMemoryTools(
                json = json,
                onCreation = { content -> memoryRepo.addMemory(memoryAssistantId, content) },
                onUpdate = { id, content -> memoryRepo.updateContent(id, content) },
                onDelete = { id -> memoryRepo.deleteMemory(id) },
            ))
        }
        addAll(tools)
    }

    fun generateText(
        conversationId: Uuid,
        settings: Settings,
        model: Model,
        messages: List<UIMessage>,
        inputTransformers: List<InputMessageTransformer> = emptyList(),
        outputTransformers: List<OutputMessageTransformer> = emptyList(),
        assistant: Assistant,
        memories: List<AssistantMemory>? = null,
        tools: List<Tool> = emptyList(),
        maxSteps: Int = 256,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        conversationSystemPrompt: String? = null,
        conversationModeInjectionIds: Set<Uuid> = emptySet(),
        conversationLorebookIds: Set<Uuid> = emptySet(),
        workspaceCwd: String? = null,
        compressContext: suspend (List<UIMessage>) -> List<UIMessage> = { it },
    ): Flow<GenerationChunk> = flow {
        val provider = model.resolveEndpoint(settings.providers)
            ?: error("Provider not found or protocol not configured for model ${model.modelId}")
        val providerImpl = providerManager.getProviderByType(provider)

        var messages: List<UIMessage> = messages

        for (stepIndex in 0 until maxSteps) {
            Log.i(TAG, "streamText: start step #$stepIndex (${model.id})")

            val toolsInternal = completeTools(assistant, tools)

            // Check if we have tool calls ready to continue after user interaction.
            val pendingTools = messages.lastOrNull()?.getTools()?.filter {
                it.canResumeExecution
            } ?: emptyList()

            val toolsToProcess: List<UIMessagePart.Tool>

            // Skip generation if we have approved/denied tool calls to handle
            if (pendingTools.isEmpty()) {
                val projection = OutputMessageProjection(
                    messageLocal = outputTransformers.all {
                        it is OutputMessageTransformer && it.supportsSingleMessageProjection
                    },
                    transform = { input ->
                        input.transforms(outputTransformers, context, model, assistant, settings)
                    },
                    visualTransform = { input ->
                        input.visualTransforms(outputTransformers, context, model, assistant, settings)
                    },
                )
                generateInternal(
                    conversationId = conversationId,
                    assistant = assistant,
                    settings = settings,
                    messages = messages,
                    onUpdateMessages = {
                        val projected = projection.project(it)
                        messages = projected.messages
                        emit(GenerationChunk.Messages(projected.visualMessages))
                    },
                    transformers = inputTransformers,
                    model = model,
                    providerImpl = providerImpl,
                    provider = provider,
                    tools = toolsInternal,
                    memories = memories ?: emptyList(),
                    stream = assistant.streamOutput,
                    processingStatus = processingStatus,
                    conversationSystemPrompt = conversationSystemPrompt,
                    conversationModeInjectionIds = conversationModeInjectionIds,
                    conversationLorebookIds = conversationLorebookIds,
                    workspaceCwd = workspaceCwd,
                    compressContext = compressContext,
                )
                messages = messages.visualTransforms(
                    transformers = outputTransformers,
                    context = context,
                    model = model,
                    assistant = assistant,
                    settings = settings
                )
                messages = messages.onGenerationFinish(
                    transformers = outputTransformers,
                    context = context,
                    model = model,
                    assistant = assistant,
                    settings = settings
                )
                messages = messages.slice(0 until messages.lastIndex) + messages.last().copy(
                    finishedAt = Clock.System.now()
                        .toLocalDateTime(TimeZone.currentSystemDefault())
                )
                emit(GenerationChunk.Messages(messages))

                val tools = messages.last().getTools().filter { !it.isExecuted }
                if (tools.isEmpty()) {
                    // no tool calls, break
                    break
                }

                // Check for tools that need approval
                var hasPendingApproval = false
                val updatedTools = tools.map { tool ->
                    val toolDef = toolsInternal.find { it.name == tool.toolName }
                    when {
                        // Tool needs approval and state is Auto -> set to Pending
                        toolDef?.needsApproval(tool.inputAsJson()) == true &&
                            tool.approvalState is ToolApprovalState.Auto -> {
                            hasPendingApproval = true
                            tool.copy(approvalState = ToolApprovalState.Pending)
                        }
                        // State is Pending -> keep waiting
                        tool.approvalState is ToolApprovalState.Pending -> {
                            hasPendingApproval = true
                            tool
                        }

                        else -> tool
                    }
                }

                // If any tools were updated to Pending, update the message and break
                if (updatedTools != tools) {
                    val lastMessage = messages.last()
                    val updatedParts = lastMessage.parts.map { part ->
                        if (part is UIMessagePart.Tool) {
                            updatedTools.find { it.toolCallId == part.toolCallId } ?: part
                        } else {
                            part
                        }
                    }
                    messages = messages.dropLast(1) + lastMessage.copy(parts = updatedParts)
                    emit(GenerationChunk.Messages(messages))
                }

                // If there are pending approvals, break and wait for user
                if (hasPendingApproval) {
                    Log.i(TAG, "generateText: waiting for tool approval")
                    break
                }

                toolsToProcess = updatedTools
            } else {
                // Resuming after user interaction - use the resumable tools directly.
                Log.i(TAG, "generateText: resuming with ${pendingTools.size} resumable tools")
                toolsToProcess = messages.last().getTools().filter { it.canResumeExecution }
            }

            // Handle tools (execute approved tools, handle denied tools)
            val executedTools = arrayListOf<UIMessagePart.Tool>()
            toolsToProcess.forEach { tool ->
                when (tool.approvalState) {
                    is ToolApprovalState.Denied -> {
                        // Tool was denied by user
                        val reason = (tool.approvalState as ToolApprovalState.Denied).reason
                        executedTools += tool.copy(
                            output = listOf(
                                UIMessagePart.Text(
                                    json.encodeToString(
                                        buildJsonObject {
                                            put(
                                                "error",
                                                JsonPrimitive("Tool execution denied by user. Reason: ${reason.ifBlank { "No reason provided" }}")
                                            )
                                        }
                                    )
                                )
                            )
                        )
                    }

                    is ToolApprovalState.Answered -> {
                        // Tool was answered by user (e.g., ask_user tool)
                        val answer = (tool.approvalState as ToolApprovalState.Answered).answer
                        executedTools += tool.copy(
                            output = listOf(
                                UIMessagePart.Text(answer)
                            )
                        )
                    }

                    is ToolApprovalState.Pending -> {
                        // Should not reach here, but just in case
                    }

                    else -> {
                        // Auto or Approved - execute the tool
                        runCatching {
                            val toolDef = toolsInternal.find { toolDef -> toolDef.name == tool.toolName }
                                ?: error("Tool ${tool.toolName} not found")
                            val args = runCatching {
                                json.parseToJsonElement(tool.input.ifBlank { "{}" })
                            }.getOrElse {
                                error("Invalid tool arguments JSON for ${tool.toolName}: ${it.message}")
                            }
                            Log.i(TAG, "generateText: executing tool ${toolDef.name} with args: $args")
                            // 把 toolCallId 放进协程上下文，需要"按调用定位"的工具（如生图预览）才能拿到它
                            val result = withContext(ToolCallContext(
                                tool.toolCallId, messages.contextMessages().limitContext(assistant.contextMessageLimit),
                            )) {
                                toolDef.execute(args)
                            }
                            val hasShellAccess = toolsInternal.any { it.name == "workspace_shell" }
                            executedTools += tool.copy(
                                output = maybeTruncateToolOutput(tool.toolCallId, result, hasShellAccess)
                            )
                        }.onFailure {
                            // 区分外层生成任务被取消 与 工具内部局部 withTimeout 超时（TimeoutCancellationException）
                            if (it is kotlinx.coroutines.TimeoutCancellationException) {
                                kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                                    if (!ctx[kotlinx.coroutines.Job]?.isActive.let { active -> active ?: true }) {
                                        throw it
                                    }
                                }
                            } else if (it is CancellationException) {
                                throw it
                            }
                            it.printStackTrace()
                            executedTools += tool.copy(
                                output = listOf(
                                    UIMessagePart.Text(
                                        json.encodeToString(
                                            buildJsonObject {
                                                put(
                                                    "error",
                                                    JsonPrimitive(buildString {
                                                        append("[${it.javaClass.name}] ${it.message}")
                                                        append("\n${it.stackTraceToString()}")
                                                    })
                                                )
                                            }
                                        )
                                    )
                                )
                            )
                        }
                    }
                }
            }

            if (executedTools.isEmpty()) {
                // No results to add (all tools were pending)
                break
            }

            // Update last message with executed tools (NOT create TOOL message)
            val lastMessage = messages.last()
            val updatedParts = lastMessage.parts.map { part ->
                if (part is UIMessagePart.Tool) {
                    executedTools.find { it.toolCallId == part.toolCallId } ?: part
                } else part
            }
            messages = messages.dropLast(1) + lastMessage.copy(parts = updatedParts)
            emit(
                GenerationChunk.Messages(
                    messages.transforms(
                        transformers = outputTransformers,
                        context = context,
                        model = model,
                        assistant = assistant,
                        settings = settings
                    )
                )
            )
        }

    }.flowOn(Dispatchers.IO)

    /** 普通压缩与聊天共用请求前缀；返回 null 只表示发送前预算不足，尚未发出请求。 */
    internal suspend fun generateCompressionSummary(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        messages: List<UIMessage>,
        tools: List<Tool>,
        memories: List<AssistantMemory>,
        conversation: Conversation,
        inputTransformers: List<InputMessageTransformer>,
        additionalPrompt: String,
    ): String? {
        check(messages.contextMessages().none { message -> message.getTools().any { !it.isExecuted } }) {
            "请先完成或取消待处理工具调用，再压缩这部分历史。"
        }
        val provider = model.resolveEndpoint(settings.providers) ?: error("聊天模型的提供商或协议未配置")
        val actualTools = completeTools(assistant, tools)
        val requestMessages = prepareChatMessages(
            context, assistant, settings, model, messages, actualTools, memories, inputTransformers,
            MutableStateFlow(null), conversation.customSystemPrompt, conversation.modeInjectionIds,
            conversation.lorebookIds, conversation.workspaceCwd,
        )
        val instruction = buildCompressPrompt(
            additionalPrompt = additionalPrompt,
            locale = Locale.getDefault().displayName,
        )
        val toolTokens = actualTools.sumOf {
            (it.name + it.description + it.parameters()).estimateTokens().toLong()
        }
        val reserved = if (provider is ProviderSetting.Claude) DEFAULT_CLAUDE_MAX_TOKENS else 16_384
        if (!canUseSingleCompressionRequest(
                requestMessages.estimateTokens(), toolTokens, instruction.estimateTokens(), reserved, model.contextWindow
            )
        ) return null

        val result = providerManager.getProviderByType(provider).generateText(
            providerSetting = provider,
            messages = requestMessages + UIMessage.user(instruction),
            // 工具定义和请求参数不变；总结不受聊天回复输出上限限制。
            params = chatGenerationParams(assistant, model, provider, actualTools, conversation.id).copy(maxTokens = null),
        )
        val message = result.choices.firstOrNull()?.message ?: error("压缩模型没有返回消息，原记录已保留")
        check(message.getTools().isEmpty()) { "压缩模型返回了工具调用而非摘要，原记录已保留" }
        return message.toText().trim().takeIf { it.isNotBlank() }
            ?: error("压缩模型返回了空摘要，原记录已保留")
    }

    private suspend fun generateInternal(
        conversationId: Uuid,
        assistant: Assistant,
        settings: Settings,
        messages: List<UIMessage>,
        onUpdateMessages: suspend (List<UIMessage>) -> Unit,
        transformers: List<MessageTransformer>,
        model: Model,
        providerImpl: Provider<ProviderSetting>,
        provider: ProviderSetting,
        tools: List<Tool>,
        memories: List<AssistantMemory>,
        stream: Boolean,
        processingStatus: MutableStateFlow<String?> = MutableStateFlow(null),
        conversationSystemPrompt: String? = null,
        conversationModeInjectionIds: Set<Uuid> = emptySet(),
        conversationLorebookIds: Set<Uuid> = emptySet(),
        workspaceCwd: String? = null,
        compressContext: suspend (List<UIMessage>) -> List<UIMessage> = { it },
    ) {
        var messages = messages
        suspend fun prepareMessages(): List<UIMessage> = prepareChatMessages(
            context, assistant, settings, model, messages, tools, memories, transformers,
            processingStatus, conversationSystemPrompt, conversationModeInjectionIds,
            conversationLorebookIds, workspaceCwd,
        ).let { prepared ->
            me.rerere.rikkahub.data.visualization.VizPrompt.appendToChat(
                prepared,
                assistant.enableInteractiveVisualization && settings.displaySetting.enableInlineVisualizations,
            )
        }

        var internalMessages = prepareMessages()
        val toolTokens = tools.sumOf { tool ->
            (tool.name + tool.description + tool.parameters().toString()).estimateTokens().toLong()
        }
        fun inputTokenCount() = maxOf(
            (internalMessages.estimateTokens().toLong() + toolTokens).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            messages.contextUsage(model, messageLimit = assistant.contextMessageLimit).usedTokens,
        )
        val reservedOutput = assistant.maxTokens?.coerceAtLeast(0)
            ?: if (provider is ProviderSetting.Claude) DEFAULT_CLAUDE_MAX_TOKENS else 0
        val initialInputTokens = inputTokenCount()
        if (initialInputTokens >= model.autoCompressThreshold ||
            initialInputTokens.toLong() + reservedOutput > model.contextWindow
        ) {
            val compacted = compressContext(messages)
            if (compacted != messages) {
                messages = compacted
                internalMessages = prepareMessages()
            }
        }
        val inputTokens = inputTokenCount()
        check(inputTokens.toLong() + reservedOutput <= model.contextWindow) {
            "当前输入约 $inputTokens Token，预留输出 $reservedOutput Token，超过模型总上下文 ${model.contextWindow}。" +
                "请缩短当前输入、减少附件，或调整模型上下文设置。"
        }
        val inputHash = messages.contextMessages().contextFingerprint()
        suspend fun publishMessages() {
            if (messages.lastOrNull()?.role == MessageRole.ASSISTANT) {
                messages = messages.dropLast(1) + messages.last().copy(
                    contextInputTokens = inputTokens,
                    contextInputHash = inputHash,
                )
            }
            onUpdateMessages(messages)
        }
        val params = chatGenerationParams(assistant, model, provider, tools, conversationId)
        if (stream) {
            providerImpl.streamText(
                providerSetting = provider,
                messages = internalMessages,
                params = params
            ).collect {
                messages = messages.handleMessageChunk(chunk = it, model = model)
                it.usage?.let { usage ->
                    val last = messages.last()
                    messages = messages.dropLast(1) + last.copy(usage = last.usage.merge(usage))
                }
                publishMessages()
            }
        } else {
            val chunk = providerImpl.generateText(
                providerSetting = provider,
                messages = internalMessages,
                params = params,
            )
            messages = messages.handleMessageChunk(chunk = chunk, model = model)
            chunk.usage?.let { usage ->
                val last = messages.last()
                messages = messages.dropLast(1) + last.copy(usage = last.usage.merge(usage))
            }
            publishMessages()
        }
    }

    private fun maybeTruncateToolOutput(
        toolCallId: String,
        output: List<UIMessagePart>,
        hasShellAccess: Boolean,
    ): List<UIMessagePart> {
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val nonTextParts = output.filter { it !is UIMessagePart.Text }
        val totalChars = textParts.sumOf { it.text.length }

        if (totalChars <= MAX_TOOL_OUTPUT_CHARS || !hasShellAccess) return output

        Log.i(TAG, "maybeTruncateToolOutput: truncating tool $toolCallId output ($totalChars chars)")

        val fullText = textParts.joinToString("\n") { it.text }
        val preview = fullText.take(TOOL_OUTPUT_PREVIEW_CHARS)

        val fileName = "${toolCallId}.txt"
        val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
        File(outputDir, fileName).writeText(fullText)

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: $totalChars characters total]")
                    appendLine("Full output saved to: /tool_outputs/$fileName")
                    appendLine("Use shell to read: `cat /tool_outputs/$fileName`")
                    appendLine("Use shell to search: `grep \"pattern\" /tool_outputs/$fileName`")
                    appendLine()
                    append(preview)
                }
            )
        ) + nonTextParts
    }

    fun translateText(
        settings: Settings,
        sourceText: String,
        targetLanguage: Locale,
        onStreamUpdate: ((String) -> Unit)? = null
    ): Flow<String> = flow {
        val model = settings.providers.findModelById(settings.translateModeId)
            ?: error("Translation model not found")
        val provider = model.resolveEndpoint(settings.providers)
            ?: error("Translation provider not found or protocol not configured")

        val providerHandler = providerManager.getProviderByType(provider)

        if (!ModelRegistry.QWEN_MT.match(model.modelId)) {
            // Use regular translation with prompt
            val prompt = settings.translatePrompt.applyPlaceholders(
                "source_text" to sourceText,
                "target_lang" to targetLanguage.toString(),
            )

            var messages = listOf(UIMessage.user(prompt))
            var translatedText = ""

            providerHandler.streamText(
                providerSetting = provider,
                messages = messages,
                params = TextGenerationParams(
                    model = model,
                    reasoningLevel = ReasoningLevel.fromBudgetTokens(settings.translateThinkingBudget),
                ),
            ).collect { chunk ->
                messages = messages.handleMessageChunk(chunk)
                translatedText = messages.lastOrNull()?.toText() ?: ""

                if (translatedText.isNotBlank()) {
                    onStreamUpdate?.invoke(translatedText)
                    emit(translatedText)
                }
            }
        } else {
            // Use Qwen MT model with special translation options
            val messages = listOf(UIMessage.user(sourceText))
            val chunk = providerHandler.generateText(
                providerSetting = provider,
                messages = messages,
                params = TextGenerationParams(
                    model = model,
                    temperature = 0.3f,
                    topP = 0.95f,
                    customBody = listOf(
                        CustomBody(
                            key = "translation_options",
                            value = buildJsonObject {
                                put("source_lang", JsonPrimitive("auto"))
                                put(
                                    "target_lang",
                                    JsonPrimitive(targetLanguage.getDisplayLanguage(Locale.ENGLISH))
                                )
                            }
                        )
                    )
                ),
            )
            val translatedText = chunk.choices.firstOrNull()?.message?.toText() ?: ""

            if (translatedText.isNotBlank()) {
                onStreamUpdate?.invoke(translatedText)
                emit(translatedText)
            }
        }
    }.flowOn(Dispatchers.IO)
}
