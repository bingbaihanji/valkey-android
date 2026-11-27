package com.bingbaihanji.valkey.ui.detail.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bingbaihanji.valkey.ui.components.SectionCard

@Composable
fun ListEditor(
    values: List<String>,
    total: Long,
    onPushLeft: (String) -> Unit,
    onPushRight: (String) -> Unit,
    onSet: (Long, String) -> Unit,
    onRemoveValue: (String) -> Unit,
    onLoadMore: () -> Unit,
) {
    var insertAtLeft by remember { mutableStateOf<Boolean?>(null) }
    var editingIndex by remember { mutableStateOf<Long?>(null) }
    var editingValue by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<String?>(null) }

    SectionCard("List 元素") {
        Text(
            text = "元素数：$total（已显示 ${values.size} 项）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { insertAtLeft = true },
                modifier = Modifier.weight(1f),
            ) { Text("左侧插入") }
            OutlinedButton(
                onClick = { insertAtLeft = false },
                modifier = Modifier.weight(1f),
            ) { Text("右侧插入") }
        }
        if (values.isEmpty()) {
            Text(
                text = "暂无元素",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        values.forEachIndexed { index, value ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = index.toString(),
                    modifier = Modifier.width(40.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = value,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = {
                        editingIndex = index.toLong()
                        editingValue = value
                    },
                ) { Text("编辑") }
                TextButton(onClick = { pendingDelete = value }) { Text("删除") }
            }
            HorizontalDivider()
        }
        if (total > values.size.toLong()) {
            OutlinedButton(
                onClick = onLoadMore,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("加载更多") }
        }
    }

    insertAtLeft?.let { left ->
        ListInsertDialog(
            title = if (left) "左侧插入" else "右侧插入",
            onDismiss = { insertAtLeft = null },
            onConfirm = { value ->
                insertAtLeft = null
                if (left) onPushLeft(value) else onPushRight(value)
            },
        )
    }
    editingIndex?.let { index ->
        ListEditDialog(
            index = index,
            initialValue = editingValue,
            onDismiss = { editingIndex = null },
            onConfirm = { value ->
                editingIndex = null
                onSet(index, value)
            },
        )
    }
    pendingDelete?.let { value ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除元素") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("将删除列表中第一个匹配的值：")
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "该操作不可恢复。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onRemoveValue(value)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ListInsertDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("插入值") },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isBlank()) {
                        error = "插入值不能为空"
                    } else {
                        onConfirm(text)
                    }
                },
            ) { Text("插入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun ListEditDialog(
    index: Long,
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改索引 $index") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("值") },
                    minLines = 2,
                    maxLines = 6,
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
                    text = "通过 LSET 按索引修改该元素。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isBlank()) {
                        error = "值不能为空"
                    } else {
                        onConfirm(text)
                    }
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
