package com.bingbaihanji.valkey.ui.config

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.server.ValkeyService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ConfigViewModel(private val container: AppContainer) : ViewModel() {

    private val settings = container.settings
    private val manager = container.serverManager

    private val _draft = MutableStateFlow<ServerConfig?>(null)
    val draft: StateFlow<ServerConfig?> = _draft.asStateFlow()

    private val _errors = MutableStateFlow<List<String>>(emptyList())
    val errors: StateFlow<List<String>> = _errors.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    val serverState = manager.state

    init {
        viewModelScope.launch { _draft.value = settings.current() }
    }

    fun update(transform: (ServerConfig) -> ServerConfig) {
        _draft.value = _draft.value?.let(transform)
    }

    fun resetToDefaults() {
        _draft.value = ServerConfig()
        _errors.value = emptyList()
    }

    fun save(context: Context, restart: Boolean, onSaved: () -> Unit) {
        val value = _draft.value ?: return
        val validationErrors = value.validate()
        if (validationErrors.isNotEmpty()) {
            _errors.value = validationErrors
            return
        }
        _errors.value = emptyList()
        _saving.value = true
        viewModelScope.launch {
            runCatching {
                settings.update { value }
            }.onSuccess {
                if (restart && manager.state.value.phase == ServerPhase.RUNNING) {
                    val dispatchError = runCatching {
                        context.startService(
                            Intent(context, ValkeyService::class.java)
                                .setAction(ValkeyService.ACTION_RESTART),
                        )
                    }.exceptionOrNull()
                    if (dispatchError != null) {
                        _errors.value = listOf("重启服务失败：${dispatchError.message}")
                        _saving.value = false
                        return@launch
                    }
                }
                onSaved()
            }.onFailure { error ->
                _errors.value = listOf("保存失败：${error.message}")
            }
            _saving.value = false
        }
    }
}
