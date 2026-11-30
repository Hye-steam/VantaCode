package com.vantacode.feature.workspace.presentation.component

import com.vantacode.core.platform.DesktopFilePicker

import com.vantacode.core.platform.Intent
import com.vantacode.core.platform.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.vantacode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import com.vantacode.core.ui.AppTextField
import com.vantacode.core.ui.dialogTextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.vantacode.core.platform.LocalDesktopContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vantacode.core.theme.Radius
import com.vantacode.core.theme.Spacing
import com.vantacode.feature.workspace.domain.model.Workspace
import com.vantacode.feature.workspace.domain.model.WorkspaceType
import com.vantacode.feature.workspace.presentation.WorkspaceViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Folder
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.MoreHorizontal
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Trash2
import com.vantacode.core.ui.stringResource
import com.vantacode.core.ui.R
import com.vantacode.core.ui.Strings
import com.vantacode.core.platform.PlatformToast

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceChip(
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean = { false },
    onSwitchConfirmed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val current by viewModel.current.collectAsStateWithLifecycle()
    var showSheet by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(Radius.pill))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable { showSheet = true }
            .padding(horizontal = Spacing.md, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            FeatherIcons.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = current?.name ?: Strings.workspace_select,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Icon(
            FeatherIcons.MoreHorizontal,
            contentDescription = Strings.workspace_switch,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }

    WorkspaceSelectionHost(
        visible = showSheet,
        onDismiss = { showSheet = false },
        viewModel = viewModel,
        hasRunningSessions = hasRunningSessions,
        onSwitchConfirmed = onSwitchConfirmed
    )
}

/**
 * 顶栏的工作区选择图标按钮：点击弹出选择/新建/删除面板。
 */
@Composable
fun WorkspaceIconButton(
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean = { false },
    onSwitchConfirmed: () -> Unit = {},
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp
) {
    var showSheet by remember { mutableStateOf(false) }

    IconButton(
        onClick = { showSheet = true },
        modifier = modifier
    ) {
        Icon(
            FeatherIcons.Folder,
            contentDescription = Strings.workspace_open,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize)
        )
    }

    // 远程工作区路径/默认工作区创建失败提示：消费后清除，避免重复弹 Toast
    val initError by viewModel.initError.collectAsStateWithLifecycle()
    val context = LocalDesktopContext.current
    LaunchedEffect(initError) {
        if (initError != null) {
            PlatformToast.show(initError, true)
            viewModel.consumeInitError()
        }
    }

    WorkspaceSelectionHost(
        visible = showSheet,
        onDismiss = { showSheet = false },
        viewModel = viewModel,
        hasRunningSessions = hasRunningSessions,
        onSwitchConfirmed = onSwitchConfirmed
    )
}

/**
 * 新建会话时选工作区（顶栏 + 号入口）：复用 WorkspaceSelectionHost
 *（工作区列表 + 新建内部工作区 + 添加外部文件夹），选中后在该工作区新建会话。
 * 点当前工作区即在当前工作区新建，不停正在跑的会话；切到别的工作区仍按切换流程确认。
 */
@Composable
fun NewSessionWorkspacePicker(
    visible: Boolean,
    onDismiss: () -> Unit,
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean,
    onSwitchConfirmed: () -> Unit,
    onWorkspaceSelected: (Workspace) -> Unit
) {
    WorkspaceSelectionHost(
        visible = visible,
        onDismiss = onDismiss,
        viewModel = viewModel,
        hasRunningSessions = hasRunningSessions,
        onSwitchConfirmed = onSwitchConfirmed,
        onWorkspaceSelected = onWorkspaceSelected,
        title = Strings.chat_new_session
    )
}

