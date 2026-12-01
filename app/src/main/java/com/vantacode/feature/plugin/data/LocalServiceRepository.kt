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
    enum class Service(val label: String, val dir: String, val bin: String, val port: Int) {
        CHATGPT2API(
            label = "ChatGPT2API",
            dir = "/root/workspace/chatgpt2api",
            bin = "/root/c2a-runtime/chatgpt2api",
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
     * 用 nohup + setsid 脱离当前会话：直接跑会被 runCommand 的进程树回收，
     * 命令一结束服务就死了。setsid 让它成为独立会话首进程，父进程退出也不受影响。
     */
    suspend fun start(service: Service = Service.CHATGPT2API): Result<Unit> = withContext(Dispatchers.IO) {
        if (_busy.value) return@withContext Result.failure(IllegalStateException("正在操作中"))
        _busy.value = true
        try {
            if (isAlive(service)) {
                _running.value = true
                return@withContext Result.success(Unit)
            }
            if (!binExists(service)) {
                return@withContext Result.failure(
                    IllegalStateException("找不到 ${service.bin}，请先编译并放到该路径")
                )
            }
            exec(
                "cd ${service.dir} && " +
                    "DATABASE_URL=sqlite:///${service.dir}/data/chatgpt2api.db " +
                    "GIN_MODE=release BIND_ADDR=127.0.0.1 PORT=${service.port} " +
                    "nohup setsid ${service.bin} > ${service.dir}/run.log 2>&1 < /dev/null &"
            )
            // 编译过的 Go 二进制冷启动通常 1s 内，留 10s 余量
            val ok = waitUntilAlive(service, 10_000)
            _running.value = ok
            if (ok) Result.success(Unit)
            else Result.failure(IllegalStateException("启动失败，请查看 ${service.dir}/run.log"))
        } catch (e: Exception) {
            FileLogger.w(TAG, "启动 ${service.label} 失败", e)
            _running.value = false
            Result.failure(e)
        } finally {
            _busy.value = false
        }
    }

    /** 停止服务：按二进制名杀，连带 setsid 出来的会话。 */
    suspend fun stop(service: Service = Service.CHATGPT2API): Result<Unit> = withContext(Dispatchers.IO) {
        if (_busy.value) return@withContext Result.failure(IllegalStateException("正在操作中"))
        _busy.value = true
        try {
            val name = service.bin.substringAfterLast('/')
            exec("pkill -f '$name' || true")
            val gone = waitUntilStopped(service, 5_000)
            _running.value = !gone
            if (gone) Result.success(Unit)
            else Result.failure(IllegalStateException("停止超时，进程可能仍在运行"))
        } catch (e: Exception) {
            FileLogger.w(TAG, "停止 ${service.label} 失败", e)
            Result.failure(e)
        } finally {
            _busy.value = false
        }
    }

    private suspend fun binExists(service: Service): Boolean {
        val out = runCatching { exec("test -x ${service.bin} && echo yes || echo no") }.getOrDefault("no")
        return out.trim() == "yes"
    }

    private suspend fun waitUntilAlive(service: Service, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isAlive(service)) return true
            Thread.sleep(400)
        }
        return false
    }

    private suspend fun waitUntilStopped(service: Service, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive(service)) return true
            Thread.sleep(300)
        }
        return false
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
