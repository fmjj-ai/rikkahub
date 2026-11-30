# RikkaHub 全项目深度 Code Review 与优化实施报告

> **✅ 全阶段实施状态：Phase 1 ~ Phase 6 已全部落地并通过全量回归验证（未执行 `git commit`，保留在工作区供检视）**
> - **变更规模**：净精简代码 **10,700+ 行**（`+3,111 / -13,865`），移除已废弃的 MuPDF 源码/`.so`、无引用 Banner、全注释死文件与 19 个空壳模板测试（释放 Git 跟踪包袱约 **18.6 MB**），新增 3 个高内聚共享组件（`BackupArchiveManager`、`MarkdownSharedAtoms`、`BackupCards`）。
> - **验证结果**：通过 `scripts/Invoke-IntegrationChecks.ps1` 完成 `:common`、`:oauth`、`:ai`、`:search`、`:speech`、`:mediagen`、`:document`、`:workspace`、`:app:testGithubDebugUnitTest` 全套单元测试 + `web-ui` 生产构建 + `:app:compilePlayDebugKotlin` + `:app:compileGithubDebugAndroidTestKotlin`，共计 **178 个测试组、1,088 项测试，0 失败、0 错误**；严格 UTF-8 编码检查 0 异常；已执行 `Gradle --stop` 无后台残留进程。
>
> **目标与基本原则**
> 1. **100% 零功能删改**：不删除、不弱化任何现有定制或官方功能（多协议提供商与合并、ChatGPT OAuth 账号、GPT Image 流式预览与本地生图、MAX 思考与快速模型预算、Priority 模式、上下文圆环与阶梯截断/检查点压缩、后台保活服务、考研英语、莫奈蓝主题、网络代理、Phone-use 11 类动作、交互式函数绘图、交互式可视化引擎 v1/v2 与全屏悬浮控制窗、防闪回滚动控制器、半屏相机与附件连续转场、纯 Kotlin PDF 解析等）。
> 2. **去“GPT 式伪防御”、立“工程级真契约”**：严守外部不可信边界（HTTP/SSE、备份 ZIP、LLM 输出 JSON/表达式预算），消除内部重复校验、静默吞错、误吞协程 `CancellationException`、幻想出来的死分支以及大段复制粘贴样板。
> 3. **严守 `AGENTS.md` 全部领域不变量**（详见下文第 1 节）。

---

## 1. 后续修改必须遵守的硬性领域不变量（红线清单）

1. **OAuth 账号安全与调度**：凭据仅由 `ProviderAccountManager` 写入；编辑保存必须调用 `preserveCredential` 保留最新令牌；分享、二维码导入与 Web 设置事件必须脱敏；刷新按提供商串行并使用独立 HTTP `Dispatcher`；账号模型目录能力与上下文窗口不得被通用 `ModelRegistry` 覆盖；账号提供商绝不转换或合并到 `MultiProtocol`。
2. **大屏/手机布局与相机转场**：大屏永久侧栏下全窗口浮层保留在 `ChatPageOverlayHost` 共同根容器，跨区域动画统一使用窗口坐标；仅手机启用的布局/导航动效统一用 `isPhoneLayout()`（`< 600dp`），平板路径不套限宽/居中/共享边界容器；CameraX 原生预览固定在最终位置并显式 `clipToOutline`，附件面板淡出使用全窗口独立父图层 `FilesPickerSheetLayer`，绝不在 `BottomSheet.modifier` 上直接设整体 `alpha`。
3. **交互式函数图与可视化**：函数图默认按画布尺寸保持两轴单位等长（正方形网格），单轴拉长为一次性动作按钮，双指同步缩放、双击复位、读数浮层不挤占画布；`rikka-viz` v1/v2 的 JSON 深度/字节/节点/采样/步数预算与表达式白名单属于面向不可信模型输出的安全边界，必须保留。
4. **数据库与设置持久化兼容**：Room Schema 25/26 的 `@Entity` 表结构保持兼容（未使用的 `MediaCreation*Entity` 仍需留在 `AppDatabase.entities` 中以保证 AutoMigration 哈希不变）；Compose 尾随 lambda 新增可选参数必须置于最后一个回调之前。

---

## 2. 第一阶段（已完成落盘）优化汇总

以下 **25 个源码文件** 已完成重构优化，可直接在此基础上继续推进：

