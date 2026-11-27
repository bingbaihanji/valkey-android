package com.bingbaihanji.valkey.container

import android.content.Context
import com.bingbaihanji.valkey.data.client.ValkeyClient
import com.bingbaihanji.valkey.data.settings.SettingsRepository
import com.bingbaihanji.valkey.server.LogStore
import com.bingbaihanji.valkey.server.ValkeyServerManager
import java.io.File

class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    val settings: SettingsRepository = SettingsRepository(appContext)
    val logStore: LogStore = LogStore(File(appContext.filesDir, "logs"))
    val client: ValkeyClient = ValkeyClient()
    val serverManager: ValkeyServerManager =
        ValkeyServerManager(appContext, settings, client, logStore)
}
