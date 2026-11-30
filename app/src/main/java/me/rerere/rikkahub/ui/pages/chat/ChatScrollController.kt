package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 与会话一起保存的意图；旋转和返回页面不重新执行首次落底。 */
@Stable
internal class ChatScrollIntent(initialized: Boolean = false, following: Boolean = false) {
    var initialized by mutableStateOf(initialized)
    var following by mutableStateOf(following)

    companion object {
        val Saver = listSaver<ChatScrollIntent, Boolean>(
            save = { listOf(it.initialized, it.following) },
            restore = { ChatScrollIntent(it[0], it[1]) },
        )
    }
}

/**
 * 轻量级聊天列表滚动协调器：
 * - 程序定位统一使用非阻塞 [LazyListState.requestScrollToItem]，不抢占 Scrollable 互斥锁、不打断惯性滑动，
 *   也不翻转 `isScrollInProgress`；
 * - 闲置阅读态关闭布局快照监听（[shouldObserveLayout] 为 false），用户上下滑动时零对象分配、零协程唤醒；
 * - 生成结束后立即撤销本轮自动跟随，不追加任何回底定位命令。
 */
@Stable
internal class ChatScrollController(
    val state: LazyListState,
    private val scope: CoroutineScope,
    private val intent: ChatScrollIntent = ChatScrollIntent(),
) {
    internal data class Anchor(val key: String, val offset: Int, val index: Int)

    private var itemKeys: List<String?> = emptyList()
    private var messageCount = 0
    private var pendingTail by mutableStateOf(false)
    private var tailFromSend = false
    private var generating by mutableStateOf(false)
    private var requestVersion = 0L
    private var userMovedTowardTail = false
    private var userReachedTail = false
    private var userFling = false
    private var pendingTailMinMessages = 0
    private var pendingNode by mutableStateOf<String?>(null)
    private var pendingNodeOffset = 0
    private var autoScrollEnabled by mutableStateOf(true)
    private var viewerOpen by mutableStateOf(false)
    private var resumeAfterViewer: Anchor? = null
    private var viewerKeys: List<String?> = emptyList()
    private var syncJob: Job? = null

    val shouldObserveLayout: Boolean
        get() = !viewerOpen && (pendingNode != null || pendingTail || canFollow())

    private val listenerJob = scope.launch {
        launch {
            state.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start || interaction is DragInteraction.Cancel) {
                    onBrowse()
                }
            }
        }
        launch {
            snapshotFlow { state.isScrollInProgress }.collect { inProgress ->
                if (!inProgress) onUserScrollFinished()
            }
        }
    }

    /** 只记录真实输入方向与触底证据，不消费滚动量，也不在每帧启动协程。 */
    val nestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available.y != 0f) {
                val towardTail = available.y < 0f
                val alreadyAtTail = towardTail && isAtTailBoundary()
                val reached = (userMovedTowardTail && userReachedTail && towardTail) || alreadyAtTail
                onBrowse(towardTail = towardTail)
                userReachedTail = reached
            }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if ((source == NestedScrollSource.UserInput || userFling) && consumed.y != 0f) {
                userMovedTowardTail = consumed.y < 0f
                userReachedTail = userMovedTowardTail && isAtTailBoundary()
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            userFling = userMovedTowardTail || available.y != 0f
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            userFling = false
            onUserScrollFinished()
            return Velocity.Zero
        }
    }

    private fun isAtTailBoundary(): Boolean =
        !state.canScrollForward && state.layoutInfo.visibleItemsInfo.any { it.key == ScrollTailKey }

    private fun cancelRequest() {
        requestVersion++
        syncJob?.cancel()
        syncJob = null
    }

    fun onSend(minMessages: Int = messageCount + 1) {
        intent.initialized = true
        cancelRequest()
        pendingTail = true
        tailFromSend = true
        pendingTailMinMessages = minMessages
        pendingNode = null
        intent.following = autoScrollEnabled
        resumeAfterViewer = null
        onLayoutChanged()
    }

    fun onInitialNode(nodeId: String) = onPreviewJump(nodeId)

    fun onInitialBottom() = onJumpToBottom()

    fun onPreviewJump(nodeId: String) {
        onBrowse()
        pendingNode = nodeId
        pendingNodeOffset = 0
        onLayoutChanged()
    }

    fun onJumpToBottom() {
        cancelRequest()
        pendingTail = true
        tailFromSend = false
        pendingTailMinMessages = 0
        pendingNode = null
        intent.following = autoScrollEnabled
        resumeAfterViewer = null
        onLayoutChanged()
    }

    fun onScrollTop() = onBrowse()

    fun onBrowse(towardTail: Boolean = false) {
        cancelRequest()
        userMovedTowardTail = towardTail
        userReachedTail = false
        userFling = false
        pendingTail = false
        pendingNode = null
        intent.following = false
        resumeAfterViewer = null
    }

    fun onGeneration(generating: Boolean) {
        if (this.generating && !generating) {
            cancelRequest()
            if (tailFromSend) pendingTail = false
            tailFromSend = false
        }
        this.generating = generating
        onLayoutChanged()
    }

    fun onUserScrollFinished(explicitUserScroll: Boolean = false) {
        if (state.isScrollInProgress || userFling) return
        if (userMovedTowardTail && (userReachedTail || explicitUserScroll) && !viewerOpen && isAtTailBoundary()) {
            intent.following = autoScrollEnabled
        }
        userMovedTowardTail = false
        userReachedTail = false
    }

    fun onViewer(open: Boolean) {
        if (viewerOpen == open) return
        viewerOpen = open
        if (open) {
            resumeAfterViewer = currentAnchor()
            viewerKeys = itemKeys
            cancelRequest()
        } else {
            val anchor = resumeAfterViewer
            if (!intent.following && anchor != null) {
                pendingNode = anchor.key.takeIf { it in itemKeys } ?: viewerKeys.withIndex()
                    .filter { it.value != null && it.value in itemKeys }
                    .minByOrNull { kotlin.math.abs(it.index - anchor.index) }?.value
                pendingNodeOffset = if (pendingNode == anchor.key) anchor.offset else 0
            }
            resumeAfterViewer = null
            viewerKeys = emptyList()
            onLayoutChanged()
        }
    }

    fun onAutoScroll(enabled: Boolean) {
        autoScrollEnabled = enabled
        if (!enabled) intent.following = false
        onLayoutChanged()
    }

    /** 列表结构、生成资格和设置一次发布；无实质变化时不重复排队帧回调。 */
    fun onState(keys: List<String?>, messageCount: Int, generating: Boolean, autoScroll: Boolean) {
        val structureChanged = itemKeys != keys || this.messageCount != messageCount
        val autoScrollChanged = autoScrollEnabled != autoScroll
        val generationChanged = this.generating != generating
        itemKeys = keys
        this.messageCount = messageCount
        autoScrollEnabled = autoScroll
        if (!autoScroll) intent.following = false
        if (generationChanged) {
            onGeneration(generating)
        } else if (structureChanged || autoScrollChanged) {
            onLayoutChanged()
        }
    }

    fun onSection(keys: List<String?>, messageCount: Int) {
        itemKeys = keys
        this.messageCount = messageCount
        onLayoutChanged()
    }

    private fun canFollow() = generating && autoScrollEnabled && intent.following && !viewerOpen

    /** 结束后只允许尚未完成的显式定位，不再排队跟随。 */
    fun onLayoutChanged() {
        if (viewerOpen || syncJob?.isActive == true || state.isScrollInProgress) return
        if (pendingNode == null && !pendingTail && !canFollow()) return
        val version = requestVersion
        syncJob = scope.launch {
            withFrameNanos { }
            if (version != requestVersion || viewerOpen || state.isScrollInProgress) return@launch
            val node = pendingNode
            if (node != null) {
                if (scrollToKey(node, pendingNodeOffset)) pendingNode = null
            } else if (pendingTail) {
                if (messageCount >= pendingTailMinMessages && scrollToKey(ScrollTailKey)) {
                    pendingTail = false
                }
            } else if (canFollow() && state.canScrollForward) {
                scrollToKey(ScrollTailKey)
            }
        }
    }

    private fun scrollToKey(key: String, offset: Int = 0): Boolean {
        val index = itemKeys.indexOf(key)
        if (index < 0 || index >= state.layoutInfo.totalItemsCount) return false
        state.requestScrollToItem(index, offset)
        return true
    }

    fun currentAnchor(): Anchor? {
        val index = state.firstVisibleItemIndex
        val key = itemKeys.getOrNull(index) ?: return null
        return Anchor(key, state.firstVisibleItemScrollOffset, index)
    }

    fun close() {
        cancelRequest()
        listenerJob.cancel()
    }

    companion object {
        const val ScrollTailKey = "ScrollBottomKey"
    }
}
