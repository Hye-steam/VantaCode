package com.vantacode.feature.settings.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vantacode.feature.agent.domain.memory.Memory
import com.vantacode.feature.agent.domain.memory.MemoryScope

/**
 * 记忆设置分区。
 *
 * 分全局和项目两块，因为它们的生效范围完全不同：
 * 全局记忆跨所有项目注入，项目记忆只在那一个项目里生效，同名时项目级覆盖全局级。
 * 混在一个列表里用户分不清哪条会在哪个项目起作用。
 */
@Composable
internal fun MemorySection(
    globalMemories: List<Memory>,
    projectMemories: List<Memory>,
    projectRoot: String?,
    loading: Boolean,
    message: String?,
    onSave: (String, String, String, MemoryScope) -> Unit,
    onDelete: (String, MemoryScope) -> Unit,
    onClearMessage: () -> Unit
) {
    // 正在编辑的记忆：null 表示不在编辑态
    var editing by remember { mutableStateOf<Memory?>(null) }
    var creatingScope by remember { mutableStateOf<MemoryScope?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    text = "记忆会注入到每次对话的系统提示词里，用来记住长期偏好和项目约定。" +
                        "全局记忆对所有项目生效，项目记忆只在对应项目里生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            // ---------- 全局 ----------
            item { MemoryGroupHeader(title = "全局", count = globalMemories.size, onAdd = { creatingScope = MemoryScope.GLOBAL }) }
            if (globalMemories.isEmpty() && !loading) {
                item { MemoryEmptyHint("还没有全局记忆") }
            }
            items(globalMemories, key = { "g-${it.name}" }) { memory ->
                MemoryRow(
                    memory = memory,
                    onClick = { editing = memory },
                    onDelete = { onDelete(memory.name, MemoryScope.GLOBAL) }
                )
            }

            // ---------- 项目 ----------
            item {
                Spacer(Modifier.height(12.dp))
                MemoryGroupHeader(
                    title = "项目",
                    count = projectMemories.size,
                    enabled = projectRoot != null,
                    onAdd = { creatingScope = MemoryScope.PROJECT }
                )
            }
            if (projectRoot == null) {
                item { MemoryEmptyHint("没有可用项目，先打开一个工作区") }
            } else {
                item {
                    Text(
                        text = projectRoot,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
                if (projectMemories.isEmpty() && !loading) {
                    item { MemoryEmptyHint("这个项目还没有专属记忆") }
                }
                items(projectMemories, key = { "p-${it.name}" }) { memory ->
                    MemoryRow(
                        memory = memory,
                        onClick = { editing = memory },
                        onDelete = { onDelete(memory.name, MemoryScope.PROJECT) }
                    )
                }
            }
        }
    }

    // 编辑 / 新建对话框
    val target = editing
    val createFor = creatingScope
    if (target != null) {
        MemoryEditorDialog(
            initialName = target.name,
            initialDescription = target.description,
            initialContent = target.content,
            scope = target.scope,
            nameEditable = false,
            onDismiss = { editing = null },
            onSave = { name, desc, content ->
                onSave(name, desc, content, target.scope)
                editing = null
            }
        )
    } else if (createFor != null) {
        MemoryEditorDialog(
            initialName = "",
            initialDescription = "",
            initialContent = "",
            scope = createFor,
            nameEditable = true,
            onDismiss = { creatingScope = null },
            onSave = { name, desc, content ->
                onSave(name, desc, content, createFor)
                creatingScope = null
            }
        )
    }

    // 操作结果提示
    if (message != null) {
        AlertDialog(
            onDismissRequest = onClearMessage,
            confirmButton = { TextButton(onClick = onClearMessage) { Text("好") } },
            text = { Text(message) }
        )
    }
}

@Composable
private fun MemoryGroupHeader(
    title: String,
    count: Int,
    enabled: Boolean = true,
    onAdd: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "$count",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onAdd, enabled = enabled) { Text("新建") }
    }
}

@Composable
private fun MemoryEmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
    )
}

@Composable
private fun MemoryRow(
    memory: Memory,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = memory.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                if (memory.description.isNotBlank()) {
                    Text(
                        text = memory.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButton(onClick = onDelete) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/**
 * 记忆编辑对话框。
 *
 * [nameEditable] 为 false 时不显示名称输入框：改名等于换文件，
 * 对已有记忆来说更像「删一条再建一条」，容易让用户误以为改的是内容。
 */
@Composable
private fun MemoryEditorDialog(
    initialName: String,
    initialDescription: String,
    initialContent: String,
    scope: MemoryScope,
    nameEditable: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf(initialDescription) }
    var content by remember { mutableStateOf(initialContent) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = when {
                    nameEditable -> "新建${scopeLabel(scope)}记忆"
                    else -> "编辑「$initialName」"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (nameEditable) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("名称") },
                        placeholder = { Text("如 conventions") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("一句话摘要") },
                    placeholder = { Text("会出现在系统提示词的记忆清单里") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("正文（Markdown）") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, description, content) },
                enabled = name.isNotBlank()
            ) { Text("保存") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun scopeLabel(scope: MemoryScope): String =
    if (scope == MemoryScope.GLOBAL) "全局" else "项目"
