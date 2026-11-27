package com.bingbaihanji.valkey.ui.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.ui.components.ChoiceField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewKeyDialog(
    onDismiss: () -> Unit,
    onCreate: (NewKeyInput) -> Unit,
) {
    val editableTypes = remember { KeyType.entries.filter { it.editable } }
    var selectedType by remember { mutableStateOf(KeyType.STRING) }
    var keyText by remember { mutableStateOf("") }
    var valueText by remember { mutableStateOf("") }
    var fieldText by remember { mutableStateOf("") }
    var scoreText by remember { mutableStateOf("0") }
    var ttlText by remember { mutableStateOf("") }

    val canCreate = keyText.isNotBlank() &&
        when (selectedType) {
            KeyType.STRING, KeyType.STREAM, KeyType.NONE, KeyType.OTHER -> true
            KeyType.HASH -> fieldText.isNotBlank()
            KeyType.LIST, KeyType.SET, KeyType.ZSET -> valueText.isNotBlank()
        } &&
        (selectedType != KeyType.ZSET || scoreText.toDoubleOrNull() != null)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建键") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceField(
                    label = "类型",
                    options = editableTypes.map { it.label },
                    value = selectedType.label,
                    onSelect = { label ->
                        selectedType = editableTypes.first { it.label == label }
                    },
                )
                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it },
                    label = { Text("键名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                when (selectedType) {
                    KeyType.STRING -> ValueField(
                        label = "值",
                        value = valueText,
                        onValueChange = { valueText = it },
                    )

                    KeyType.HASH -> {
                        OutlinedTextField(
                            value = fieldText,
                            onValueChange = { fieldText = it },
                            label = { Text("字段名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ValueField(
                            label = "字段值",
                            value = valueText,
                            onValueChange = { valueText = it },
                        )
                    }

                    KeyType.LIST -> ValueField(
                        label = "值（首个元素）",
                        value = valueText,
                        onValueChange = { valueText = it },
                    )

                    KeyType.SET -> OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it },
                        label = { Text("成员（首个元素）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    KeyType.ZSET -> {
                        OutlinedTextField(
                            value = valueText,
                            onValueChange = { valueText = it },
                            label = { Text("成员（首个元素）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = scoreText,
                            onValueChange = { raw ->
                                scoreText = raw.filter { it.isDigit() || it == '.' || it == '-' }
                            },
                            label = { Text("分数") },
                            singleLine = true,
                            isError = scoreText.toDoubleOrNull() == null,
                            supportingText = if (scoreText.toDoubleOrNull() == null) {
                                { Text("请输入有效数字") }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    else -> Unit
                }
                OutlinedTextField(
                    value = ttlText,
                    onValueChange = { raw -> ttlText = raw.filter { it.isDigit() } },
                    label = { Text("TTL（秒，可选）") },
                    supportingText = { Text("留空表示永久") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Redis 不支持空集合，Hash/List/Set/ZSet 至少需要一个元素。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = canCreate,
                onClick = {
                    onCreate(
                        NewKeyInput(
                            type = selectedType,
                            key = keyText,
                            value = valueText,
                            field = fieldText,
                            score = scoreText.toDoubleOrNull() ?: 0.0,
                            ttlSeconds = ttlText.toLongOrNull()?.takeIf { it > 0 },
                        ),
                    )
                    onDismiss()
                },
            ) { Text("创建") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun ValueField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        minLines = 2,
        maxLines = 5,
        modifier = Modifier.fillMaxWidth(),
    )
}
