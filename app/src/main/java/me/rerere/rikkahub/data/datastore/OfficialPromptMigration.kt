package me.rerere.rikkahub.data.datastore

import me.rerere.rikkahub.data.ai.prompts.DEFAULT_COMPRESS_PROMPT
import me.rerere.rikkahub.data.ai.prompts.LEGACY_COMPRESS_PROMPT
import me.rerere.rikkahub.data.model.Assistant

private val LEGACY_DEFAULT_ASSISTANT_PROMPT: String by lazy {
    DEFAULT_ASSISTANTS[1].systemPrompt.replace("- Date: {{cur_date}}", "- Time: {{cur_datetime}}")
}

internal fun Assistant.withOfficialDefaultPrompt(): Assistant {
    val default = DEFAULT_ASSISTANTS[1]
    // 仅迁移未被用户编辑过的内置文本，不改用户助手、会话或工作区提示。
    return if (id == default.id && systemPrompt == LEGACY_DEFAULT_ASSISTANT_PROMPT) {
        copy(systemPrompt = default.systemPrompt)
    } else {
        this
    }
}

internal fun officialDefaultCompressPrompt(prompt: String): String =
    if (prompt == LEGACY_COMPRESS_PROMPT) DEFAULT_COMPRESS_PROMPT else prompt
