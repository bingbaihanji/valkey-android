package com.bingbaihanji.valkey.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "valkey_settings")

class SettingsRepository(private val context: Context) {

    val configFlow: Flow<ServerConfig> = context.dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { it.toServerConfig() }

    suspend fun current(): ServerConfig = configFlow.first()

    suspend fun update(transform: (ServerConfig) -> ServerConfig) {
        context.dataStore.edit { prefs ->
            val next = transform(prefs.toServerConfig())
            prefs[Keys.port] = next.port
            prefs[Keys.allowLan] = next.allowLan
            prefs[Keys.password] = next.password
            prefs[Keys.databases] = next.databases
            prefs[Keys.maxMemoryMb] = next.maxMemoryMb
            prefs[Keys.maxMemoryPolicy] = next.maxMemoryPolicy
            prefs[Keys.rdbEnabled] = next.rdbEnabled
            prefs[Keys.aofEnabled] = next.aofEnabled
            prefs[Keys.timeoutSeconds] = next.timeoutSeconds
            prefs[Keys.tcpKeepAlive] = next.tcpKeepAlive
            prefs[Keys.logLevel] = next.logLevel
            prefs[Keys.keepCpuAwake] = next.keepCpuAwake
            prefs[Keys.extraConfig] = next.extraConfig
        }
    }

    suspend fun setWantRunning(value: Boolean) {
        context.dataStore.edit { it[Keys.wantRunning] = value }
    }

    suspend fun isWantRunning(): Boolean = runCatching {
        context.dataStore.data.first()[Keys.wantRunning] ?: false
    }.getOrDefault(false)

    private fun Preferences.toServerConfig(): ServerConfig {
        val defaults = ServerConfig()
        return ServerConfig(
            port = this[Keys.port] ?: defaults.port,
            allowLan = this[Keys.allowLan] ?: defaults.allowLan,
            password = this[Keys.password] ?: defaults.password,
            databases = this[Keys.databases] ?: defaults.databases,
            maxMemoryMb = this[Keys.maxMemoryMb] ?: defaults.maxMemoryMb,
            maxMemoryPolicy = this[Keys.maxMemoryPolicy] ?: defaults.maxMemoryPolicy,
            rdbEnabled = this[Keys.rdbEnabled] ?: defaults.rdbEnabled,
            aofEnabled = this[Keys.aofEnabled] ?: defaults.aofEnabled,
            timeoutSeconds = this[Keys.timeoutSeconds] ?: defaults.timeoutSeconds,
            tcpKeepAlive = this[Keys.tcpKeepAlive] ?: defaults.tcpKeepAlive,
            logLevel = this[Keys.logLevel] ?: defaults.logLevel,
            keepCpuAwake = this[Keys.keepCpuAwake] ?: defaults.keepCpuAwake,
            extraConfig = this[Keys.extraConfig] ?: defaults.extraConfig,
        )
    }

    private object Keys {
        val port = intPreferencesKey("port")
        val allowLan = booleanPreferencesKey("allow_lan")
        val password = stringPreferencesKey("password")
        val databases = intPreferencesKey("databases")
        val maxMemoryMb = intPreferencesKey("max_memory_mb")
        val maxMemoryPolicy = stringPreferencesKey("max_memory_policy")
        val rdbEnabled = booleanPreferencesKey("rdb_enabled")
        val aofEnabled = booleanPreferencesKey("aof_enabled")
        val timeoutSeconds = intPreferencesKey("timeout_seconds")
        val tcpKeepAlive = intPreferencesKey("tcp_keepalive")
        val logLevel = stringPreferencesKey("log_level")
        val keepCpuAwake = booleanPreferencesKey("keep_cpu_awake")
        val extraConfig = stringPreferencesKey("extra_config")
        val wantRunning = booleanPreferencesKey("want_running")
    }
}