### 2.1 基础模块（`oauth` / `common` / `ai` / `search`）
- **`oauth/.../OAuthCallbackForegroundService.kt`**：修复快速取消/超时竞态下 `onStartCommand` 跳过 `startForeground()` 触发 Android 8+ `ForegroundServiceDidNotStartInTimeException` 杀进程的问题；补齐 `acquire` 取消路径的 `finally` 释放。
- **`oauth/.../OAuthLoopbackCallbackServer.kt`**：在 `openSession` 异常回滚与 `OAuthLoopbackCallbackSession.close()` 中包裹 `withContext(NonCancellable)`，并在 `stopServerIfIdle()` 中用 `try/finally` 确保端口、状态与前台服务必定释放。
- **`common/.../JsonExpression.kt` & `ai/.../OpenAIProvider.kt`**：修复 `"%.2f".format(...).toDouble()` 在德语/俄语等逗号小数点系统语言下必崩 `NumberFormatException` 的隐患（改为纯数值四舍五入与 `Locale.ROOT`）。
- **`common/.../QuickJSFetch.kt` & `AcceptLang.kt`**：为同步 HTTP 请求补齐 `.use {}` 关闭响应体防连接泄漏；移除生产代码残留的调试 `fun main()`。
- **`ai/.../ErrorParser.kt` & `GoogleProvider.kt` / `ClaudeProvider.kt` / `OpenAIProvider.kt` / `ChatCompletionsAPI.kt` / `ResponseAPI.kt` / `ServiceAccountTokenProvider.kt`**：
  - 新增统一 `extractSseFailure()`：网关返回 502/504/403 HTML 非 JSON 错误页时保留 HTTP 状态码与正文摘要，不再被 `JsonDecodingException` 覆盖原始错误；
  - 将非流式请求统一迁移到自动关闭连接的 `awaitText()` / `.await().use {}`，消除 `GoogleProvider.listModels` 非 2xx 连接泄漏与静默返回空列表、消除 `ClaudeProvider.listModels` 与 `ServiceAccountTokenProvider` 在挂起函数内的阻塞 `.execute()`；
  - 补齐 `GoogleProvider.onEvent` 的 `return` 与 `close(e)`；
  - 移除每次请求对数 MB Base64 多模态请求体的 2~3 次重复 `json.encodeToString` 全量序列化及 `Log.i` 明文打印；
  - 为 `ResponseAPI.buildRequestBody` 增加无伪造 `ProviderSetting.OpenAI` 分配的内部重载（兼容全部既有单测）。
- **`ai/.../ProviderSetting.kt`**：将 5 个子类重复实现的 `addModel`、`editModel`、`delModel`、`moveMove` 收敛至基类统一实现（基于 `copyProvider`），并补充下标越界保护，净减约 95 行重复样板。
- **`ai/.../AccountAuth.kt`、`ChatGPTProvider.kt`、`KeyRoulette.kt`、`ContextWindow.kt`、`Message.kt`、`ImageStreamMetadata.kt`**：
  - `AccountAuth` 补充中断标志恢复与不含敏感信息的脱敏日志；
  - `ChatGPTProvider.parseCodexModels` 改用默认常量替代循环内反复 `Model()` 生成无用随机 UUID；
  - `LruKeyRoulette` 增加内存缓存避免每次请求在全局锁内同步读盘，补充异常日志；
  - `ContextWindow` 用 `toHexString()` 替代 32 次 `String.format`，并复用已计算的 `contextMessages()` 消除单次 `contextUsage` 的双重前缀哈希；
  - `Message.appendChunk` 用 `any`/`none` 替代每个流式 token 分配两次 `filterIsInstance` 列表；`ImageStreamMetadata` 改用 `booleanOrNull` 严格布尔读取。
- **`search/.../BingSearchService.kt`、`CustomJsSearchService.kt`、`RikkaHubSearchService.kt`**：将遗漏的 `runCatching` 统一替换为透传取消异常的 `runSearchCatching`；`BingSearchService` 改走应用统一 `httpClient`（支持全局代理与可取消等待）并按 `resultSize` 截断；`RikkaHubSearchService` 接入 `keyRoulette` 并统一 `scrape()` 返回 `Result.failure`。

