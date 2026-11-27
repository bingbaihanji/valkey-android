package com.bingbaihanji.valkey.ui.detail.editors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.bingbaihanji.valkey.data.model.ZEntry
import com.bingbaihanji.valkey.ui.components.SectionCard

@Composable
fun ZSetEditor(
    entries: List<ZEntry>,
    total: Long,
    onAdd: (String, Double) -> Unit,
    onRemove: (String) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }

    SectionCard("ZSet 成员") {
        Text(
            text = "成员数：$total",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (total > entries.size.toLong()) {
            Text(
                text = "仅显示前 ${entries.size} 项（共 $total）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entries.isEmpty()) {
            Text(
                text = "暂无成员",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        entries.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.member,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "分数：${entry.score}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onRemove(entry.member) }) { Text("删除") }
            }
            HorizontalDivider()
        }
        Button(
            onClick = { showDialog = true },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("添加 / 更新成员") }
    }

    if (showDialog) {
        ZSetAddDialog(
            onDismiss = { showDialog = false },
            onConfirm = { member, score ->
                showDialog = false
                onAdd(member, score)
            },
        )
    }
}

@Composable
private fun ZSetAddDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, Double) -> Unit,
) {
    var member by remember { mutableStateOf("") }
    var scoreText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加或更新成员") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = member,
                    onValueChange = {
                        member = it
                        error = null
                    },
                    label = { Text("成员") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = scoreText,
                    onValueChange = {
                        scoreText = it
                        error = null
                    },
                    label = { Text("分数") },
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
                    text = "同一成员再次保存会更新分数（ZADD）。分数需为 Double，可正可负。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val score = scoreText.trim().toDoubleOrNull()
                    when {
                        member.isBlank() -> error = "成员不能为空"
                        score == null || score.isNaN() || score.isInfinite() ->
                            error = "分数必须是有效数字"

                        else -> onConfirm(member, score)
                    }
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
