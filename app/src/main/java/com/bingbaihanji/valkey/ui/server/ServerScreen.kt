package com.bingbaihanji.valkey.ui.server

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerMetrics
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.server.ServerState
import com.bingbaihanji.valkey.ui.components.InfoRow
import com.bingbaihanji.valkey.ui.components.MetricCell
import com.bingbaihanji.valkey.ui.components.SectionCard
import com.bingbaihanji.valkey.ui.components.StatusBadge
import com.bingbaihanji.valkey.util.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreen(
    container: AppContainer,
    factory: ViewModelProvider.Factory,
    onOpenConfig: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val viewModel: ServerViewModel = viewModel(factory = factory)
    val context = LocalContext.current

    val state by viewModel.state.collectAsStateWithLifecycle()
    val metrics by viewModel.metrics.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val addresses by viewModel.addresses.collectAsStateWithLifecycle()
    val effectiveConfig = if (state.isRunning) state.appliedConfig ?: config else config
    val pendingChanges = state.isRunning && state.appliedConfig != null && state.appliedConfig != config

    val snackbarHostState = remember { SnackbarHostState() }
    var batteryIgnored by remember {
        mutableStateOf(viewModel.isBatteryOptimizationIgnored(context))
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(state.phase) {
        batteryIgnored = viewModel.isBatteryOptimizationIgnored(context)
        viewModel.refreshAddresses()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Valkey 服务器") },
                actions = {
                    IconButton(onClick = onOpenConfig) {
                        Icon(Icons.Default.Settings, contentDescription = "配置")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusCard(state, metrics) }
            item { ControlRow(state, viewModel, context) }
            if (pendingChanges) {
                item { PendingChangesWarning() }
            }
            item { ConnectionCard(effectiveConfig, addresses, state) }
            if (effectiveConfig.allowLan && !effectiveConfig.hasPassword) {
                item { SecurityWarning() }
            }
            item { MetricsCard(metrics) }
            item { BatteryCard(batteryIgnored, viewModel, context) }
            item { ConfigSummaryCard(config, onOpenConfig) }
            item {
                SectionCard("日志") {
                    Text(
                        text = state.errorMessage ?: "查看 Valkey 原始输出与 App 运行日志。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.errorMessage != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    TextButton(onClick = onOpenLogs) { Text("查看实时日志") }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(state: ServerState, metrics: ServerMetrics?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(state.phase)
                Spacer(Modifier.weight(1f))
                state.pid?.let {
                    Text("PID $it", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = when (state.phase) {
                    ServerPhase.STOPPED -> "服务未运行"
                    ServerPhase.STARTING -> "正在启动服务"
                    ServerPhase.RUNNING -> if (state.adopted) "服务运行中（已接管）" else "服务运行中"
                    ServerPhase.STOPPING -> "正在停止服务"
                    ServerPhase.RESTARTING -> "正在自动重启"
                    ServerPhase.ERROR -> "服务异常"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val detail = when {
                state.phase == ServerPhase.RUNNING && metrics != null ->
                    "已运行 ${Formatters.uptime(metrics.uptimeSeconds)}"

                state.errorMessage != null -> state.errorMessage
                else -> "启动后局域网客户端即可连接"
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ControlRow(
    state: ServerState,
    viewModel: ServerViewModel,
    context: Context,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (state.phase) {
            ServerPhase.RUNNING -> {
                Button(
                    onClick = { viewModel.stop(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("停止服务") }
                OutlinedButton(
                    onClick = { viewModel.restart(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("重启服务") }
            }

            ServerPhase.STOPPED, ServerPhase.ERROR -> {
                Button(
                    onClick = { viewModel.start(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("启动服务") }
            }

            else -> {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.weight(1f),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("处理中…")
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    config: ServerConfig,
    addresses: List<String>,
    state: ServerState,
) {
    val context = LocalContext.current
    val address = if (!config.allowLan) "127.0.0.1" else addresses.firstOrNull() ?: "127.0.0.1"
    val endpoint = "$address:${config.port}"

    SectionCard("连接信息") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = endpoint,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
            )
            TextButton(onClick = { copyText(context, "Valkey 地址", endpoint) }) {
                Text("复制")
            }
        }
        Text(
            text = if (state.isRunning) "正在监听，局域网客户端可连接" else "服务未运行",
            style = MaterialTheme.typography.bodySmall,
            color = if (state.isRunning) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (config.hasPassword) {
            InfoRow("密码", "已设置")
            TextButton(onClick = { copyText(context, "Valkey 密码", config.password) }) {
                Text("复制密码")
            }
        } else {
            Text(
                text = "密码：未设置（同一网络内可直接连接）",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (addresses.size > 1) {
            Text(
                text = "其他地址：" + addresses.drop(1).joinToString(", ") { "$it:${config.port}" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "手机与电脑需要处于同一 Wi-Fi/局域网；IP 变化后请重新复制。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SecurityWarning() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "安全警告",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = "当前允许局域网访问且未设置密码，同一网络内任何设备都可以读写数据。建议只在可信网络使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun MetricsCard(metrics: ServerMetrics?) {
    SectionCard("运行指标") {
        if (metrics == null) {
            Text(
                text = "服务启动后可查看连接数、内存、键数量与每秒命令数。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MetricCell("已连接客户端", "${metrics.connectedClients}", Modifier.weight(1f))
                MetricCell("键总数", "${metrics.totalKeys}", Modifier.weight(1f))
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MetricCell("内存占用", metrics.usedMemoryHuman, Modifier.weight(1f))
                MetricCell("每秒命令", "${metrics.opsPerSec}", Modifier.weight(1f))
            }
            Text(
                text = "Valkey ${metrics.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BatteryCard(
    batteryIgnored: Boolean,
    viewModel: ServerViewModel,
    context: Context,
) {
    SectionCard("后台保活") {
        Text(
            text = if (batteryIgnored) {
                "已加入电池优化白名单。"
            } else {
                "为避免系统在锁屏后终止服务，建议将 App 加入电池优化白名单。"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!batteryIgnored) {
            OutlinedButton(onClick = { viewModel.requestBatteryOptimizationExemption(context) }) {
                Text("前往设置")
            }
        }
        Text(
            text = "MIUI 额外设置：应用设置 → 自启动允许；省电策略设为「无限制」，并在最近任务中锁定本应用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConfigSummaryCard(config: ServerConfig, onOpenConfig: () -> Unit) {
    SectionCard("当前配置") {
        InfoRow("端口", config.port.toString())
        InfoRow("局域网访问", if (config.allowLan) "允许" else "仅本机")
        InfoRow("密码", if (config.hasPassword) "已设置" else "未设置")
        InfoRow(
            "持久化",
            when {
                config.rdbEnabled && config.aofEnabled -> "RDB + AOF"
                config.rdbEnabled -> "RDB 快照"
                config.aofEnabled -> "AOF"
                else -> "关闭"
            },
        )
        TextButton(onClick = onOpenConfig) { Text("编辑配置") }
    }
}

@Composable
private fun PendingChangesWarning() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Text(
            text = "配置已保存，重启服务后生效。当前页面展示的是正在运行的旧配置。",
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}
