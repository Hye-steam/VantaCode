package com.vantacode.feature.settings.data.repository

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vantacode.core.datastore.preferencesCorruptionHandler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val Context.backgroundDataStore by preferencesDataStore(
    name = "background_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 全局自定义背景：图片文件拷贝到应用私有目录持久化（不依赖 content URI 授权），
 * 透明度、路径与种类存 DataStore。路径为 null 表示未设置背景。
 */
@Singleton
class BackgroundSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    enum class Kind { IMAGE, GIF, MP4 }

    companion object {
        const val DEFAULT_ALPHA = 0.15f
        /** 顶层水印模式下透明度上限：超过会盖住文字影响可读性。 */
        const val MAX_ALPHA = 0.2f
        /** 最小透明度：0 表示完全透明（背景不可见）。 */
        const val MIN_ALPHA = 0f

        /**
         * 内置背景的标记前缀。
         *
         * 存 `asset://backgrounds/default_bg.mp4` 而不是真实路径，
         * 播放时直接从 APK 的 assets 读，不再往私有目录拷一份（那个副本 18MB）。
         */
        const val ASSET_PREFIX = "asset://"
        const val DEFAULT_BG_ASSET = "backgrounds/default_bg.mp4"
        private val IMAGE_PATH_KEY = stringPreferencesKey("background_image_path")
        private val IMAGE_KIND_KEY = stringPreferencesKey("background_image_kind")
        private val ALPHA_KEY = floatPreferencesKey("background_alpha")

        /** 把 UI 百分比（0~100）线性映射为实际透明度（0~MAX_ALPHA）。 */
        fun sliderToAlpha(percent: Float): Float =
            MAX_ALPHA * (percent / 100f).coerceIn(0f, 1f)

        /** 把实际透明度反映射为 UI 百分比（0~100）。 */
        fun alphaToSlider(alpha: Float): Float =
            (alpha / MAX_ALPHA).coerceIn(0f, 1f) * 100f

        /** MIME → 背景种类 */
        fun mimeToKind(mime: String?): Kind = when (mime?.lowercase()) {
            "image/gif" -> Kind.GIF
            "video/mp4" -> Kind.MP4
            else -> Kind.IMAGE
        }
    }

    /** 当前背景文件绝对路径；null 表示未设置背景。 */
    val imagePathFlow: Flow<String?> = context.backgroundDataStore.data.map { it[IMAGE_PATH_KEY] }

    /** 当前背景种类，不传默认 IMAGE。 */
    val backgroundKindFlow: Flow<Kind> = context.backgroundDataStore.data.map {
        Kind.valueOf(it[IMAGE_KIND_KEY] ?: "IMAGE")
    }

    /** 背景图不透明度（0.05~0.2，顶层水印保证文字可读性）。 */
    val alphaFlow: Flow<Float> = context.backgroundDataStore.data.map {
        (it[ALPHA_KEY] ?: DEFAULT_ALPHA).coerceIn(MIN_ALPHA, MAX_ALPHA)
    }

    /**
     * 选择新背景：把 [uri] 拷贝到私有目录 backgrounds/ 后替换旧图，并记录种类。
     * 先写新文件成功再更新 DataStore，失败时旧背景保持不变。
     */
    suspend fun setBackgroundImage(uri: Uri, mime: String?) {
        val extension = extensionFor(uri, mime)
        val target = File(context.filesDir, "backgrounds/bg_${System.currentTimeMillis()}.$extension")
        target.parentFile?.mkdirs()
        val copied = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target.length() > 0
            }.getOrDefault(false)
        }
        if (!copied) return
        val oldPath = context.backgroundDataStore.data.first()[IMAGE_PATH_KEY]
        context.backgroundDataStore.edit {
            it[IMAGE_PATH_KEY] = target.absolutePath
            it[IMAGE_KIND_KEY] = mimeToKind(mime).name
        }
        // 旧值是 asset:// 标记时它不是文件， delete() 本身无害，
        // 但显式挡一下避免以后改成按路径拼文件时误删
        oldPath?.takeIf { !it.startsWith(ASSET_PREFIX) }?.let { runCatching { File(it).delete() } }
    }

    /** 移除背景：删图片文件并清路径与种类。 */
    suspend fun clearBackground() {
        val oldPath = context.backgroundDataStore.data.first()[IMAGE_PATH_KEY]
        context.backgroundDataStore.edit {
            it.remove(IMAGE_PATH_KEY)
            it.remove(IMAGE_KIND_KEY)
        }
        oldPath?.takeIf { !it.startsWith(ASSET_PREFIX) }?.let { runCatching { File(it).delete() } }
    }

    suspend fun setBackgroundAlpha(alpha: Float) {
        context.backgroundDataStore.edit {
            it[ALPHA_KEY] = alpha.coerceIn(MIN_ALPHA, MAX_ALPHA)
        }
    }

    /**
     * 首启/缺文件时确保默认背景就位。
     *
     * 内置背景不再拷贝到私有目录，只在 DataStore 里记一个 `asset://` 标记，
     * 播放时直接从 APK 读。旧版本拷过一份 `files/backgrounds/default_bg.mp4`
     * （18MB），升级后要顺手删掉，否则空间白省。
     */
    suspend fun ensureDefaultBackground() {
        val currentPath = context.backgroundDataStore.data.first()[IMAGE_PATH_KEY]

        // 旧版拷出来的副本：无论当前用的是内置还是自定义，都该清理。
        // 它只会在「用户从未换过背景」的机器上存在，删错的可能性很低，
        // 但仍然只删这一固定文件名，不碰用户自选背景（bg_<时间戳>.*）。
        runCatching {
            val legacy = File(context.filesDir, DEFAULT_BG_ASSET)
            if (legacy.exists()) legacy.delete()
        }

        // 已有自定义背景（路径不是 asset:// 标记，且文件还在）就保留用户的选择
        if (currentPath != null && !currentPath.startsWith(ASSET_PREFIX) && File(currentPath).exists()) {
            return
        }
        if (currentPath != null && currentPath.startsWith(ASSET_PREFIX)) return

        context.backgroundDataStore.edit {
            it[IMAGE_PATH_KEY] = ASSET_PREFIX + DEFAULT_BG_ASSET
            it[IMAGE_KIND_KEY] = Kind.MP4.name
        }
    }

    private fun extensionFor(uri: Uri, mime: String?): String = when (mime?.lowercase()) {
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "video/mp4" -> "mp4"
        else -> "jpg"
    }
}