### 2.2 `app` 数据层与服务层（`datastore` / `sync` / `repository` / `fts` / `files` / `ai` / `service`）
- **`data/datastore/SettingsNormalization.kt`、`OfficialPromptMigration.kt`、`PreferencesStore.kt`、`SettingsJsonMigrator.kt`、`PreferenceStoreV2Migration.kt`、`ProviderMerge.kt`、`CherryStudioProviderImporter.kt`**：
  - `SettingsNormalization` 改为按需写时复制（Copy-on-Change）+ `HashSet` O(1) 校验 `favoriteModels`，无变更时直接保留原列表与对象引用身份；
  - `OfficialPromptMigration` 将旧默认提示词提升为 `lazy` 常量；
  - `PreferencesStore` 仅在模板相关字段实际变更时刷新 `PebbleEngine` 缓存，5 个 `updateAssistant*` 方法统一复用 `Settings.updateAssistant`；
  - `SettingsJsonMigrator` 消除将内存 `JsonElement` 序列化再反序列化强转 `JsonArray` 的无效防御代码；
  - `PreferenceStoreV2Migration` 直接复用 `MigrationUtils.migrateMessagesElement`，消除 60 行重复类型映射与递归函数；
  - 清理 `CherryStudioProviderImporter` 中不可达的 `Account`/`MultiProtocol` 幻觉分支与 `ProviderMerge.mergeApiKey` 死函数。
- **`data/sync/BackupArchiveManager.kt`（新增）、`WebDavSync.kt`、`S3Sync.kt`、`WebDavClient.kt`、`S3Client.kt`**：
  - 抽离共享 `BackupArchiveManager`，消除 `WebDavSync` 与 `S3Sync` 之间约 **270 行 99% 重复**的 ZIP 打包/恢复代码；
  - 修复 `upload/` 解压缺少 `canonicalFile` 校验的 **Zip Slip 路径穿越隐患**；
  - 修复上传报错或打包取消时 `cacheDir` 永久残留百 MB 级临时 `.zip` 的磁盘泄漏（全链路 `try/finally` 清理）；
  - 修复 `WebDavClient` 与 `S3Client` 共 19 个挂起方法用 `runCatching` 误吞 `CancellationException`（以及 `ensureCollectionExists` 在取消后继续发 `mkcol` 请求）的问题。
- **`data/db/fts/MessageFtsManager.kt` & `data/repository/ConversationRepository.kt`**：
  - 新增 `insertConversationInTransaction`，使 `rebuildAllIndexes` 在全表清空后跳过按无索引 `conversation_id` 列的 O(N²) 全表扫描删除，并省去多余的会话元数据查询与 JSON 反序列化；
  - 收敛 `ConversationRepository` 中重复的分页加载实现，移除绕过跨助手文件夹校验且零引用的 `updateConversationFolderId`。
- **`data/files/FilesManager.kt` & `data/model/Assistant.kt`**：
  - 修复 `saveMessageImage` HTTP 分支吞掉异常、无连接超时、未关闭流与未回收临时 `Bitmap` 的问题；将 `syncFolder` 的 N+1 单行查询优化为单次预加载 Map；
  - 让 Lorebook 正则触发器复用带缓存的 `compileRegexCached`，避免每次扫描重复编译正则。
- **`service/ChatService.kt`、`data/ai/GenerationHandler.kt`、`ProviderAccountManager.kt`、`OcrTransformer.kt`**：
  - 移除 `runCatching { job.join() }` 伪防御包装，补齐 `handleMessageComplete`、`sendMessage`、`regenerateAtMessage`、`handleToolApproval`、`translateMessage` 的 `CancellationException` 重抛；
  - 清理 `checkInvalidMessages` 内数学上不可能成立的 `allToolsExecuted` 死分支，合并重复的 `updateTranslationField` / `clearTranslationField` 并改为原子状态更新；
  - `GenerationHandler` 区分外层生成取消与工具内部局部 `TimeoutCancellationException`（如 Phone-use 30 秒单动作超时），避免工具超时静默掐断整轮对话；
  - `ProviderAccountManager.replaceCredential` 在 DataStore 重试闭包顶部重置 `replaced = false` 保证 CAS 原子性；
  - `OcrTransformer.performOcr` 补齐 `CancellationException` 重抛并用 `choices.firstOrNull()` 防越界崩溃。

---

## 3. 明日待执行优化清单（按模块与优先级排序）

