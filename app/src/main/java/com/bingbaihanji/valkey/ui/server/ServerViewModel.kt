package com.bingbaihanji.valkey.ui.server

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerMetrics
import com.bingbaihanji.valkey.server.ServerState
import com.bingbaihanji.valkey.server.ValkeyService
import com.bingbaihanji.valkey.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ServerViewModel(private val container: AppContainer) : ViewModel() {

    private val manager = container.serverManager

    val state: StateFlow<ServerState> = manager.state
    val metrics: StateFlow<ServerMetrics?> = manager.metrics
    val config: StateFlow<ServerConfig> = container.settings.configFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        ServerConfig(),
    )

    private val _addresses = MutableStateFlow<List<String>>(emptyList())
    val addresses: StateFlow<List<String>> = _addresses.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    init {
        // 文件/网络探测不能跑在主线程
        viewModelScope.launch(Dispatchers.IO) {
            _addresses.value = NetworkUtils.lanAddresses()
            // 冷启动发现孤儿进程：接管后立即拉起前台服务，保证通知与唤醒锁生效
            val adopted = manager.discoverAdopted()
            if (adopted) {
                dispatchService(
                    container.appContext,
                    ValkeyService.ACTION_START,
                    foreground = true,
                )
            }
        }
    }

    fun refreshAddresses() {
        viewModelScope.launch(Dispatchers.IO) {
            _addresses.value = NetworkUtils.lanAddresses()
        }
    }

    fun start(context: Context) {
        dispatchService(context, ValkeyService.ACTION_START, foreground = true)
    }

    fun stop(context: Context) {
        dispatchService(context, ValkeyService.ACTION_STOP, foreground = false)
    }

    fun restart(context: Context) {
        dispatchService(context, ValkeyService.ACTION_RESTART, foreground = false)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean = runCatching {
        val powerManager = context.getSystemService(PowerManager::class.java)
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    fun requestBatteryOptimizationExemption(context: Context) {
        val directIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        runCatching { context.startActivity(directIntent) }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun dispatchService(context: Context, action: String, foreground: Boolean) {
        val intent = Intent(context, ValkeyService::class.java).setAction(action)
        runCatching {
            if (foreground) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { error ->
            _events.tryEmit("操作失败：${error.message}")
        }
    }
}
