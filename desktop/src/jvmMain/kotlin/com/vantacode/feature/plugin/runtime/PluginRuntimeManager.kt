package com.vantacode.feature.plugin.runtime

import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.container.CommandEngine
import com.vantacode.feature.agent.domain.container.ContainerInstaller
import com.vantacode.feature.agent.domain.container.NativeCommandEngine
import com.vantacode.feature.plugin.domain.PluginHostException
import com.vantacode.feature.plugin.domain.PluginHostPaths
import com.vantacode.feature.plugin.domain.PluginManager
import com.vantacode.feature.plugin.domain.PluginRuntime
import com.vantacode.feature.plugin.domain.PluginRuntimeTypes
import com.vantacode.feature.settings.data.repository.ExecutionMode
import com.vantacode.feature.settings.data.repository.ExecutionModeHolder
import com.vantacode.feature.workspace.data.repository.WorkspaceRepository
import com.vantacode.feature.workspace.domain.FileAccessProvider
import com.vantacode.feature.workspace.domain.PathHomeResolver
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 插件运行时的宿主门面：按插件版本管理容器内进程，把工具/hook 调用转成 JSON-RPC。
 *
 * 进程在本地容器中运行（SSH 模式下同样在手机端），cwd 是插件自己的安装目录，
 * 因此可以直接读取包内文件、`node_modules` 或虚拟环境。插件主动发来的 host API
 * 请求复用 [PluginHostPaths]，与页面桥的文件限制保持一致。
 */
