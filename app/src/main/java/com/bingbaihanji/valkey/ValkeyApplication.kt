package com.bingbaihanji.valkey

import android.app.Application
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.server.ValkeyNotifications

class ValkeyApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ValkeyNotifications.createChannel(this)
    }
}