/**
 * 工作区选择面板 + 切换确认弹窗的公共宿主：Chip 与 IconButton 两个入口共用，
 * 有会话运行时切换需先确认（确认回调由调用方执行停止逻辑）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceSelectionHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean,
    onSwitchConfirmed: () -> Unit,
    /** 选中工作区后的额外回调（新建会话入口用：在该工作区新建会话）。 */
    onWorkspaceSelected: ((Workspace) -> Unit)? = null,
    /** 面板标题，默认“工作区”。 */
    title: String = Strings.common_workspace
) {
    val workspaces by viewModel.workspaces.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    val isLocalMode by viewModel.isLocalMode.collectAsStateWithLifecycle()
    val addError by viewModel.addError.collectAsStateWithLifecycle()
    val externalWarningDismissed by viewModel.externalWarningDismissed.collectAsStateWithLifecycle()
    val deleteExternalWorkspaceSessions by viewModel.deleteExternalWorkspaceSessions.collectAsStateWithLifecycle()
    val context = LocalDesktopContext.current
    var pendingWorkspaceSelect by remember { mutableStateOf<Workspace?>(null) }
    var showExternalWarning by remember { mutableStateOf(false) }
    var dontShowExternalWarningAgain by remember { mutableStateOf(false) }

    fun select(ws: Workspace) {
        // 选的就是当前工作区：不算切换，不用停正在跑的会话、不弹确认。
        val isSwitch = ws.name != current?.name
        if (isSwitch && hasRunningSessions()) {
            pendingWorkspaceSelect = ws
        } else {
            if (isSwitch) onSwitchConfirmed()
            viewModel.selectWorkspace(ws.name)
            onWorkspaceSelected?.invoke(ws)
            onDismiss()
        }
    }

    // 添加外部本地工作区失败提示：消费后清除，避免重复弹 Toast
    LaunchedEffect(addError) {
        if (addError != null) {
            PlatformToast.show(addError, true)
            viewModel.consumeAddError()
        }
    }

    // 桌面端目录选择器：选本机目录注册为外部本地工作区
    val pickExternalWorkspace: () -> Unit = {
        val dir = DesktopFilePicker.pickDirectory(title = Strings.workspace_add_external)
        if (dir != null) {
            viewModel.addExternalWorkspace(dir.absolutePath) { created ->
                if (created != null) {
                    PlatformToast.show(Strings.formatted(Strings.workspace_external_added, created.name), true)
                    onDismiss()
                    select(created)
                }
            }
        }
    }

    LaunchedEffect(visible) {
        if (visible) viewModel.refreshAvailability()
    }

    if (visible) {
        WorkspaceSheet(
            title = title,
            workspaces = workspaces,
            current = current,
            isLocalMode = isLocalMode,
            onAddExternal = {
                if (externalWarningDismissed) pickExternalWorkspace()
                else showExternalWarning = true
            },
            onSelect = ::select,
            onCreate = { name ->
                viewModel.createWorkspace(name) { created ->
                    if (created != null) select(created)
                }
            },
            onDelete = { viewModel.deleteWorkspace(it.name) },
            onStopCurrentSessions = onSwitchConfirmed,
            deleteExternalWorkspaceSessions = deleteExternalWorkspaceSessions,
            onDismiss = onDismiss
        )
    }

    if (showExternalWarning) {
        AlertDialog(
            onDismissRequest = { showExternalWarning = false },
            title = { Text(Strings.workspace_external_warning_title) },
            text = {
                Column {
                    Text(Strings.workspace_external_warning_message)
                    Spacer(Modifier.height(Spacing.sm))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dontShowExternalWarningAgain = !dontShowExternalWarningAgain },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = dontShowExternalWarningAgain,
                            onCheckedChange = { dontShowExternalWarningAgain = it }
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(Strings.workspace_external_warning_dont_show_again)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (dontShowExternalWarningAgain) viewModel.setExternalWarningDismissed(true)
                    showExternalWarning = false
                    pickExternalWorkspace()
                }) { Text(Strings.workspace_external_warning_continue) }
            },
            dismissButton = {
                TextButton(onClick = { showExternalWarning = false }) {
                    Text(Strings.common_cancel)
                }
            }
        )
    }

    pendingWorkspaceSelect?.let { ws ->
        AlertDialog(
            onDismissRequest = { pendingWorkspaceSelect = null },
            title = { Text(Strings.workspace_switch) },
            text = { Text(Strings.workspace_switch_confirm) },
            confirmButton = {
                TextButton(onClick = {
                    onSwitchConfirmed()
                    viewModel.selectWorkspace(ws.name)
                    onWorkspaceSelected?.invoke(ws)
                    pendingWorkspaceSelect = null
                    onDismiss()
                }) { Text(Strings.workspace_confirm) }
            },
            dismissButton = {
                TextButton(onClick = { pendingWorkspaceSelect = null }) { Text(Strings.common_cancel) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceSheet(
    title: String = Strings.common_workspace,
    workspaces: List<Workspace>,
    current: Workspace?,
    isLocalMode: Boolean,
    onAddExternal: () -> Unit,
    onSelect: (Workspace) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (Workspace) -> Unit,
    onStopCurrentSessions: () -> Unit,
    deleteExternalWorkspaceSessions: Boolean,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    var showCreateDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Workspace?>(null) }
    val createWorkspaceLabel = stringResource(
        if (isLocalMode) R.string.workspace_new_internal else R.string.workspace_new_workspace
    )

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (isLocalMode) {
                    TextButton(onClick = onAddExternal) {
                        Icon(FeatherIcons.HardDrive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(Strings.workspace_add_external)
                    }
                }
                TextButton(onClick = { showCreateDialog = true }) {
                    Icon(FeatherIcons.Plus, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text(createWorkspaceLabel)
                }
            }

            if (workspaces.isEmpty()) {
                Text(
                    Strings.formatted(Strings.workspace_empty_hint, createWorkspaceLabel),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = Spacing.md)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    items(workspaces, key = { it.name }) { ws ->
                        WorkspaceRow(
                            workspace = ws,
                            selected = ws.name == current?.name,
                            canDelete = workspaces.size > 1,
                            onClick = { onSelect(ws) },
                            onDelete = { pendingDelete = ws }
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateWorkspaceDialog(
            title = createWorkspaceLabel,
            existingNames = workspaces.map { it.name },
            onConfirm = {
                onCreate(it)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    pendingDelete?.let { ws ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(Strings.workspace_delete) },
            text = {
                Text(
                    if (ws.type == WorkspaceType.EXTERNAL_LOCAL) {
                        Strings.formatted(
                            if (deleteExternalWorkspaceSessions) Strings.workspace_external_remove_confirm_sessions
                            else Strings.workspace_external_remove_confirm,
                            ws.name
                        )
                    } else {
                        Strings.formatted(Strings.workspace_delete_confirm, ws.name)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ws.name == current?.name) onStopCurrentSessions()
                    onDelete(ws)
                    pendingDelete = null
                }) { Text(Strings.common_delete, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(Strings.common_cancel) }
            }
        )
    }
}

@Composable
private fun WorkspaceRow(
    workspace: Workspace,
    selected: Boolean,
    canDelete: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val external = workspace.type == WorkspaceType.EXTERNAL_LOCAL
    val disabled = !workspace.available
    val displayPath = when (workspace.type) {
        WorkspaceType.INTERNAL -> "projects/${workspace.name}"
        WorkspaceType.EXTERNAL_LOCAL, WorkspaceType.REMOTE -> workspace.path
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(enabled = !disabled, onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (external) FeatherIcons.HardDrive else FeatherIcons.Folder,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = workspace.name,
                style = MaterialTheme.typography.bodyLarge,
                color = when {
                    disabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                },
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = displayPath,
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    disabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (external && disabled) {
                Text(
                    text = Strings.workspace_external_unavailable_hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (canDelete) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(Radius.sm))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    FeatherIcons.Trash2,
                    contentDescription = Strings.common_delete,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CreateWorkspaceDialog(
    title: String,
    existingNames: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val duplicate = existingNames.any { it.equals(trimmed, ignoreCase = true) }
    val canConfirm = trimmed.isNotEmpty() && !duplicate

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                AppTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = Strings.common_name,
                    placeholder = Strings.workspace_name_hint,
                    isError = duplicate,
                    colors = dialogTextFieldColors()
                )
                if (duplicate) {
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        Strings.workspace_name_exists,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canConfirm, onClick = { onConfirm(trimmed) }) { Text(Strings.common_create) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Strings.common_cancel) }
        }
    )
}