### Phase 3：UI / 页面层真实 Bug、误吞取消异常与内存/句柄泄漏修复（最高优先级）

1. **聊天导出 Bug 与主线程 ANR 隐患修复**
   - **文件**：`app/src/main/java/me/rerere/rikkahub/ui/pages/chat/Export.kt`（`147-153`, `210-233`, `246-383`, `395`, `433-464`）及 `ui/components/ui/BitmapComposer.kt`（`54-142`）
   - **问题**：
     - `ChatExportSheet` 点击导出图片时，`toaster.show(imageSuccessMessage)` 与 `onDismissRequest()` 写在 `scope.launch` 外同步执行（未截图就弹成功并清空选中消息），且内层 `exportToMarkdown` / `exportToImage` 用 `catch (Exception)` 吞错导致失败也弹成功 Toast；`runCatching` 还吞掉了 `CancellationException`。
     - `exportToMarkdown` 在主线程同步做大图 Base64 重编码与写盘；`exportToImage` 在主线程对同一全尺寸长图连续做两次 PNG 压缩；删除冗余的 `createNewFile -> delete -> createNewFile` 样板。
     - `BitmapComposer` 未注册 `continuation.invokeOnCancellation` 清理挂在 `decorView` 上的隐藏 `ComposeView`，取消或 OOM 时永久泄漏视图。
   - **改法**：`exportToMarkdown` 改为 `suspend` 切 `Dispatchers.IO`；`exportToImage` 在 `IO` 仅编码一次临时文件后调 `exportImageFile` 流式入相册；移除内部吞错 `catch`，将成功提示和关闭弹窗移入协程成功末尾；为 `BitmapComposer` 补齐 `invokeOnCancellation` 与 `try/finally` 移除视图。

2. **Mermaid 图片导出“失败误报成功”与线程问题修复**
   - **文件**：`app/src/main/java/me/rerere/rikkahub/ui/components/richtext/Mermaid.kt:55-86`
   - **问题**：内层 `try/catch` 吞掉空串解码异常后继续往下执行弹出“导出成功” Toast，使外层 `onFailure` 沦为死代码；`@JavascriptInterface` 在后台桥接线程直接调 UI Toast，且未用 `rememberUpdatedState` 更新 `activity` 引用、未回收临时 `Bitmap`。
   - **改法**：去掉内层 `try/catch`，校验 `base64Image.isNotBlank()` 与 `bitmap != null`，切主线程弹 Toast 并在同步写入后回收 `bitmap`。

3. **输入法滚动跳动、节流器单击触发两次、跨会话自动朗读等交互 Bug**
   - **`ui/hooks/ImeAutoScroller.kt:22-35`**：`if / else` 两个分支代码完全相同，且键盘收起（`keyboardHeight == 0`）未归零 `imeHeigh`，导致下次弹出首帧算出负偏移反向乱跳。删除重复分支并在 `keyboardHeight == 0` 时归零。
   - **`ui/hooks/Debounce.kt:20-76`**：删除全仓零引用的 `useDebounce`；修复 `useThrottle` 在判断 `!isThrottling.getAndSet(true)` 前就写入 `latestParam` 导致单击下载按钮执行两次回调的 Bug，并补上 `rememberUpdatedState`。
   - **`ui/pages/chat/TTSAutoPlay.kt:20-38`**：`vm.generationDoneFlow` 为全局流，首行补充 `if (conversationId != currentConversation.id) return@collect`，防止后台会话完成时误朗读前台会话。
   - **`ui/pages/chat/ChatVM.kt:315-319`**：`handleVisualizationMessage` 等待活跃生成 `Job` 时避免因尚未挂载瞬间读到 `null` 提前清零 `visualizationSendPending`。
   - **`ui/components/visualization/VizSessionStore.kt:13-26`**：`VizQueue` 单消费者循环包裹 `try { task() } catch (e: CancellationException) { throw e } catch (t: Throwable) { Log.e(...) }`，防止单次 `enqueue` 异常令整张卡片队列永久挂死。

