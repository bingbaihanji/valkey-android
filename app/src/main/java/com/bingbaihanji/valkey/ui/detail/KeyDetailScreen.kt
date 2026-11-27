package com.bingbaihanji.valkey.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.ui.components.InfoRow
import com.bingbaihanji.valkey.ui.components.SectionCard
import com.bingbaihanji.valkey.ui.detail.editors.HashEditor
import com.bingbaihanji.valkey.ui.detail.editors.ListEditor
import com.bingbaihanji.valkey.ui.detail.editors.SetEditor
import com.bingbaihanji.valkey.ui.detail.editors.StringEditor
import com.bingbaihanji.valkey.ui.detail.editors.ZSetEditor
import com.bingbaihanji.valkey.util.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyDetailScreen(
    container: AppContainer,
    db: Int,
    key: String,
    onBack: () -> Unit,
) {
    val factory = remember(container, db, key) {
        KeyDetailViewModelFactory(container, db, key)
    }
    val viewModel: KeyDetailViewModel = viewModel(factory = factory)
    val state by viewModel.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var menuExpanded by remember { mutableStateOf(false) }
    var showTtlDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(viewModel) {
        viewModel.deleted.collect { onBack() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.keyName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        TypeBadge(state.type)
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::reload,
                        enabled = !state.loading,
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多操作")
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("刷新") },
                                onClick = {
                                    menuExpanded = false
                                    viewModel.reload()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("重命名") },
                                enabled = !state.loading,
                                onClick = {
                                    menuExpanded = false
                                    showRenameDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("删除") },
                                enabled = !state.loading,
                                onClick = {
                                    menuExpanded = false
                                    showDeleteDialog = true
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                state.loading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )

                state.error != null -> ErrorPane(
                    error = state.error.orEmpty(),
                    onBack = onBack,
                    onReload = viewModel::reload,
                )

                else -> DetailContent(
                    state = state,
                    viewModel = viewModel,
                    onSetTtl = { showTtlDialog = true },
                )
            }
        }
    }

    if (showTtlDialog) {
        TtlDialog(
            currentTtl = state.ttlSeconds,
            onDismiss = { showTtlDialog = false },
            onConfirm = { seconds ->
                showTtlDialog = false
                viewModel.setTtl(seconds)
            },
        )
    }
    if (showRenameDialog) {
        RenameDialog(
            currentKey = state.keyName,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newKey ->
                showRenameDialog = false
                viewModel.rename(newKey)
            },
        )
    }
    if (showDeleteDialog) {
        DeleteDialog(
            keyName = state.keyName,
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                viewModel.deleteKey()
            },
        )
    }
}

@Composable
private fun TypeBadge(type: KeyType) {
    val color = when (type) {
        KeyType.STRING -> MaterialTheme.colorScheme.primary
        KeyType.HASH -> MaterialTheme.colorScheme.tertiary
        KeyType.LIST -> MaterialTheme.colorScheme.secondary
        KeyType.SET -> MaterialTheme.colorScheme.primary
        KeyType.ZSET -> MaterialTheme.colorScheme.tertiary
        KeyType.STREAM -> MaterialTheme.colorScheme.secondary
        KeyType.NONE -> MaterialTheme.colorScheme.error
        KeyType.OTHER -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = type.label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ErrorPane(
    error: String,
    onBack: () -> Unit,
    onReload: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard("无法加载该键") {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onBack) { Text("返回") }
                OutlinedButton(onClick = onReload) { Text("刷新") }
            }
        }
    }
}

