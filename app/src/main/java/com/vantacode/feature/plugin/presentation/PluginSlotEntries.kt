package com.vantacode.feature.plugin.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vantacode.feature.plugin.domain.PluginUiEntry
import com.vantacode.feature.plugin.domain.PluginUiEntryKind

/**
 * 按槽位渲染插件入口行。
 *
 * 宿主只认 [PluginUiSlots] 里那组固定槽位，插件把入口声明在哪就挂在哪，
 * 不能自定位置。点开页面的条目会全屏展示插件页，动作条目直接调 runtime。
 *
 * [iconFor] 由调用方给图标映射：不同宿主界面的图标集不一样，
 * 这里不硬编码某一套。
 */
@Composable
fun PluginSlotRows(
    entries: List<PluginUiEntry>,
    pluginsViewModel: PluginsViewModel,
    iconFor: (String) -> ImageVector,
    modifier: Modifier = Modifier,
    onEntryClick: ((PluginUiEntry) -> Unit)? = null
) {
    if (entries.isEmpty()) return
    val languageTag = currentLanguageTag()
    var opened by remember { mutableStateOf<PluginUiEntry?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        entries.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        opened = entry
                        onEntryClick?.invoke(entry)
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = iconFor(entry.icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.title.resolve(languageTag),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    // 页面型入口：全屏展示插件页。动作型入口由 runtime 处理，不走这里。
    val page = opened?.page
    if (page != null) {
        PluginPageHost(
            page = page,
            languageTag = languageTag,
            pluginsViewModel = pluginsViewModel,
            onClose = { opened = null }
        )
    }
}

/**
 * 聊天顶栏菜单里的插件入口。
 *
 * 菜单项比设置页窄，只保留图标 + 标题，点了铺满整屏——菜单本身在弹层里，
 * 原地展开插件页会把弹层撑变形。
 */
@Composable
fun PluginSlotMenuItems(
    entries: List<PluginUiEntry>,
    pluginsViewModel: PluginsViewModel,
    iconFor: (String) -> ImageVector,
    onDismissMenu: () -> Unit
) {
    if (entries.isEmpty()) return
    val languageTag = currentLanguageTag()
    var opened by remember { mutableStateOf<PluginUiEntry?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        entries.filter { it.kind == PluginUiEntryKind.PAGE }.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismissMenu()
                        opened = entry
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = iconFor(entry.icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = entry.title.resolve(languageTag),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    val page = opened?.page
    if (page != null) {
        PluginPageHost(
            page = page,
            languageTag = languageTag,
            pluginsViewModel = pluginsViewModel,
            onClose = { opened = null }
        )
    }
}