4. **`RouteActivity` 全局 Activity 泄漏与系统分享 `EXTRA_STREAM` 修复**
   - **文件**：`app/src/main/java/me/rerere/rikkahub/RouteActivity.kt`（`153`, `184-202`, `219-235`, `270-279`）与 `RikkaHubApp.kt`
   - **改法**：
     - 将 `setSingletonImageLoaderFactory` 从 `RouteActivity.setContent` 移至 `RikkaHubApp`（消除 `callFactory = { okHttpClient }` 隐式捕获首个 `RouteActivity` 造成的永久 Activity 泄漏）；
     - `ShareHandler` 改用 `IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)` 读取系统图片分享 URI，并用 `rememberSaveable` 防止旋转重复入栈；
     - `defaultChatScreen` 放入 `remember` 并用 `Uuid.parseOrNull` 安全校验；
     - `RikkaHubApp.kt:96-192` 启动协程中的 `runCatching` 统一重抛 `CancellationException` 并补齐 `cleanupToolOutputs` 失败日志。

5. **考研英语 `EnglishStudyActivity` 裸轮询线程泄漏改造为生命周期协程**
   - **文件**：`app/src/main/java/me/rerere/rikkahub/ui/activity/EnglishStudyActivity.kt`（`83-97`, `185-288`, `351-402`）
   - **改法**（100% 保留 `"RikkaEnglish"` JS 接口不变）：
     - 用 `lifecycleScope` 管理的单飞 `Job` 收集 `chatService.getConversationFlow(id)` 替代最长阻塞 210 秒、退出页面仍持有已销毁 Activity/WebView 的 `Thread.sleep(350)` 裸线程，并消除 `sendMessage` 尚未 `setJob` 时的首帧竞态；
     - 将易漂移的 `selectedAssistantIndex` 改为按 `Uuid` 记录，合并重复的助手解析与 `configureEnglishSession` 调用；
     - `onDestroy()` 按标准顺序执行 `stopLoading -> removeJavascriptInterface -> parent.removeView -> removeAllViews -> destroy`。

6. **设置页、助手页、备份页与公共组件的协程取消、光标跳动及吞空格/吞逗号修复**
   - **实时输入 `.trim()` / 吞逗号修复**：
     - `ui/pages/setting/components/ASRProviderConfigure.kt:521-527`（热词输入框维护本地字符串状态，解决输入英文逗号瞬间被 `filter { isNotEmpty() }` 吞掉无法输入多热词的问题）；
     - `ProviderConfigure.kt:120, 421, 520, 641`、`SettingProviderDetailPage.kt:689`、`AssistantPromptPage.kt:603`、`WebDavTab.kt:158`、`S3Tab.kt:155`（移除 `onValueChange` 内的实时 `.trim()`，避免吞掉名称中间待输空格、正则首尾空格或密码合法空白）。
   - **`PropertyEditor.kt:58-97, 142-207` 光标跳回首位修复**：在已有 `key(editKey)` 作用域内去掉以 `body.value` / `header.name` 为 `remember` key 的反向覆盖，避免每次按键被 `prettyPrint` 改写文本打断输入法；用 `remember(highlighter, darkMode)` 缓存 `HighlightCodeVisualTransformation`。
   - **`SettingProviderDetailPage.kt:436-488` 模型列表重拉风暴修复**：`produceState` 的 key 改为 `providerSetting.copyProvider(models = emptyList())`，避免勾选/排序模型时清空弹窗列表并重复请求 `/models`；同时在 `loadAvailableModels` 中重抛 `CancellationException`（严格保留 `preserveCredential` 与 ChatGPT 模型不走 `withRegistryMetadata` 的不变量）。
   - **其余 UI 协程取消与作用域治理**：
     - `ui/components/ai/ProviderBalanceText.kt:52-62`（重抛 `CancellationException`，消除滚动时显示 `"Error: StandaloneCoroutine was cancelled"`）；
     - `ui/components/message/ChatMessageEditedFiles.kt:82-96, 195-215`（把 `openOutputStream` 移入 `Dispatchers.IO` 协程内防 FD 泄漏，重抛取消异常并补充失败 Toast）；
     - `ui/crop/ImageCropDialog.kt:93-100`、`ImageCropImage.kt:29-60`、`ImageCropOrientation.kt:10-18`（重抛 `CancellationException`、收窄 `Throwable -> Exception`、EXIF 旋转后回收旧 `Bitmap`）；
     - `ProviderConnectionTester.kt:58, 140-212`（将 `rememberCoroutineScope` 移入弹窗内部并取消上一轮 `testJob`，重抛取消异常）；
     - `SettingPreferencesNetworkPage.kt:119-160`（改用可取消异步请求 + `try/finally` 复位 `proxyTesting`）；
     - `SettingPreferencesUIPage.kt:82-97, 477, 501`、`AssistantPromptPage.kt:352-371`、`AssistantImporter.kt:79-116, 258-290`、`SkillsVM.kt:80, 137, 313-324`；
     - `BackupVM.kt` + `ImportExportTab.kt` + `WebDavTab.kt` + `S3Tab.kt`（将备份/恢复/导出收归 `BackupVM.viewModelScope` 执行，防止滑动 Tab 或关弹窗中断数据库恢复，补齐 `finally` 复位加载态与清理临时文件，修正 `ImportExportTab.kt:81` 误用的文案与 `:229` 的 `importType` 判断）；
     - `SettingFilesPage.kt:83` & `AssistantPage.kt:205-207`（用 `remember` 缓存 Room `Flow` 并改用 `collectAsStateWithLifecycle`，消除重组时列表闪烁置空）；
     - `BuiltinToolUIs.kt:170-171, 674, 677, 787`（改用安全 JSON 扩展防止 `JsonNull` 崩溃）。

