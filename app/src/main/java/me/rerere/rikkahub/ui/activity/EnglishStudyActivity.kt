package me.rerere.rikkahub.ui.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.ViewGroup
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.ChatService
import org.json.JSONArray
import org.json.JSONObject
import org.koin.android.ext.android.inject

private const val TAG = "EnglishStudyActivity"

class EnglishStudyActivity : ComponentActivity() {
    private val chatService by inject<ChatService>()
    private val settingsStore by inject<SettingsStore>()
    private var webView: WebView? = null
    private var bridge: EnglishBridge? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val view = WebView(this)
        webView = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            databaseEnabled = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
        }
        view.webViewClient = WebViewClient()
        val englishBridge = EnglishBridge(
            activity = this,
            webView = view,
            scope = lifecycleScope,
            chatService = chatService,
            settingsStore = settingsStore,
        )
        bridge = englishBridge
        view.addJavascriptInterface(englishBridge, "RikkaEnglish")
        view.setDownloadListener(EnglishDownloadListener(this))
        setContentView(view)
        view.loadUrl("file:///android_asset/english/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val view = webView
        if (view != null && view.canGoBack()) {
            view.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        bridge?.close()
        bridge = null
        webView?.let { view ->
            view.stopLoading()
            view.removeJavascriptInterface("RikkaEnglish")
            (view.parent as? ViewGroup)?.removeView(view)
            view.removeAllViews()
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }
}

class EnglishBridge(
    private val activity: Activity,
    private val webView: WebView,
    private val scope: CoroutineScope,
    private val chatService: ChatService,
    private val settingsStore: SettingsStore,
) {
    @Volatile
    private var conversationId: Uuid = Uuid.random()

    @Volatile
    private var inlineInitialized: Boolean = false

    @Volatile
    private var selectedAssistantId: Uuid? = null

    @Volatile
    private var selectedAssistantIndex: Int = 0

    @Volatile
    private var selectedModelId: Uuid? = null

    @Volatile
    private var reasoningEnabled: Boolean = true

    @Volatile
    private var pollJob: Job? = null

    init {
        chatService.addConversationReference(conversationId)
    }

    fun close() {
        pollJob?.cancel()
        pollJob = null
        chatService.removeConversationReference(conversationId)
    }

    private fun newInlineConversationId(): Uuid {
        pollJob?.cancel()
        pollJob = null
        chatService.removeConversationReference(conversationId)
        conversationId = Uuid.random()
        chatService.addConversationReference(conversationId)
        return conversationId
    }

    private fun resolveSelectedAssistant(settings: Settings): Pair<Int, Assistant> {
        selectedAssistantId?.let { targetId ->
            val index = settings.assistants.indexOfFirst { it.id == targetId }
            if (index >= 0) {
                selectedAssistantIndex = index
                return index to settings.assistants[index]
            }
        }
        val fallbackIndex = selectedAssistantIndex.takeIf { it in settings.assistants.indices } ?: 0
        val assistant = settings.assistants.getOrNull(fallbackIndex) ?: settings.getCurrentAssistant()
        selectedAssistantId = assistant.id
        return fallbackIndex to assistant
    }

    private fun normalizeFilename(filename: String?): String {
        val name = filename?.trim()?.takeIf { it.isNotEmpty() } ?: "rikkahub_english_vocab.json"
        return if (name.endsWith(".json", ignoreCase = true)) name else "$name.json"
    }

    private fun toast(text: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveToDownloads(json: String?, filename: String?) {
        val content = json ?: "{}"
        val safeName = normalizeFilename(filename)
        val bytes = content.toByteArray(StandardCharsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/RikkaHub English")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = activity.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore insert returned null")
            resolver.openOutputStream(uri)?.use { output ->
                output.write(bytes)
            } ?: throw IOException("openOutputStream returned null")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            toast("已保存到系统下载/RikkaHub English")
        } else {
            val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.cacheDir
            val file = File(dir, safeName)
            FileOutputStream(file).use { output ->
                output.write(bytes)
            }
            toast("已保存到应用下载目录：${file.absolutePath}")
        }
    }

    fun emitAI(requestId: Int, text: String?, done: Boolean, error: String?) {
        val script = "window.rikkaEnglishAIUpdate&&window.rikkaEnglishAIUpdate(" +
            requestId + "," +
            JSONObject.quote(text ?: "") + "," +
            done + "," +
            JSONObject.quote(error ?: "") +
            ");"
        activity.runOnUiThread {
            webView.evaluateJavascript(script, null)
        }
    }

    @JavascriptInterface
    fun getAIConfig(): String {
        return runCatching {
            val settings = settingsStore.settingsFlow.value
            val (resolvedIndex, _) = resolveSelectedAssistant(settings)
            val assistants = JSONArray()
            settings.assistants.forEachIndexed { index, assistant ->
                assistants.put(
                    JSONObject()
                        .put("index", index)
                        .put("id", assistant.id.toString())
                        .put("name", assistant.name.ifBlank { "助手 ${index + 1}" })
                        .put("selected", index == resolvedIndex)
                )
            }

            val models = JSONArray()
            settings.providers.forEach { provider ->
                provider.models.forEach { model ->
                    models.put(
                        JSONObject()
                            .put("id", model.id.toString())
                            .put("name", model.displayName.ifBlank { model.modelId })
                            .put("modelId", model.modelId)
                    )
                }
            }

            JSONObject()
                .put("assistants", assistants)
                .put("models", models)
                .put("selectedAssistantIndex", resolvedIndex)
                .put("selectedModelId", selectedModelId?.toString().orEmpty())
                .put("reasoningEnabled", reasoningEnabled)
                .toString()
        }.onFailure {
            Log.w(TAG, "getAIConfig failed", it)
        }.getOrElse {
            "{}"
        }
    }

    @JavascriptInterface
    fun setAIConfig(assistantIndex: String?, modelId: String?, reasoningEnabled: Boolean) {
        val settings = settingsStore.settingsFlow.value
        assistantIndex?.trim()?.toIntOrNull()?.takeIf { it in settings.assistants.indices }?.let { index ->
            selectedAssistantIndex = index
            selectedAssistantId = settings.assistants[index].id
        }
        selectedModelId = modelId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { Uuid.parseOrNull(it) }
        this.reasoningEnabled = reasoningEnabled

        val (_, assistant) = resolveSelectedAssistant(settings)
        chatService.configureEnglishSession(
            conversationId = conversationId,
            assistantId = assistant.id,
            modelId = selectedModelId,
            reasoningEnabled = this.reasoningEnabled,
        )
    }

    @JavascriptInterface
    fun resetInlineAI() {
        newInlineConversationId()
        inlineInitialized = false
        toast("已重置页面内 AI 会话")
    }

    @JavascriptInterface
    fun sendInlineAI(prompt: String?, requestId: Int) {
        val text = prompt?.trim().orEmpty()
        if (text.isBlank()) {
            toast("没有可发送内容")
            return
        }

        runCatching {
            val settings = settingsStore.settingsFlow.value
            val (_, assistant) = resolveSelectedAssistant(settings)
            val id = conversationId

            if (!inlineInitialized) {
                chatService.replaceConversationState(
                    id,
                    Conversation.ofId(id = id, assistantId = assistant.id),
                )
                inlineInitialized = true
            }
            chatService.configureEnglishSession(
                conversationId = id,
                assistantId = assistant.id,
                modelId = selectedModelId,
                reasoningEnabled = reasoningEnabled,
            )
            pollJob?.cancel()
            chatService.sendMessage(
                conversationId = id,
                content = listOf(UIMessagePart.Text(text)),
                answer = true,
            )
            pollJob = scope.launch(Dispatchers.Default) {
                pollInlineAiResponse(id, requestId)
            }
            toast("已发送到页面内 AI")
        }.onFailure { error ->
            Log.e(TAG, "sendInlineAI failed", error)
            emitAI(requestId, "", true, "页面内 AI 启动失败：$error")
            toast("页面内 AI 启动失败")
        }
    }

    private suspend fun pollInlineAiResponse(targetConversationId: Uuid, requestId: Int) {
        var lastText = ""
        // 给 sendMessage 挂载生成 Job 预留短暂窗口，避免第 0 帧误判已完成
        delay(120L)
        repeat(600) {
            try {
                val conversation = chatService.getConversationFlow(targetConversationId).value
                val text = conversation.currentMessages
                    .asReversed()
                    .firstOrNull { it.role == MessageRole.ASSISTANT }
                    ?.toText()
                    .orEmpty()
                if (text != lastText) {
                    lastText = text
                    emitAI(requestId, lastText, false, null)
                }
                if (!chatService.isGenerating(targetConversationId)) {
                    emitAI(requestId, lastText, true, null)
                    return
                }
                delay(350L)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "pollInlineAiResponse failed", error)
                emitAI(requestId, "", true, error.toString())
                return
            }
        }
        emitAI(requestId, lastText, true, "页面内 AI 等待超时，可稍后重试或发送到主程序")
    }

    @JavascriptInterface
    fun sendToAI(prompt: String?) {
        val text = prompt?.trim().orEmpty()
        if (text.isBlank()) {
            toast("没有可发送内容")
            return
        }
        runCatching {
            val intent = Intent(activity, RouteActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            activity.runOnUiThread {
                activity.startActivity(intent)
            }
            toast("已发送到 RikkaHub")
        }.onFailure {
            toast("发送失败，请复制提示词后手动粘贴")
        }
    }

    @JavascriptInterface
    fun saveVocab(json: String?, filename: String?) {
        runCatching {
            saveToDownloads(json, filename)
        }.onFailure {
            Log.w(TAG, "saveVocab failed, falling back to shareVocab", it)
            toast("保存失败，正在打开分享")
            shareVocab(json, filename)
        }
    }

    @JavascriptInterface
    fun shareVocab(json: String?, filename: String?) {
        runCatching {
            val file = File(activity.cacheDir, normalizeFilename(filename))
            FileOutputStream(file).use { output ->
                output.write((json ?: "{}").toByteArray(StandardCharsets.UTF_8))
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.runOnUiThread {
                activity.startActivity(Intent.createChooser(intent, "分享生词本 JSON"))
            }
            toast("已生成 JSON 文件，可保存或分享")
        }.onFailure {
            Log.e(TAG, "shareVocab failed", it)
            toast("分享失败")
        }
    }
}

private class EnglishDownloadListener(
    private val activity: Activity,
) : DownloadListener {
    override fun onDownloadStart(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?,
        contentLength: Long,
    ) {
        if (url.isNullOrBlank()) return
        if (url.startsWith("data:application/json")) {
            Toast.makeText(activity, "请使用页面内“保存 JSON / 分享 JSON”按钮导出生词本", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Log.w(TAG, "onDownloadStart failed for $url", it)
        }
    }
}
