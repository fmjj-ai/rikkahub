package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

private enum class SelectionScopeState {
    ACTIVE,
    SUPPRESSED,
}

private val LocalSelectionScopeState = compositionLocalOf<SelectionScopeState?> { null }

/**
 * 保持消息子树身份与 LayoutNode 父节点稳定的文本选择容器：
 * - 流式生成期间通过 [DisableSelection] 置空 SelectionRegistrar，避免高频增删 Text 引发
 *   SelectionRegistrar 并发排序崩溃；
 * - 生成结束后原地切换为可选择态，通过 [movableContentOf] 在同一 SelectionContainer 父节点下
 *   零拆卸保留全部 LayoutNode、remember 缓存与正在进行的触摸滚动手势；
 * - 内层组件（如代码块）检测到外层已在选择作用域内时直接复用，避免嵌套创建 SelectionContainer。
 */
@Composable
fun SelectableContent(
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    when (LocalSelectionScopeState.current) {
        SelectionScopeState.ACTIVE -> {
            if (enabled) content() else DisableSelection(content)
        }

        SelectionScopeState.SUPPRESSED -> {
            content()
        }

        null -> {
            val currentContent by rememberUpdatedState(content)
            val stableBody = remember {
                movableContentOf {
                    currentContent()
                }
            }
            SelectionContainer {
                val scopeState = if (enabled) SelectionScopeState.ACTIVE else SelectionScopeState.SUPPRESSED
                CompositionLocalProvider(LocalSelectionScopeState provides scopeState) {
                    if (enabled) {
                        stableBody()
                    } else {
                        DisableSelection {
                            stableBody()
                        }
                    }
                }
            }
        }
    }
}
