package com.vantacode.feature.agent.data.opencode

import android.content.Context
import com.vantacode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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
 * 二进制是 Go 静态可执行文件，以 libzen-direct.so 的名义放在 jniLibs，
 * 安装后由系统解压到 nativeLibraryDir——那是 App 目录里唯一允许 execve 的位置，
 * filesDir 在 targetSdk 29+ 会被 W^X 拒绝。所以这里不需要 root，也不需要 PRoot。
 *
 * 上游（zen-direct）空闲约 30 秒会自行退出，所以必须有守护：检测到进程没了就重启，
 * 直到 stop() 被调用。
 */
@Singleton
class OpenCodeGateway @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "OpenCodeGateway"
        const val PORT = 18081
        const val BASE_URL = "http://127.0.0.1:$PORT/v1"
        /** 客户端占位密钥：上游不校验，但 OpenAI 兼容客户端通常要求非空。 */
        const val PLACEHOLDER_KEY = "opencode-free-local"

        private const val BIN_NAME = "libzen-direct.so"

        /** 只有 arm64 打包了这个二进制；其他 ABI 上功能不可用。 */
        fun supported(): Boolean = android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var watchJob: Job? = null
    private val starting = AtomicBoolean(false)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** 二进制路径：系统解压后的 nativeLibraryDir 下。 */
    fun binaryFile(): File = File(context.applicationInfo.nativeLibraryDir, BIN_NAME)

    /** 数据目录：上游会在这里写 shim_sessions.json / 日志。 */
    private fun dataDir(): File = File(context.filesDir, "opencode-gateway").apply { mkdirs() }

    fun available(): Boolean = supported() && binaryFile().isFile

    /** 启动并开始守护。重复调用是安全的。 */
    fun start() {
        if (!available()) {
            _lastError.value = if (!supported()) "当前架构不支持（需要 arm64）" else "网关二进制缺失"
            return
        }
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            while (isActive) {
                if (process?.isAlive != true) {
                    spawn()
                }
                // 上游空闲会自停，30 秒检查一次足够；进程活着就不打扰
                delay(15_000)
            }
        }
    }

    /** 停止守护并杀掉进程。 */
    fun stop() {
        watchJob?.cancel()
        watchJob = null
        process?.let { runCatching { it.destroy() } }
        process = null
        _running.value = false
    }

    private fun spawn() {
        if (!starting.compareAndSet(false, true)) return
        try {
            val bin = binaryFile()
            if (!bin.canExecute()) runCatching { bin.setExecutable(true) }
            val pb = ProcessBuilder(bin.absolutePath)
                .directory(dataDir())
                .redirectErrorStream(true)
            pb.environment().apply {
                put("PORT", PORT.toString())
                // 与插件里的启动参数保持一致
                put("DIRECT_DIAG", "0")
                put("DIRECT_FRESH_PER_TURN", "0")
                put("SHIM_SESSION_FILE", File(dataDir(), "shim_sessions.json").absolutePath)
                put("LOG_MAX_MB", "50")
                put("LOG_KEEP_DAYS", "3")
                put("HOME", dataDir().absolutePath)
                put("TMPDIR", context.cacheDir.absolutePath)
            }
            val proc = pb.start()
            process = proc
            _running.value = true
            _lastError.value = null
            val pid = runCatching { proc.pid() }.getOrNull()
            FileLogger.i(TAG, "网关已启动 pid=${pid ?: -1}")

            // 读走输出，否则缓冲区满了会卡住进程
            scope.launch {
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.contains("listening", true)) _running.value = true
                        }
                    }
                }
                if (process === proc) {
                    _running.value = false
                    process = null
                }
            }
        } catch (e: Exception) {
            _lastError.value = e.message ?: "启动失败"
            FileLogger.w(TAG, "网关启动失败", e)
        } finally {
            starting.set(false)
        }
    }
}
