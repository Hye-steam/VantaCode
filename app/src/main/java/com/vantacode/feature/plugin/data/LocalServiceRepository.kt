package com.vantacode.feature.plugin.data

import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.container.CommandEngine
import com.vantacode.feature.agent.domain.container.CommandEvent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 本地 sidecar 服务的启停开关。
 *
 * 目前只服务 chatgpt2api：它是编译好的静态二进制，放在容器里跑，
 * 监听 127.0.0.1:3000，VantaGate 插件通过 HTTP 连过去。
 *
 * 二进制不能放工作区——/storage/emulated/0 是 noexec 挂载，执行会 Permission denied，
 * 所以固定放 /root/c2a-runtime，数据与配置仍在工作区。
 */
@Singleton
class LocalServiceRepository @Inject constructor(
    private val commandEngine: CommandEngine
) {
    enum class Service(
        val label: String,
        val dir: String,
        val startScript: String,
        val stopScript: String,
        val port: Int
    ) {
        CHATGPT2API(
            label = "ChatGPT2API",
            dir = "/root/workspace/chatgpt2api",
            startScript = "/root/workspace/chatgpt2api/start.sh",
            stopScript = "/root/workspace/chatgpt2api/stop.sh",
            port = 3000
        )
    }

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 服务在监听端口就算运行中；顺便刷新一次状态。 */
    suspend fun refresh() {
        _running.value = isAlive(Service.CHATGPT2API)
    }

    private suspend fun isAlive(service: Service): Boolean = withContext(Dispatchers.IO) {
        val out = runCatching {
            exec("curl -s -m 2 -o /dev/null -w '%{http_code}' http://127.0.0.1:${service.port}/version")
        }.getOrDefault("")
        out.trim() == "200"
    }

    /**
     * 启动服务。
     *
     * 调 start.sh 而不是把命令拼在 App 里：启动需要四个环境变量、setsid 和重定向，
     * 拼成一行交给 sh -c 时引号与路径很容易被吃掉（实测启动失败，
     * 还会在数据目录下误建一个 root/workspace/... 目录）。脚本里写好，只有一种可能。
     */
    suspend fun start(service: Service = Service.CHATGPT2API): Result<Unit> = withContext(Dispatchers.IO) {
        if (_busy.value) return@withContext Result.failure(IllegalStateException("正在操作中"))
        _busy.value = true
        try {
            if (isAlive(service)) {
                _running.value = true
                return@withContext Result.success(Unit)
            }
            if (!scriptExists(service.startScript)) {
                return@withContext Result.failure(
                    IllegalStateException("找不到 ${service.startScript}")
                )
            }
            val out = exec("sh ${service.startScript} 2>&1")
            val ok = isAlive(service)
            _running.value = ok
            if (ok) Result.success(Unit)
            else Result.failure(IllegalStateException(out.trim().ifBlank { "启动失败，详见 ${service.dir}/run.log" }))
        } catch (e: Exception) {
            FileLogger.w(TAG, "启动 ${service.label} 失败", e)
            _running.value = false
            Result.failure(e)
        } finally {
            _busy.value = false
        }
    }

    /** 停止服务。 */
    suspend fun stop(service: Service = Service.CHATGPT2API): Result<Unit> = withContext(Dispatchers.IO) {
        if (_busy.value) return@withContext Result.failure(IllegalStateException("正在操作中"))
        _busy.value = true
        try {
            val out = exec("sh ${service.stopScript} 2>&1")
            val stopped = !isAlive(service)
            _running.value = !stopped
            if (stopped) Result.success(Unit)
            else Result.failure(IllegalStateException(out.trim().ifBlank { "停止超时" }))
        } catch (e: Exception) {
            FileLogger.w(TAG, "停止 ${service.label} 失败", e)
            Result.failure(e)
        } finally {
            _busy.value = false
        }
    }

    private suspend fun scriptExists(path: String): Boolean {
        val out = runCatching { exec("test -f $path && echo yes || echo no") }.getOrDefault("no")
        return out.trim() == "yes"
    }

    /** 跑一条命令并收集 stdout。超时按 15s 处理，够 curl/ps 这类短命令用。 */
    private suspend fun exec(command: String): String {
        val sb = StringBuilder()
        withTimeoutOrNull(15_000) {
            commandEngine.runCommandStream(command, timeoutMs = 15_000).collect { event ->
                when (event) {
                    is CommandEvent.Line -> sb.append(event.text).append('\n')
                    else -> Unit
                }
            }
        }
        return sb.toString()
    }

    private companion object {
        const val TAG = "LocalServiceRepository"
    }
}