@Singleton
class PluginRuntimeManager @Inject constructor(
    private val pluginManager: PluginManager,
    private val installer: ContainerInstaller,
    private val engine: NativeCommandEngine,
    private val fileAccess: FileAccessProvider,
    private val homeResolver: PathHomeResolver,
    private val commandEngine: CommandEngine,
    private val workspaceRepository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val eventBus: PluginEventBus,
    private val notifier: PluginNotifier,
    private val terminalRunner: PluginTerminalRunner,
    private val portForwardManager: PluginPortForwardManager,
    private val shizukuRunner: PluginShizukuRunner,
    private val tipManager: PluginTipManager,
    private val overlayManager: PluginOverlayManager,
    private val chatService: PluginChatService,
    private val modelService: PluginModelService,
    private val secretStore: PluginSecretStore,
    private val systemService: PluginSystemService,
    private val introspectionService: PluginIntrospectionService,
    private val toolService: PluginToolService,
    private val httpService: PluginHttpService,
    private val providerRepository: com.vantacode.feature.settings.domain.repository.AIProviderRepository,
    private val webViewService: PluginWebViewService
) {

    private class Entry(
        val pluginId: String,
        val key: String,
        val transport: PluginProcessTransport,
        var lastUsed: Long,
        var resident: Boolean
    )

    private val processes = ConcurrentHashMap<String, Entry>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // 浮层页面发给插件进程的消息（aicode.overlay.postMessage）转调插件的 overlay.message handler，
        // 与 Android 同款；插件没实现该 handler 时只记日志，不影响浮层本身。
        overlayManager.setEventSink { pluginId, overlayId, payload ->
            scope.launch {
                val plugin = pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
                    ?: return@launch
                val runtime = plugin.content.runtime ?: return@launch
                runCatching {
                    invoke(
                        pluginId = pluginId,
                        version = plugin.manifest?.version?.toString().orEmpty(),
                        runtime = runtime,
                        handler = "overlay.message",
                        args = buildJsonObject {
                            put("overlayId", overlayId)
                            put("payload", payload)
                        },
                        method = "ui.invoke",
                        timeoutMs = OVERLAY_MESSAGE_TIMEOUT_MS
                    )
                }.onFailure {
                    FileLogger.w(TAG, "overlay message failed: $pluginId", it)
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(IDLE_CHECK_MS)
                pruneIdle()
            }
        }
    }

    suspend fun invoke(
        pluginId: String,
        version: String,
        runtime: PluginRuntime,
        handler: String,
        args: JsonObject,
        method: String = "tool.invoke",
        timeoutMs: Long = TOOL_TIMEOUT_MS
    ): JsonElement {
        requireActive(pluginId)
        val entry = getOrCreate(pluginId, version, runtime)
        if (!isActive(pluginId)) {
            synchronized(processes) { processes.remove(entry.key, entry) }
            entry.transport.close()
            throw PluginProcessException("PLUGIN_INACTIVE", "[$pluginId] 插件已停用或卸载")
        }
        entry.lastUsed = System.currentTimeMillis()
        return try {
            entry.transport.request(
                method = method,
                params = buildJsonObject {
                    put("handler", handler)
                    put("args", args)
                },
                timeoutMs = timeoutMs
            )
        } catch (e: PluginProcessException) {
            // PLUGIN_EXITED：进程已死，清理 entry，下次 invoke 懒重启。
            // PLUGIN_TIMEOUT + 非常驻：慢 handler 也清理（原有逻辑）。
            // PLUGIN_WRITE_FAILED：写 stdin 失败/超时，transport 已死（即使常驻也清理，
            // 否则僵尸 transport 会被反复复用，每次挂满超时——导入后卡死的根因之一）。
            if (e.code == "PLUGIN_EXITED" || e.code == "PLUGIN_WRITE_FAILED" ||
                (e.code == "PLUGIN_TIMEOUT" && !entry.resident)
            ) {
                synchronized(processes) { processes.remove(entry.key, entry) }
                entry.transport.close()
            }
            throw e
        }
    }

    /** 插件版本替换后关闭旧版本进程，避免 resident 旧进程永远不回收。 */
    fun closeOtherVersions(pluginId: String, currentVersion: String) {
        val keepKey = "$pluginId@$currentVersion"
        synchronized(processes) {
            processes.entries
                .filter { (key, entry) -> entry.pluginId == pluginId && key != keepKey }
                .forEach { (key, entry) ->
                    processes.remove(key, entry)
                    entry.transport.close()
                }
        }
    }

    /** 插件停用、卸载或版本替换时关闭它的进程。 */
    fun closePlugin(pluginId: String) {
        overlayManager.closePlugin(pluginId)
        portForwardManager.closeAll(pluginId)
        webViewService.closeAll(pluginId)
        synchronized(processes) {
            processes.entries
                .filter { (_, entry) -> entry.pluginId == pluginId }
                .forEach { (key, entry) ->
                    processes.remove(key, entry)
                    entry.transport.close()
                }
        }
    }

    private suspend fun getOrCreate(pluginId: String, version: String, runtime: PluginRuntime): Entry {
        val key = "$pluginId@$version"
        processes[key]?.let { entry ->
            entry.resident = runtime.resident
            return entry
        }
        commandEngine.notReadyHint()?.let {
            throw PluginProcessException("PLUGIN_RUNTIME_UNAVAILABLE", it)
        }
        ensureInterpreter(runtime)


        val dataDir = dataDirectory(pluginId)
        val wsRoot = workspaceRoot()
        // 上面的挂起调用期间可能已有并发调用创建了同一版本的进程。
        processes[key]?.let { entry ->
            entry.resident = runtime.resident
            return entry
        }
        var createdEntry: Entry? = null
        val transport = PluginProcessTransport(
            pluginId = pluginId,
            engine = engine,
            // 桌面端直接用插件安装目录的绝对路径作为子进程工作目录（无容器路径映射）。
            workingDir = runtime.installDir.absolutePath,
            program = runtime.command.firstOrNull()
                ?: throw PluginProcessException("PLUGIN_COMMAND_MISSING", "[$pluginId] 运行时没有启动命令"),
            programArgs = runtime.command.drop(1),
            extraEnv = mapOf(
                "AICODE_PLUGIN_ID" to pluginId,
                "AICODE_PLUGIN_VERSION" to version,
                "AICODE_DATA_DIR" to dataDir,
                "AICODE_WORKSPACE" to wsRoot
            ),
            onRequest = { method, params -> hostRequest(pluginId, runtime, method, params) },
            onNotification = { method, params -> handleNotification(pluginId, method, params) },
            onExit = {
                createdEntry?.let { entry ->
                    synchronized(processes) { processes.remove(key, entry) }
                }
            },
            closeOnTimeout = !runtime.resident
        )
        val entry = Entry(pluginId, key, transport, System.currentTimeMillis(), runtime.resident)
        createdEntry = entry
        val existing = synchronized(processes) { processes.putIfAbsent(key, entry) }
        if (existing != null) {
            transport.close()
            return existing
        }
        return entry
    }

    private suspend fun hostRequest(
        pluginId: String,
        runtime: PluginRuntime,
        method: String,
        params: JsonObject
    ): JsonElement {
        val paths = PluginHostPaths(
            fileAccess = fileAccess,
            homeResolver = homeResolver,
            workspaceRoot = ::workspaceRoot,
            pluginId = pluginId
        )
        return when (method) {
            "host.fs.read" -> hostCall { paths.read(PluginHostPaths.requireString(params, "path")) }
            "host.fs.write" -> hostCall {
                paths.write(
                    PluginHostPaths.requireString(params, "path"),
                    PluginHostPaths.requireString(params, "content")
                )
            }
            "host.fs.list" -> hostCall { paths.list(PluginHostPaths.requireString(params, "path")) }
            "host.fs.delete" -> hostCall { paths.delete(PluginHostPaths.requireString(params, "path")) }
            "host.fs.stat" -> hostCall { paths.stat(PluginHostPaths.requireString(params, "path")) }
            "host.fs.mkdir" -> hostCall { paths.mkdir(PluginHostPaths.requireString(params, "path")) }
            "host.fs.rename" -> hostCall {
                paths.rename(
                    PluginHostPaths.requireString(params, "from"),
                    PluginHostPaths.requireString(params, "to")
                )
            }
            "host.fs.copy" -> hostCall {
                paths.copy(
                    PluginHostPaths.requireString(params, "from"),
                    PluginHostPaths.requireString(params, "to"),
                    (params["overwrite"] as? JsonPrimitive)?.booleanOrNull ?: false
                )
            }
            "host.fs.append" -> hostCall {
                paths.append(
                    PluginHostPaths.requireString(params, "path"),
                    PluginHostPaths.requireString(params, "content")
                )
            }
            "host.fs.readBinary" -> hostCall {
                paths.readBinary(PluginHostPaths.requireString(params, "path"))
            }
            "host.fs.writeBinary" -> hostCall {
                paths.writeBinary(
                    PluginHostPaths.requireString(params, "path"),
                    PluginHostPaths.requireString(params, "base64")
                )
            }
            // 桌面端没有 Shizuku 后端，host API 以 UNSUPPORTED 明确失败，
            // 由 hostCall 统一转成 JSON-RPC 错误码回给插件。
            "host.app.isForeground" -> JsonPrimitive(overlayManager.isAppForeground())
            "host.bash" -> bash(params)
            "host.notify" -> notifier.notify(pluginId, params)
            "host.shizuku.exec" -> hostCall<JsonElement> {
                throw PluginHostException("UNSUPPORTED", "桌面端不支持 host.shizuku.exec")
            }
            "host.overlay.create" -> overlayCreate(pluginId, params)
            "host.overlay.close" -> overlayClose(pluginId, params)
            "host.overlay.postMessage" -> overlayPostMessage(pluginId, params)
            "host.overlay.update" -> overlayUpdate(pluginId, params)
            "host.overlay.resize" -> overlayResize(pluginId, params)
            "host.overlay.moveBy" -> overlayMoveBy(pluginId, params)
            "host.overlay.self" -> overlaySelf(pluginId, params)
            "host.overlay.setDragRegion" -> overlaySetDragRegion(pluginId, params)
            "host.overlay.setVisibilityPolicy" -> overlaySetVisibilityPolicy(pluginId, params)
            "host.tip" -> tip(pluginId, params)
            "host.terminal.run" -> terminalRun(pluginId, params)
            "host.terminal.poll" -> terminalPoll(pluginId, params)
            "host.terminal.stop" -> terminalStop(pluginId, params, close = false)
            "host.terminal.close" -> terminalStop(pluginId, params, close = true)
            "host.terminal.write" -> terminalWrite(pluginId, params)
            "host.terminal.list" -> terminalCall { terminalRunner.list(pluginId) }
            "host.ports.forward" -> portsForward(pluginId, params)
            "host.ports.list" -> portsList(pluginId)
            "host.ports.close" -> portsClose(pluginId, params)
            // 隐藏 WebView 通道 + 网页登录（对照 Android PluginWebViewService）。
            // muse 供应商必需 getCookies/saveBlob；github-mcp 用 login；交互 open 由插件自己
            // awaitMessage + getCookies 完成登录。
            "host.webview.open" -> webViewCall { webViewService.open(pluginId, params) }
            "host.webview.setCookies" -> webViewCall { webViewService.setCookies(pluginId, params) }
            "host.webview.getCookies" -> webViewCall { webViewService.getCookies(pluginId, params) }
            "host.webview.eval" -> webViewCall { webViewService.eval(pluginId, params) }
            "host.webview.waitFor" -> webViewCall { webViewService.waitFor(pluginId, params) }
            "host.webview.awaitMessage" -> webViewCall { webViewService.awaitMessage(pluginId, params) }
            "host.webview.saveBlob" -> webViewCall { webViewService.saveBlob(pluginId, params) }
            "host.webview.close" -> webViewCall { webViewService.close(pluginId, params) }
            "host.webview.login" -> webViewCall { webViewService.login(pluginId, params) }
            "host.chat.listSessions" -> hostCall { chatService.listSessions(pluginId, params) }
            "host.chat.createSession" -> hostCall { chatService.createSession(pluginId, params) }
            "host.chat.listMessages" -> hostCall { chatService.listMessages(pluginId, params) }
            "host.chat.sendMessage" -> hostCall { chatService.sendMessage(pluginId, params) }
            "host.chat.setDraft" -> hostCall { chatService.setDraft(pluginId, params) }
            "host.chat.stop" -> hostCall { chatService.stop(pluginId, params) }
            "host.chat.openSession" -> hostCall { chatService.openSession(pluginId, params) }
            "host.chat.getSession" -> hostCall { chatService.getSession(pluginId, params) }
            "host.chat.renameSession" -> hostCall { chatService.renameSession(pluginId, params) }
            "host.chat.pinSession" -> hostCall { chatService.pinSession(pluginId, params) }
            "host.chat.deleteSession" -> hostCall { chatService.deleteSession(pluginId, params) }
            "host.chat.getRunState" -> hostCall { chatService.getRunState(pluginId, params) }
            "host.chat.waitForRun" -> hostCall { chatService.waitForRun(pluginId, params) }
            "host.chat.listApprovals" -> hostCall { chatService.listApprovals(pluginId, params) }
            "host.chat.resolveToolApproval" -> hostCall { chatService.resolveToolApproval(pluginId, params) }
            "host.chat.resolveQuestion" -> hostCall { chatService.resolveQuestion(pluginId, params) }
            "host.chat.resolvePlanApproval" -> hostCall { chatService.resolvePlanApproval(pluginId, params) }
            "host.model.listProviders" -> hostCall { modelService.listProviders(pluginId) }
            "host.model.listModels" -> hostCall { modelService.listModels(pluginId, params) }
            "host.model.create" -> hostCall { modelService.create(pluginId, params) }
            "host.model.close" -> hostCall { modelService.close(pluginId, params) }
            "host.model.start" -> hostCall { modelService.start(pluginId, params, PROCESS_ORIGIN) }
            "host.model.read" -> hostCall { modelService.read(pluginId, params) }
            "host.model.cancel" -> hostCall { modelService.cancel(pluginId, params) }
            "host.clipboard.read" -> hostCall { systemService.clipboardRead(pluginId) }
            "host.clipboard.write" -> hostCall {
                systemService.clipboardWrite(pluginId, PluginHostPaths.requireString(params, "text"))
            }
            "host.share.text" -> hostCall {
                systemService.shareText(
                    pluginId,
                    PluginHostPaths.requireString(params, "text"),
                    (params["title"] as? JsonPrimitive)?.contentOrNull
                )
            }
            "host.ui.openUrl" -> hostCall {
                systemService.openUrl(pluginId, PluginHostPaths.requireString(params, "url"))
            }
            "host.app.info" -> hostCall { systemService.appInfo(pluginId) }
            "host.log" -> hostCall {
                systemService.log(
                    pluginId,
                    PluginHostPaths.requireString(params, "level"),
                    PluginHostPaths.requireString(params, "message"),
                    (params["tag"] as? JsonPrimitive)?.contentOrNull
                )
            }
            "host.secrets.get" -> hostCall {
                secretStore.get(pluginId, PluginHostPaths.requireString(params, "key"))
            }
            "host.secrets.set" -> hostCall {
                secretStore.set(
                    pluginId,
                    PluginHostPaths.requireString(params, "key"),
                    PluginHostPaths.requireString(params, "value")
                )
            }
            "host.secrets.delete" -> hostCall {
                secretStore.delete(pluginId, PluginHostPaths.requireString(params, "key"))
            }
            "host.secrets.list" -> hostCall { secretStore.list(pluginId) }
            // 插件把拉取到的模型同步进宿主供应商记录（VantaGate 等网关插件使用）。
            // 供应商不存在时自动创建，指向插件常驻的本地网关（默认 127.0.0.1:8888/v1，
            // 可由 params.baseUrl 覆盖），这样才能做到「自动同步模型到 AI 供应商」。
            "host.provider.syncModels" -> hostCall<JsonElement> {
                val providerId = PluginHostPaths.requireString(params, "providerId")
                val models = (params["models"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
                    ?: emptyList()
                val baseUrl = (params["baseUrl"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                    ?: "http://127.0.0.1:8888/v1"
                val existing = providerRepository.getProviderById(providerId)
                if (existing == null) {
                    val displayName = (params["name"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                        ?: providerId
                    providerRepository.saveProvider(
                        com.vantacode.feature.settings.domain.model.AIProviderConfig(
                            id = providerId,
                            name = displayName,
                            type = com.vantacode.feature.settings.domain.model.ProviderType.OPENAI,
                            apiKey = "vantagate",
                            baseUrl = baseUrl,
                            defaultModel = models.firstOrNull().orEmpty(),
                            models = models
                        )
                    )
                } else {
                    providerRepository.updateModels(providerId, models)
                }
                kotlinx.serialization.json.buildJsonObject {
                    put("count", kotlinx.serialization.json.JsonPrimitive(models.size))
                }
            }
            "host.tools.list" -> hostCall {
                introspectionService.listTools(
                    pluginId,
                    includeSchema = (params["includeSchema"] as? JsonPrimitive)?.booleanOrNull ?: false
                )
            }
            "host.tools.execute" -> hostCall { toolService.execute(pluginId, params) }
            "host.tools.pending" -> hostCall { toolService.pending(pluginId, params) }
            "host.tools.resolve" -> hostCall { toolService.resolve(pluginId, params) }
            "host.mcp.status" -> hostCall { introspectionService.mcpStatus(pluginId) }
            "host.http.request" -> hostCall { httpService.request(pluginId, params) }
            else -> throw PluginProcessException("METHOD_UNKNOWN", "unknown host method: $method")
        }
    }

    private fun tip(pluginId: String, params: JsonObject): JsonElement = try {
        tipManager.show(pluginId, params)
    } catch (e: PluginTipException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private suspend fun bash(params: JsonObject): JsonElement {
        val command = PluginHostPaths.requireString(params, "command")
        if (command.isBlank()) throw PluginProcessException("PARAM_INVALID", "empty command")
        if (command.length > PluginHostPaths.MAX_COMMAND_CHARS) {
            throw PluginProcessException("PARAM_INVALID", "command too long")
        }
        val timeoutSeconds = (params["timeout"] as? JsonPrimitive)?.longOrNull
            ?: PluginHostPaths.DEFAULT_BASH_TIMEOUT_SECONDS
        val timeoutMs = timeoutSeconds.coerceIn(1L, PluginHostPaths.MAX_BASH_TIMEOUT_SECONDS) * 1000L
        val result = commandEngine.runCommandSyncWithExit(command, workspaceRepository.currentPath(), timeoutMs)
        return buildJsonObject {
            put("output", result.output)
            put("exitCode", result.exitCode)
            put("truncated", result.outputTruncated)
        }
    }

    private suspend fun terminalRun(pluginId: String, params: JsonObject): JsonElement {
        val command = PluginHostPaths.requireString(params, "command").trim()
        val title = (params["title"] as? JsonPrimitive)?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_TERMINAL_TITLE_CHARS)
        return try {
            val tabId = terminalRunner.start(pluginId, command, title)
            buildJsonObject {
                put("tabId", tabId)
                put("state", "running")
            }
        } catch (e: PluginTerminalException) {
            throw PluginProcessException(e.code, e.message)
        }
    }

    private suspend fun terminalPoll(pluginId: String, params: JsonObject): JsonElement {
        val tabId = PluginHostPaths.requireString(params, "tabId")
        val offset = (params["offset"] as? JsonPrimitive)?.longOrNull ?: 0L
        return try {
            val poll = terminalRunner.poll(pluginId, tabId, offset)
            buildJsonObject {
                put("output", poll.output)
                put("offset", poll.offset)
                put("state", poll.state)
                poll.exitCode?.let { put("exitCode", it) }
                put("truncated", poll.truncated)
            }
        } catch (e: PluginTerminalException) {
            throw PluginProcessException(e.code, e.message)
        }
    }

    private suspend fun terminalStop(pluginId: String, params: JsonObject, close: Boolean): JsonElement {
        val tabId = PluginHostPaths.requireString(params, "tabId")
        try {
            if (close) terminalRunner.close(pluginId, tabId) else terminalRunner.stop(pluginId, tabId)
        } catch (e: PluginTerminalException) {
            throw PluginProcessException(e.code, e.message)
        }
        return buildJsonObject { put("ok", true) }
    }

    private suspend fun <T> hostCall(block: suspend () -> T): T = try {
        block()
    } catch (e: PluginHostException) {
        throw PluginProcessException(e.code, e.message)
    }

    private suspend fun terminalCall(block: suspend () -> JsonElement): JsonElement = try {
        block()
    } catch (e: PluginTerminalException) {
        throw PluginProcessException(e.code, e.message)
    }

    private suspend fun terminalWrite(pluginId: String, params: JsonObject): JsonElement {
        val tabId = PluginHostPaths.requireString(params, "tabId")
        val text = PluginHostPaths.requireString(params, "text")
        val appendNewline = (params["appendNewline"] as? JsonPrimitive)?.booleanOrNull ?: true
        val written = try {
            terminalRunner.write(pluginId, tabId, text, appendNewline)
        } catch (e: PluginTerminalException) {
            throw PluginProcessException(e.code, e.message)
        }
        return buildJsonObject { put("ok", written) }
    }

    private suspend fun portsForward(pluginId: String, params: JsonObject): JsonElement {
        val port = readPort(params["port"])
            ?: throw PluginProcessException("PARAM_INVALID", "port is required")
        val localPort = readPort(params["localPort"])
        val host = (params["host"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "127.0.0.1" }
        val info = portsCall { portForwardManager.forward(pluginId, host, port, localPort) }
        return buildJsonObject {
            put("id", info.id)
            put("localPort", info.localPort)
            put("remoteHost", info.remoteHost)
            put("remotePort", info.remotePort)
            put("url", info.url)
            put("direct", info.direct)
        }
    }

    private suspend fun portsList(pluginId: String): JsonElement = buildJsonArray {
        portsCall { portForwardManager.list(pluginId) }.forEach { info ->
            add(
                buildJsonObject {
                    put("id", info.id)
                    put("localPort", info.localPort)
                    put("remoteHost", info.remoteHost)
                    put("remotePort", info.remotePort)
                    put("url", info.url)
                    put("direct", info.direct)
                }
            )
        }
    }

    private suspend fun portsClose(pluginId: String, params: JsonObject): JsonElement {
        val id = (params["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) throw PluginProcessException("PARAM_INVALID", "id is required")
        val closed = portsCall { portForwardManager.close(pluginId, id) }
        if (!closed) throw PluginProcessException("PORT_NOT_FOUND", "unknown port mapping: $id")
        return buildJsonObject { put("closed", true) }
    }

    /** 浮层宿主方法（对照 Android PluginRuntimeManager 的 overlay* 系列）。 */
    private suspend fun overlayCreate(pluginId: String, params: JsonObject): JsonElement = try {
        val surface = (params["surface"] as? JsonPrimitive)?.contentOrNull
        overlayManager.create(pluginId, surface, params)
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlayClose(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = (params["overlayId"] as? JsonPrimitive)?.contentOrNull
        val surfaceId = (params["surface"] as? JsonPrimitive)?.contentOrNull
        when {
            !overlayId.isNullOrBlank() -> overlayManager.close(pluginId, overlayId)
            !surfaceId.isNullOrBlank() -> overlayManager.closeBySurface(pluginId, surfaceId)
            else -> throw PluginProcessException("PARAM_INVALID", "overlayId or surface required")
        }
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlayPostMessage(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = (params["overlayId"] as? JsonPrimitive)?.contentOrNull
        val surfaceId = (params["surface"] as? JsonPrimitive)?.contentOrNull
        val payload = params["payload"] ?: JsonNull
        when {
            !overlayId.isNullOrBlank() -> overlayManager.postMessage(pluginId, overlayId, payload)
            !surfaceId.isNullOrBlank() -> overlayManager.postMessageBySurface(pluginId, surfaceId, payload)
            else -> throw PluginProcessException("PARAM_INVALID", "overlayId or surface required")
        }
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlayUpdate(pluginId: String, params: JsonObject): JsonElement = try {
        overlayManager.update(pluginId, PluginHostPaths.requireString(params, "overlayId"), params)
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    // Android 的 host 桥没有下面这几个方法（只有页面侧 aicode.overlay.* 有）；
    // vanta.niang 的进程侧调了 host.overlay.resize，桌面一并补齐，语义与页面侧相同。
    private fun overlayResize(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = PluginHostPaths.requireString(params, "overlayId")
        val width = (params["width"] as? JsonPrimitive)?.intOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "width required")
        val height = (params["height"] as? JsonPrimitive)?.intOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "height required")
        val animate = (params["animate"] as? JsonPrimitive)?.booleanOrNull ?: false
        val x = (params["x"] as? JsonPrimitive)?.floatOrNull
        val y = (params["y"] as? JsonPrimitive)?.floatOrNull
        overlayManager.resize(pluginId, overlayId, width, height, animate, x, y)
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlayMoveBy(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = PluginHostPaths.requireString(params, "overlayId")
        val dx = (params["dx"] as? JsonPrimitive)?.floatOrNull ?: 0f
        val dy = (params["dy"] as? JsonPrimitive)?.floatOrNull ?: 0f
        overlayManager.moveBy(pluginId, overlayId, dx, dy)
        buildJsonObject { put("ok", true) }
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlaySelf(pluginId: String, params: JsonObject): JsonElement = try {
        overlayManager.selfInfo(pluginId, PluginHostPaths.requireString(params, "overlayId"))
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlaySetDragRegion(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = PluginHostPaths.requireString(params, "overlayId")
        val left = (params["left"] as? JsonPrimitive)?.floatOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "left required")
        val top = (params["top"] as? JsonPrimitive)?.floatOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "top required")
        val width = (params["width"] as? JsonPrimitive)?.floatOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "width required")
        val height = (params["height"] as? JsonPrimitive)?.floatOrNull
            ?: throw PluginProcessException("PARAM_INVALID", "height required")
        if (width <= 0f || height <= 0f) {
            throw PluginProcessException("PARAM_INVALID", "drag region must be positive")
        }
        overlayManager.setDragRegion(pluginId, overlayId, OverlayDragRegion(left, top, width, height))
        buildJsonObject { put("ok", true) }
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private fun overlaySetVisibilityPolicy(pluginId: String, params: JsonObject): JsonElement = try {
        val overlayId = PluginHostPaths.requireString(params, "overlayId")
        val policy = PluginHostPaths.requireString(params, "policy")
        overlayManager.setVisibilityPolicy(pluginId, overlayId, policy)
        buildJsonObject { put("ok", true) }
    } catch (e: PluginOverlayException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    private suspend fun <T> portsCall(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: PortForwardException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    /** webview 调用的宿主错误码透传（与 portsCall 同款）。 */
    private suspend fun <T> webViewCall(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: PluginWebViewException) {
        throw PluginProcessException(e.code, e.message.orEmpty())
    }

    /**
     * 读端口参数：接受 JSON 数字或数字字符串；缺失返回 null（调用方决定是否必填），
     * 范围校验在 [PluginPortForwardManager.forward] 里统一做。
     */
    private fun readPort(element: JsonElement?): Int? {
        val primitive = element as? JsonPrimitive ?: return null
        primitive.intOrNull?.let { return it }
        val text = primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return text.toIntOrNull()
            ?: throw PluginProcessException("PARAM_INVALID", "invalid port: $text")
    }

    private fun isActive(pluginId: String): Boolean {
        pluginManager.ensureLoaded()
        return pluginManager.plugins.value.any { it.id == pluginId && it.isActive }
    }

    private fun requireActive(pluginId: String) {
        if (!isActive(pluginId)) {
            throw PluginProcessException("PLUGIN_INACTIVE", "[$pluginId] 插件已停用或卸载")
        }
    }

    private fun handleNotification(pluginId: String, method: String, params: JsonObject) {
        if (method != "plugin.event") {
            FileLogger.d(TAG, "[$pluginId] 忽略插件通知: $method")
            return
        }
        eventBus.publish(pluginId, params)
    }

    /**
     * 启动前确认解释器存在。
     *
     * 桌面端没有内置容器，Node/Python 由用户在宿主机安装。缺了解释器会让进程秒退，
     * 用户只看到「stdout 已关闭」。这里用跨平台的 `--version` 探测提前拦下并给出提示
     * （Android 的 `command -v` 在 Windows 下不可用）。
     */
    private suspend fun ensureInterpreter(runtime: PluginRuntime) {
        val (probe, hint) = when (runtime.type) {
            PluginRuntimeTypes.JAVASCRIPT -> "node --version" to "安装 Node.js"
            PluginRuntimeTypes.PYTHON -> "python --version" to "安装 Python"
            else -> return
        }
        val present = runCatching {
            commandEngine.runCommandSyncWithExit(probe, null, INTERPRETER_CHECK_TIMEOUT_MS).exitCode == 0
        }.getOrDefault(true)
        if (present) return
        throw PluginProcessException(
            "PLUGIN_RUNTIME_MISSING",
            "插件需要 $probe 对应的解释器，当前系统里没有。请先$hint，完成后重试。"
        )
    }

    /**
     * 插件数据目录在当前执行环境中的真实路径，并确保目录存在。本地落在
     * `/…/.muse/plugins/data/<id>`（与宿主 `museDir/plugins/data/<id>` 同一份），远程落在服务器同名路径。
     */
    private suspend fun dataDirectory(pluginId: String): String {
        val path = PluginHostPaths.dataRoot(homeResolver, pluginId)
        fileAccess.mkdirs(path)
        return path
    }

    /** 当前工作区在插件可见路径空间里的根：远程用远端绝对路径，本地用容器内 `$HOME/workspace`。 */
    private fun workspaceRoot(): String =
        if (executionModeHolder.currentMode() == ExecutionMode.REMOTE_SSH) {
            workspaceRepository.currentPath()
        } else {
            homeResolver.home().trimEnd('/') + "/workspace"
        }

    private fun pruneIdle() {
        val now = System.currentTimeMillis()
        synchronized(processes) {
            processes.entries
                .filter { !it.value.resident && now - it.value.lastUsed > IDLE_TIMEOUT_MS }
                .forEach { (key, entry) ->
                    processes.remove(key, entry)
                    entry.transport.close()
                }
        }
    }

    private companion object {
        const val TAG = "PluginRuntime"
        const val TOOL_TIMEOUT_MS = 120_000L
        const val OVERLAY_MESSAGE_TIMEOUT_MS = 30_000L
        const val IDLE_TIMEOUT_MS = 10 * 60_000L
        const val IDLE_CHECK_MS = 60_000L
        const val MAX_TERMINAL_TITLE_CHARS = 120
        const val INTERPRETER_CHECK_TIMEOUT_MS = 15_000L
        const val PROCESS_ORIGIN = "process"
    }
}