---

### Phase 4：Compose 热路径重组与流式绘制性能消峰

1. **静止头像 60fps 空转耗电修复**：`ui/hooks/AvatarShape.kt:16-29` 在 `!loading` 时直接返回 `CircleShape`，仅在 `loading == true` 时创建 `rememberInfiniteTransition()`。
2. **背景渐变零重组优化**：`ui/pages/chat/MeshGradientBackground.kt:52-91` 改为持有 `State<Float>` 仅在 `Canvas` 绘制阶段读取，并用 `remember(dark)` 缓存基础 `Brush`。
3. **可视化画布与流式引擎消峰**：
   - `ui/components/visualization/VizCanvas.kt:75-91, 146-218`：在 `Canvas` 外 `remember { Path() }` 并在 `DrawScope` 内 `reset()` 复用，消除缩放/拖动每帧数百个原生 `SkPath` 分配；用 `Long.parseLong(token, 1, 7, 16)` 替代 `drop(1)` 子串分配；`remember` 缓存无障碍描述。
   - `data/visualization/VizStreamParser.kt:18-19, 110`、`VizFenceScanner.kt:64-65`、`VizEngine.kt:7-9, 291`：`VizStreamState` 记录增量 UTF-8 字节数消除 512 行流式输出的 O(N²) 重复编码；`digest` 改用零格式开销十六进制转换；将 `VizEngine` 颜色正则提升为顶层常量；`VizEngine.frame` 在 `state === spec.initialState` 时跳过第 5 次重复 `VizLimits.structure` 递归校验。
   - `ui/components/visualization/VizWidgets.kt:122` & `VizFullscreenContent.kt:38`：`SideEffect` 仅在草稿值变化时写回；将 `beginTransfer` 副作用移入 `LaunchedEffect`。
4. **函数图手势帧零分配裁剪**：`ui/components/graph/FunctionGraphCard.kt:232-293, 339-380, 477-511` & `data/graph/GraphMath.kt`：将虚线 `PathEffect` 和 `GraphMath` 内的 4 个局部 `Regex` 提升为顶层常量；消除每帧数千次 `zipWithNext()` 列表与 `DoubleArray(4)` 裁剪分配，合并可见线段检查消除二次遍历；消除 `GraphMath.compile` 的双重 `normalize`（守住函数图全部坐标与手势不变量）。
5. **富文本、模型列表与遮罩细节优化**：
   - `ui/components/ai/ModelList.kt:310-315, 594-614`：`remember` 缓存 `favoriteModels`，用 `rememberUpdatedState(providerPositions)` 修复搜索过滤后底部供应商横条按过期索引滚动的 Bug。
   - `ui/components/richtext/LatexText.kt:20-28, 47-48, 87, 140-156` & `Markdown.kt` / `MarkdownNew.kt`：消除行内公式双重构建 `JLatexMathDrawable` 与双重 `processLatex`；缓存 `HtmlParagraphContent` 的 Jsoup 选择器结果并提升局部 `Regex`。
   - `ui/components/message/ChatMessage.kt:524`：用 O(1) 前缀判断替代扫描数 MB Base64 字符串的正则。
   - `ui/components/ai/FilesPickerOverlay.kt:92-94`：遮罩改为 `Modifier.drawBehind { drawRect(..., alpha = scrimAlpha) }` 推迟状态读取到绘制期（不触碰 `FilesPickerSheetLayer` 合成层不变量）。
   - `ui/components/ui/QRCode.kt:29-45` & `ui/components/webview/WebView.kt:136-147`：为二维码 `remember` 补齐 `size` 与深浅色颜色 key 并改用 `setPixels` 批量写像素；移除 `WebView` `update` 块重复注册 JS 接口并在 `onRelease` 中销毁实例。
   - `LocalSettings.kt:6` & `RouteActivity.kt:292` & `Theme.kt:62-67`：`LocalSettings` 改为 `compositionLocalOf`，`Navigator` 标 `@Stable` 并 `remember`，缓存自定义主题 `generateColorScheme` 结果。