@Composable
private fun DetailContent(
    state: KeyDetailUiState,
    viewModel: KeyDetailViewModel,
    onSetTtl: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MetaCard(
            state = state,
            onSetTtl = onSetTtl,
            onRemoveTtl = viewModel::persistTtl,
        )
        when (state.type) {
            KeyType.STRING -> StringEditor(
                value = state.stringValue,
                length = state.stringLength,
                onSave = viewModel::saveString,
            )

            KeyType.HASH -> HashEditor(
                entries = state.hashEntries,
                total = state.hashTotal,
                onAdd = viewModel::hashAdd,
                onUpdate = viewModel::hashUpdate,
                onDelete = viewModel::hashDelete,
            )

            KeyType.LIST -> ListEditor(
                values = state.listValues,
                total = state.listTotal,
                onPushLeft = { value -> viewModel.listPush(value, left = true) },
                onPushRight = { value -> viewModel.listPush(value, left = false) },
                onSet = viewModel::listSet,
                onRemoveValue = viewModel::listRemoveValue,
                onLoadMore = viewModel::loadMoreList,
            )

            KeyType.SET -> SetEditor(
                members = state.setMembers,
                total = state.setTotal,
                onAdd = viewModel::setAdd,
                onRemove = viewModel::setDelete,
            )

            KeyType.ZSET -> ZSetEditor(
                entries = state.zsetEntries,
                total = state.zsetTotal,
                onAdd = viewModel::zsetAdd,
                onRemove = viewModel::zsetDelete,
            )

            KeyType.STREAM, KeyType.OTHER -> SectionCard("暂不支持编辑") {
                Text(
                    text = "该类型暂不支持表单编辑，可删除整个键。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "如需修改 ${state.type.label} 类型的数据，请使用外部客户端。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            KeyType.NONE -> Unit
        }
    }
}

@Composable
private fun MetaCard(
    state: KeyDetailUiState,
    onSetTtl: () -> Unit,
    onRemoveTtl: () -> Unit,
) {
    SectionCard("概览") {
        InfoRow("类型", state.type.label)
        InfoRow(totalLabel(state.type), totalValue(state))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "TTL",
                modifier = Modifier.width(96.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = Formatters.ttl(state.ttlSeconds),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSetTtl) { Text("设置过期") }
            OutlinedButton(
                onClick = onRemoveTtl,
                enabled = state.ttlSeconds >= 0,
            ) { Text("移除过期") }
        }
    }
}

private fun totalLabel(type: KeyType): String = when (type) {
    KeyType.STRING -> "STRLEN"
    KeyType.HASH -> "HLEN"
    KeyType.LIST -> "LLEN"
    KeyType.SET -> "SCARD"
    KeyType.ZSET -> "ZCARD"
    else -> "数量"
}

private fun totalValue(state: KeyDetailUiState): String = when (state.type) {
    KeyType.STRING -> state.stringLength.toString()
    KeyType.HASH -> state.hashTotal.toString()
    KeyType.LIST -> state.listTotal.toString()
    KeyType.SET -> state.setTotal.toString()
    KeyType.ZSET -> state.zsetTotal.toString()
    else -> "—"
}

@Composable
private fun TtlDialog(
    currentTtl: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    var text by remember { mutableStateOf(if (currentTtl > 0) currentTtl.toString() else "") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置过期时间") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { raw ->
                        text = raw.filter { it.isDigit() }.take(10)
                        error = null
                    },
                    label = { Text("过期秒数") },
                    singleLine = true,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(60L, 300L, 3600L).forEach { seconds ->
                        OutlinedButton(
                            onClick = {
                                text = seconds.toString()
                                error = null
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text("${seconds}秒") }
                    }
                }
                Text(
                    text = "设置后键将在指定秒数后自动删除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val seconds = text.toLongOrNull()
                    if (seconds == null || seconds <= 0) {
                        error = "请输入大于 0 的整数秒数"
                    } else {
                        onConfirm(seconds)
                    }
                },
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun RenameDialog(
    currentKey: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(currentKey) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名键") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("新键名") },
                    singleLine = true,
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = "重命名会保留键的值与 TTL；若目标键名已存在，其内容将被覆盖。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when {
                        text.isBlank() -> error = "新键名不能为空"
                        text == currentKey -> error = "新键名与原键名相同"
                        else -> onConfirm(text)
                    }
                },
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DeleteDialog(
    keyName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除键") },
        text = {
            Text("将永久删除键「$keyName」，此操作不可恢复。")
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text("删除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
