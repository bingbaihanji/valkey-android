package com.bingbaihanji.valkey.ui.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.ui.components.ChoiceField
import com.bingbaihanji.valkey.ui.components.NumberField
import com.bingbaihanji.valkey.ui.components.SectionCard
import com.bingbaihanji.valkey.ui.components.SwitchRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    factory: ViewModelProvider.Factory,
    onBack: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val viewModel: ConfigViewModel = viewModel(factory = factory)
    val context = LocalContext.current
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val errors by viewModel.errors.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    var showRestartDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("配置") },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("返回") }
                },
                actions = {
                    TextButton(onClick = onOpenAbout) { Text("关于") }
                    TextButton(onClick = { viewModel.resetToDefaults() }) {
                        Text("恢复默认")
                    }
                },
            )
        },
    ) { padding ->
        val value = draft
        if (value == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (errors.isNotEmpty()) {
                    item { ValidationErrors(errors) }
                }

                item {
                    SectionCard("基础") {
                        NumberField(
                            label = "端口",
                            value = value.port,
                            onValueChange = { port -> viewModel.update { it.copy(port = port) } },
                            supportingText = "1024–65535，客户端连接端口",
                        )
                        SwitchRow(
                            title = "允许局域网访问",
                            checked = value.allowLan,
                            onCheckedChange = { allow -> viewModel.update { it.copy(allowLan = allow) } },
                            supportingText = "关闭时只监听 127.0.0.1",
                        )
                        OutlinedTextField(
                            value = value.password,
                            onValueChange = { password ->
                                viewModel.update { config -> config.copy(password = password) }
                            },
                            label = { Text("密码（可选）") },
                            singleLine = true,
                            isError = value.allowLan && value.password.isBlank(),
                            supportingText = {
                                Text(
                                    if (value.allowLan && value.password.isBlank()) {
                                        "无密码且允许局域网访问，同一网络内任何设备均可连接"
                                    } else {
                                        "留空表示不启用密码"
                                    },
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        NumberField(
                            label = "数据库数量",
                            value = value.databases,
                            onValueChange = { count -> viewModel.update { it.copy(databases = count) } },
                            supportingText = "1–64，数据页将按此数量提供 DB 选择",
                        )
                    }
                }

                item {
                    SectionCard("内存") {
                        NumberField(
                            label = "最大内存（MB）",
                            value = value.maxMemoryMb,
                            onValueChange = { memory -> viewModel.update { it.copy(maxMemoryMb = memory) } },
                            supportingText = "0 表示不限制",
                        )
                        ChoiceField(
                            label = "淘汰策略",
                            options = ServerConfig.MAX_MEMORY_POLICIES,
                            value = value.maxMemoryPolicy,
                            onSelect = { policy -> viewModel.update { it.copy(maxMemoryPolicy = policy) } },
                        )
                    }
                }

                item {
                    SectionCard("持久化") {
                        SwitchRow(
                            title = "RDB 快照",
                            checked = value.rdbEnabled,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(rdbEnabled = enabled) } },
                            supportingText = "默认保存规则：900秒1次 / 300秒10次 / 60秒10000次修改",
                        )
                        SwitchRow(
                            title = "AOF 追加日志",
                            checked = value.aofEnabled,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(aofEnabled = enabled) } },
                            supportingText = "每秒刷盘，数据更安全但增加闪存写入",
                        )
                    }
                }

                item {
                    SectionCard("连接与日志") {
                        NumberField(
                            label = "客户端空闲超时（秒）",
                            value = value.timeoutSeconds,
                            onValueChange = { timeout -> viewModel.update { it.copy(timeoutSeconds = timeout) } },
                            supportingText = "0 表示不主动断开",
                        )
                        NumberField(
                            label = "TCP Keepalive（秒）",
                            value = value.tcpKeepAlive,
                            onValueChange = { keepAlive -> viewModel.update { it.copy(tcpKeepAlive = keepAlive) } },
                        )
                        ChoiceField(
                            label = "日志级别",
                            options = ServerConfig.LOG_LEVELS,
                            value = value.logLevel,
                            onSelect = { level -> viewModel.update { it.copy(logLevel = level) } },
                        )
                    }
                }

                item {
                    SectionCard("后台保活") {
                        SwitchRow(
                            title = "运行期间保持 CPU 唤醒",
                            checked = value.keepCpuAwake,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(keepCpuAwake = enabled) } },
                            supportingText = "锁屏后服务更稳定，但会增加耗电",
                        )
                    }
                }

                item {
                    SectionCard("附加配置") {
                        OutlinedTextField(
                            value = value.extraConfig,
                            onValueChange = { extra -> viewModel.update { it.copy(extraConfig = extra) } },
                            label = { Text("高级参数（原样追加）") },
                            minLines = 4,
                            maxLines = 10,
                            supportingText = {
                                Text("每行一个指令；不允许 port/bind/dir/pidfile/daemonize/logfile/requirepass/protected-mode/dbfilename")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                item {
                    Button(
                        onClick = {
                            if (serverState.phase == ServerPhase.RUNNING) {
                                showRestartDialog = true
                            } else {
                                viewModel.save(context, restart = false, onSaved = onBack)
                            }
                        },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (saving) "保存中…" else "保存配置")
                    }
                }
            }
        }
    }

    if (showRestartDialog) {
        AlertDialog(
            onDismissRequest = { showRestartDialog = false },
            title = { Text("服务正在运行") },
            text = { Text("配置保存后需要重启 Valkey 才会生效。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartDialog = false
                        viewModel.save(context, restart = true, onSaved = onBack)
                    },
                ) { Text("保存并重启") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showRestartDialog = false
                            viewModel.save(context, restart = false, onSaved = onBack)
                        },
                    ) { Text("仅保存") }
                    TextButton(onClick = { showRestartDialog = false }) { Text("取消") }
                }
            },
        )
    }
}

@Composable
private fun ValidationErrors(errors: List<String>) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "请修正以下问题",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            errors.forEach { error ->
                Text(
                    text = "• $error",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