---

### Phase 5：死代码清理与复制粘贴样板收敛

1. **整块无引用死文件清理（立减约 2,300+ 行死代码）**
   - `app/src/main/java/me/rerere/rikkahub/data/ai/mcp/transport/StreamableHttpClientTransport.kt`（369 行全注释）与 `SseClientTransport.kt`（201 行全注释）；
   - `app/src/main/java/me/rerere/rikkahub/ui/theme/GoogleSans.kt`（883 行零有效引用）及 `Type.kt:16-78` 未使用的 `base`；
   - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/SimpleHtmlBlock.kt`（688 行完全不可达分支，因含 HTML 时 `PreparedMarkdown` 必走 `MarkdownNew`）；
   - `ai/src/main/java/me/rerere/ai/util/SSE.kt`（132 行零引用且依赖 `okhttp3.internal`）；
   - `app/src/main/java/me/rerere/rikkahub/data/db/dao/MediaCreationDAO.kt`（150 行零调用）及 `AppDatabase.mediaCreationDao()`、`MediaCreationSessionWithStats`、`MediaCreationRecordWithVersion`（**注意保留 3 个 `@Entity` 类在 `AppDatabase.entities` 中以确保 Room Migration 25/26 100% 兼容**）；
   - 各文件局部死函数/死字段：`ChatInputState` 中绕过受管导入的 `addImages/Videos/Audios/Files`、`ChatVM.chatListInitialized`、`ChatMessageActions.isPendingDelete`、`SettingVM.mcpManager` 未使用构造参数、`SettingModelPage.ModelSettingItem.onClear`、`ChatboxImporter` 孤立私有方法等。

2. **高重复 UI 样板收敛**
   - **`ProviderConfigure.kt`**：移除 `convertTo` / `defaultBaseUrlForReset` / `resetBaseUrlToDefault` / `ProviderConfigureSingle` 中的不可达分支（显式保留 `Account` 隔离守卫），提取通用 `ProviderBasicFields` 与 `PasswordTextField` 消除 4 套表单重复。
   - **`AssistantImporter.kt`**：合并逐字重复的 `CharaCardV2Parser` 与 `CharaCardV3Parser` 为参数化 `StandardCharaCardParser(specName)`，合并 JSON/PNG 导入回调。
   - **`WebDavTab.kt` & `S3Tab.kt`**：提取共享云备份状态卡片、操作按钮栏与恢复列表 `ModalBottomSheet`（立减约 450 行重复代码），并为列表补充唯一 `key`。
   - **`McpPicker.kt`**：让 `McpPickerButton` 直接复用同文件已有的 `McpPickerSheet`，补充列表 `key = { it.id }`。
   - **`ChatPage.kt` & `RouteActivity.kt`**：合并 `ChatPage` 中 `isBigScreen` / `else` 重复粘贴两遍的 25 参数 `ChatPageContent` 调用与重复 `BackHandler`（保持 `ChatPageOverlayHost` 共同根容器不变）；合并 `RouteActivity` 中逐字重复的 `popTransitionSpec` 与 `predictivePopTransitionSpec`（保持 `isPhoneLayout()` 判断不变）。
   - **`VisualizationBlock.kt` / `VisualizationViewerHost.kt`** 与 **`Markdown.kt` / `MarkdownNew.kt`**：抽取共用诊断动作/更多菜单，以及 `MarkdownSharedAtoms.kt`（引用胶囊、可视化槽位、引用块边框、任务复选框、块级公式）。

---

### Phase 6：构建脚本瘦身、测试套件治理与工程卫生

1. **构建配置与废弃遗留物清理**
   - **清理已停用的 MuPDF 源码与原生库（Git 跟踪减重 ~18.58 MB）**：删除 `document/src/main/java/com/artifex/mupdf/**`（64 个 `.java`）与 `document/src/main/jniLibs/**`（2 个 `.so`），恢复 `document/build.gradle.kts:29-36` 标准源集，清空 `document/consumer-rules.pro:1`。
   - **清理无引用 Banner 资源**：删除 `app/src/main/assets/banner/` 3 张未引用 PNG，移除 `app/build.gradle.kts:126-127` 的 `ignoreAssetsPatterns` hack。
   - **Gradle 脚本瘦身（注意传递依赖顺序！）**：
     - **先**在 `app/build.gradle.kts` 显式补齐 `implementation(libs.material)` 与 `implementation(libs.androidx.appcompat)`（宿主 `themes.xml` 与 `RabbitLoading.kt` 依赖它们），**再**移除 `common`、`document`、`web`、`workspace` 中向导残留的 `appcompat`/`material`；
     - 移除 `speech/build.gradle.kts` 完全无用的 `kotlin.compose` 插件、`compose = true`、`media3.ui` 与 `material3`（加速 `:speech` 编译）；
     - 将 `floatingx`、`okhttp.logging` 从 `:common` 的 `api(...)` 下沉至 `:app` 的 `implementation(...)`；
     - 清理 `gradle/libs.versions.toml` 7 个无引用依赖（`barcode-scanning`、`quickie-bundled`、`dom4j`、`androidx-navigation2`、`leakcanary`、`ktor-server-caching-headers`、`sqlite-vector`）及 `settings.gradle.kts` 中残留的 `itextsupport` 仓库与 `objectbox` 规则；
     - 统一子模块 JVM Target 至 `17`，对齐 `oauth` / `mediagen` 的 `androidx.tracing` 版本约束。

2. **测试套件提质（保留全部 120+ 核心业务与回归测试，清理空壳并修补假断言）**
   - **修复 2 处 AI 生成测试的假断言/恒真断言**：
     - `ai/src/test/java/me/rerere/ai/provider/providers/GoogleProviderMessageTest.kt:178-183`：补上缺失的 `assertTrue(hasThoughtPart)`；
     - `ai/src/test/java/me/rerere/ai/provider/providers/ClaudeProviderMessageTest.kt:239`：将永远为真的 `assertTrue(thinkingCount >= 0)` 修正为 `assertTrue(thinkingCount > 0)`。
   - **删除 19 个零价值的 Android Studio 向导空壳测试**：9 个 `assertEquals(4, 2 + 2)` 的 `ExampleUnitTest.kt`（**切勿误删 `workspace/src/test/.../ExampleUnitTest.kt`，该文件含 244 行真实沙箱测试，应重命名为 `WorkspaceManagerTest.kt`！**）以及 10 个 `ExampleInstrumentedTest.kt`（并移除 9 个纯库模块无用的 `androidTestImplementation` 配置）。
   - **补齐前端测试入口**：在 `web-ui/package.json` 的 `scripts` 中添加 `"test": "tsx --test tests/**/*.test.ts"`。

3. **需你明天确认的本地文件与安全事项（我不会自动删除你的本地备份）**
   - **`打包与签名信息汇总.md`（根目录，已被 Git 跟踪）**：内含明文签名密码与本机路径，建议明天确认后执行 `git rm --cached 打包与签名信息汇总.md` 移出版本控制并加入 `.gitignore`（保留本地文件或移至私有目录，绝不碰 `.jks` 密钥本身）。
   - **`delivery/` 目录（`.gitignore` 已忽略，当前共 25 个子目录占用约 3.34 GB）**：其中 11 个 `before-*` 快照（含源码树副本，会干扰全盘文件检索）占 1.90 GB，12 个旧阶段 Release 目录占 1.35 GB，最新 v18 交付包 `fullscreen-fix-v18-20261116-125122` 占 80.07 MB。明天你可决定是否只保留最新交付包并清理旧阶段快照以释放约 3.25 GB 磁盘空间。
   - **`docs/` 中间方案稿**：可将早期已被推翻的中间计划稿（如带 `(1)` / `(3)` 后缀的旧方案）归档至 `docs/archive/`，避免干扰后续检索。
