package com.bingbaihanji.valkey.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.ui.config.ConfigViewModel
import com.bingbaihanji.valkey.ui.data.DataViewModel
import com.bingbaihanji.valkey.ui.server.ServerViewModel

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(ServerViewModel::class.java) ->
            ServerViewModel(container) as T

        modelClass.isAssignableFrom(ConfigViewModel::class.java) ->
            ConfigViewModel(container) as T

        modelClass.isAssignableFrom(DataViewModel::class.java) ->
            DataViewModel(container) as T

        else -> error("未知的 ViewModel：${modelClass.name}")
    }
}
