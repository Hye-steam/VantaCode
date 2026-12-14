package com.vantacode.feature.plugin.domain

/**
 * 插件执行后端声明的工作区发现策略取值。
 *
 * 插件清单里写字符串（`scan` / `register` / `hybrid`），
 * 这里集中放合法值，避免各处硬编码字符串拼错。
 */
object PluginBackendDiscoveryModes {
    const val SCAN = "scan"
    const val REGISTER = "register"
    const val HYBRID = "hybrid"

    val ALL = setOf(SCAN, REGISTER, HYBRID)
}

/**
 * 插件执行后端声明的项目级配置存放位置。
 *
 * `workspace` 放工作区自己的 `.aicode` 目录（跟随项目走）；
 * `app_private` 放 App 私有目录（项目可能是只读的，写不进去）。
 */
object PluginBackendConfigLocations {
    const val WORKSPACE_DIR = "workspace"
    const val APP_PRIVATE_DIR = "app_private"

    val ALL = setOf(WORKSPACE_DIR, APP_PRIVATE_DIR)
}
