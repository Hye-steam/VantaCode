package com.vantacode.feature.agent.data.opencode

import android.content.Context
import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.container.CommandEngine
import com.vantacode.feature.agent.domain.container.CommandEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 内置的 OpenCode 免费模型网关。
 *
 * 二进制是 Go 静态可执行文件，放在 jniLibs 里以 libzen-direct.so 的名义随 APK 分发，
 * 安装到 nativeLibraryDir。
 *
 * 为什么不在 App 进程里直接 exec：
 * App 直接起的进程拿不到容器的 /etc/resolv.conf，Go 的 net 包退化成查 [::1]:53，
 * 结果连不上 opencode.ai（实测 dial tcp: lookup opencode.ai on [::1]:53: connection refused）。
 * 容器内的进程走 PRoot 的网络环境，DNS 正常。所以这里把二进制中转到容器可执行的目录，
 * 再通过 CommandEngine 在容器里起，而不是 ProcessBuilder。
 */
@Singleton
class OpenCodeGateway @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val commandEngine: CommandEngine
) {
    companion object {
        private const val TAG = "OpenCodeGateway"
        const val PORT = 18081
        const val BASE_URL = "http://127.0.0.1:$PORT/v1"
        /** 客户端占位密钥：上游不校验，但 OpenAI 兼容客户端通常要求非空。 */
        const val PLACEHOLDER_KEY = "opencode-free-local"

        private const val BIN_NAME = "libzen-direct.so"

        /**
         * 容器内可执行的位置。
         * 不能用 /root/workspace——那是 /storage/emulated/0 的绑定挂载，带 noexec。
         * /root/.aicode 是 App filesDir 的绑定，可写且可执行。
         */
        private const val CONTAINER_BIN = "/root/.aicode/bin/zen-direct"
        private const val CONTAINER_DATA = "/root/.aicode/opencode-gateway"

        /** 只有 arm64 打包了这个二进制。 */
        fun supported(): Boolean = android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchJob: Job? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** APK 内随包分发的二进制（系统已解压到可执行目录）。 */
    private fun bundledBinary(): File = File(context.applicationInfo.nativeLibraryDir, BIN_NAME)

    fun available(): Boolean = supported() && bundledBinary().isFile

    /**
     * 启动并开始守护。
     *
     * 上游空闲约 30 秒会自行退出，所以守护线程定期探测端口，没了就重启。
     */
    fun start() {
        if (!available()) {
            _lastError.value = if (!supported()) "当前架构不支持（需要 arm64）" else "网关二进制缺失"
            return
        }
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            while (isActive) {
                if (!isAlive()) {
                    val err = boostrapAndLaunch()
                    if (err != null) _lastError.value = err
                } else {
                    _running.value = true
                    _lastError.value = null
                }
                delay(15_000)
            }
        }
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
        scope.launch {
            runCatching { exec("pkill -f 'zen-direct' || true") }
            _running.value = false
        }
    }

    /** 端口能响应 /version 就算活着。 */
    private suspend fun isAlive(): Boolean {
        val out = runCatching {
            exec("curl -s -o /dev/null -w '%{http_code}' -m 2 http://127.0.0.1:$PORT/v1/models")
        }.getOrDefault("")
        return out.trim() == "200"
    }

    /**
     * 把二进制摆到容器可执行目录，再 setsid 启动。
     *
     * setsid 是必须的：CommandEngine 的命令结束会回收整棵进程树，
     * 不脱离的话服务随命令一起死。
     */
    private suspend fun boostrapAndLaunch(): String? {
        // 二进制从 nativeLibraryDir 镜像到 filesDir（容器看不到 /data/app，
        // 而 filesDir 绑定在容器的 /root/.aicode，两侧是同一个文件）。
        try {
            stageBinary()
        } catch (e: Exception) {
            return "写入二进制失败：${e.message}"
        }

        // 只需要确认容器里可执行（App 侧的 setExecutable 不一定传得到容器侧）
        val prep = exec(
            "mkdir -p /root/.aicode/bin $CONTAINER_DATA && " +
                "chmod 755 $CONTAINER_BIN && echo OK"
        )
        if (!prep.contains("OK")) {
            return "准备二进制失败：${prep.trim().take(120)}"
        }

        // 先清可能残留的旧进程：上一版是 App 进程直接 exec 的，DNS 不通但会占住端口
        exec("pkill -f 'libzen-direct' 2>/dev/null; pkill -f 'zen-direct' 2>/dev/null; true")

        // 启动
        exec(
            "cd $CONTAINER_DATA && " +
                "PORT=$PORT DIRECT_DIAG=0 DIRECT_FRESH_PER_TURN=0 " +
                "SHIM_SESSION_FILE=$CONTAINER_DATA/shim_sessions.json " +
                "LOG_MAX_MB=50 LOG_KEEP_DAYS=3 " +
                "setsid $CONTAINER_BIN >> $CONTAINER_DATA/zen.log 2>&1 < /dev/null &"
        )

        // 等端口起来（冷启动 2-5 秒，留 20 秒）
        val ok = withTimeoutOrNull(20_000) {
            while (true) {
                if (isAlive()) return@withTimeoutOrNull true
                delay(800)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } ?: false
        _running.value = ok
        return if (ok) null else "网关未在 20 秒内就绪"
    }

    /**
     * 把二进制从 nativeLibraryDir 镜像到 filesDir（容器内即 /root/.aicode/bin）。
     *
     * 容器看不到 /data/app，所以不能直接用 nativeLibraryDir 里的副本。
     * 大小一致就跳过，避免每次重启都拷 9MB。
     */
    private suspend fun stageBinary() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        // 必须写 files/aicode/bin 而不是 files/bin：
        // 绑到容器里的是 files/aicode → /root/.aicode，
        // 写到 files/bin 的话容器根本看不到（实测那里留下了件、但容器是空的）。
        val staged = File(context.filesDir, "aicode/bin/zen-direct")
        val src = bundledBinary()
        if (!staged.isFile || staged.length() != src.length()) {
            staged.parentFile?.mkdirs()
            src.inputStream().use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            FileLogger.i(TAG, "二进制已镜像（${src.length()} 字节）")
        }
    }

    /** 跑一条命令并收集输出。 */
    private suspend fun exec(command: String): String {
        val sb = StringBuilder()
        withTimeoutOrNull(60_000) {
            commandEngine.runCommandStream(command, timeoutMs = 60_000).collect { event ->
                if (event is CommandEvent.Line) sb.append(event.text).append('\n')
            }
        }
        return sb.toString()
    }
}
