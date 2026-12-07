package com.vantacode.feature.agent.data.opencode

import android.content.Context
import com.vantacode.core.util.FileLogger
import com.vantacode.feature.agent.domain.container.LinuxContainerEngine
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

/**
 * 内置的 OpenCode 免费模型网关。
 *
 * 二进制是 Go 静态可执行文件，以 libzen-direct.so 的名义放进 jniLibs 随 APK 分发，
 * 安装后位于 nativeLibraryDir。容器看不到 /data/app，所以先镜像一份到 files/aicode/bin
 * （那个目录绑定为容器里的 /root/.aicode，两侧是同一个文件）。
 *
 * 用 startStdioProcess 而不是 runCommandStream：
 * 后者是「跑一条命令等它结束」，命令一结束 PRoot 就退出，而 PRoot 带 --kill-on-exit，
 * 会把网关一起级联杀掉（实测存活约 50 秒）。startStdioProcess 返回一个宿主持有的
 * Process，PRoot 常驻不退出，网关才能一直活着——插件进程用的也是这条路。
 *
 * 为什么不在 App 进程里直接 ProcessBuilder：
 * App 原生进程拿不到容器的 /etc/resolv.conf，Go 的 net 包退化成查 [::1]:53，
 * 连不上 opencode.ai。容器内的进程走 PRoot 网络环境，DNS 正常。
 */
@Singleton
class OpenCodeGateway @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: LinuxContainerEngine
) {
    companion object {
        private const val TAG = "OpenCodeGateway"
        const val PORT = 18081
        const val BASE_URL = "http://127.0.0.1:$PORT/v1"
        /** 客户端占位密钥：上游不校验，但 OpenAI 兼容客户端通常要求非空。 */
        const val PLACEHOLDER_KEY = "opencode-free-local"

        private const val BIN_NAME = "libzen-direct.so"
        private const val CONTAINER_BIN = "/root/.aicode/bin/zen-direct"
        private const val CONTAINER_DIR = "/root/.aicode/opencode-gateway"

        /** 只有 arm64 打包了这个二进制。 */
        fun supported(): Boolean = android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var watchJob: Job? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private fun bundledBinary(): File = File(context.applicationInfo.nativeLibraryDir, BIN_NAME)

    fun available(): Boolean = supported() && bundledBinary().isFile

    fun start() {
        if (!available()) {
            _lastError.value = if (!supported()) "当前架构不支持（需要 arm64）" else "网关二进制缺失"
            return
        }
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            while (isActive) {
                val p = process
                if (p == null || !p.isAlive) {
                    launchServer()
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
        runCatching { process?.destroy() }
        process = null
        _running.value = false
    }

    /**
     * 启动网关并持有进程引用。
     *
     * 只要这个 Process 被持有，PRoot 就不会退出，网关也就不会被 --kill-on-exit 回收。
     */
    private suspend fun launchServer() {
        try {
            stageBinary()
            // 工作目录不存在时网关会在错误的地方落文件，先建好
            File(context.filesDir, "aicode/opencode-gateway").mkdirs()
            val proc = engine.startStdioProcess(
                // 用 sh 包一层：即使 App 侧 setExecutable 没生效（fuse 挂载可能忽略），
                // 容器里再 chmod 一次再 exec，避免 Permission denied 静默失败。
                program = "/bin/sh",
                programArgs = listOf("-c", "chmod 700 $CONTAINER_BIN && exec $CONTAINER_BIN"),
                projectPath = null,
                extraEnv = mapOf(
                    "PORT" to PORT.toString(),
                    "DIRECT_DIAG" to "0",
                    "DIRECT_FRESH_PER_TURN" to "0",
                    "SHIM_SESSION_FILE" to "$CONTAINER_DIR/shim_sessions.json",
                    "LOG_MAX_MB" to "50",
                    "LOG_KEEP_DAYS" to "3"
                ),
                workingDir = CONTAINER_DIR
            )
            process = proc
            _lastError.value = null
            FileLogger.i(TAG, "网关进程已拉起")

            // 消费 stderr，否则管道写满会阻塞网关
            scope.launch {
                runCatching {
                    proc.errorStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.contains("listening", true)) _running.value = true
                        }
                    }
                }
            }
            // stdout 同样要读掉
            scope.launch {
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { } }
                }
            }
        } catch (e: Exception) {
            _lastError.value = e.message ?: "启动失败"
            FileLogger.w(TAG, "网关启动失败", e)
            // 同时落到网关自己的目录：用户能直接看到原因，
            // 不用靠 stat 看 ctime 反推（上次就是这么才查出来的）。
            runCatching {
                val dir = File(context.filesDir, "aicode/opencode-gateway")
                dir.mkdirs()
                File(dir, "launch-error.log").appendText(
                    "[${System.currentTimeMillis()}] ${e.javaClass.simpleName}: ${e.message}\n"
                )
            }
            process = null
            _running.value = false
        }
    }

    /**
     * 把二进制镜像到 files/aicode/bin。
     *
     * 必须是 files/aicode 而不是 files/bin——绑到容器里的是前者，
     * 写到 files/bin 容器根本看不到（踩过一次）。
     */
    private suspend fun stageBinary() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val staged = File(context.filesDir, "aicode/bin/zen-direct")
        val src = bundledBinary()
        if (!staged.isFile || staged.length() != src.length()) {
            staged.parentFile?.mkdirs()
            src.inputStream().use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            FileLogger.i(TAG, "二进制已镜像（${src.length()} 字节）")
        }
        // 必须显式加执行位：FileOutputStream 建出来的文件是 600，
        // 没有 x 位 exec 会直接 Permission denied。
        // 同一台机器上旧版本曾手动 chmod 过所以看不出问题，全新安装必现。
        if (!staged.canExecute()) {
            val ok = staged.setExecutable(true, false)
            FileLogger.i(TAG, "设置执行位：$ok")
            if (!ok) {
                throw IllegalStateException("无法给 ${staged.absolutePath} 加执行位")
            }
        }
    }
}
