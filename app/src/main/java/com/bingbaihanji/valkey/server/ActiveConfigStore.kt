package com.bingbaihanji.valkey.server

import com.bingbaihanji.valkey.data.settings.ServerConfig
import org.json.JSONObject
import java.io.File

/**
 * 持久化「实际生效」的配置。
 *
 * App 进程可能在服务运行期间被系统回收；重新启动后仅靠 DataStore 中「已保存」的配置
 * 可能无法连接旧进程（用户可能只保存未重启）。该文件在每次成功启动/接管后写入，
 * 用于停止与接管时复用真实端口和密码，避免误杀或强制中断 RDB 保存。
 */
class ActiveConfigStore(private val file: File) {

    fun save(config: ServerConfig) {
        runCatching {
            file.parentFile?.mkdirs()
            val json = config.toJson().toString()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    fun load(): ServerConfig? {
        if (!file.exists()) return null
        return runCatching { JSONObject(file.readText()).toServerConfig() }.getOrNull()
    }

    fun clear() {
        runCatching { file.delete() }
        runCatching { File(file.parentFile, "${file.name}.tmp").delete() }
    }

    private fun ServerConfig.toJson(): JSONObject = JSONObject().apply {
        put("port", port)
        put("allowLan", allowLan)
        put("password", password)
        put("databases", databases)
        put("maxMemoryMb", maxMemoryMb)
        put("maxMemoryPolicy", maxMemoryPolicy)
        put("rdbEnabled", rdbEnabled)
        put("aofEnabled", aofEnabled)
        put("timeoutSeconds", timeoutSeconds)
        put("tcpKeepAlive", tcpKeepAlive)
        put("logLevel", logLevel)
        put("keepCpuAwake", keepCpuAwake)
        put("extraConfig", extraConfig)
    }

    private fun JSONObject.toServerConfig(): ServerConfig {
        val defaults = ServerConfig()
        return ServerConfig(
            port = optInt("port", defaults.port),
            allowLan = optBoolean("allowLan", defaults.allowLan),
            password = optString("password", defaults.password),
            databases = optInt("databases", defaults.databases),
            maxMemoryMb = optInt("maxMemoryMb", defaults.maxMemoryMb),
            maxMemoryPolicy = optString("maxMemoryPolicy", defaults.maxMemoryPolicy),
            rdbEnabled = optBoolean("rdbEnabled", defaults.rdbEnabled),
            aofEnabled = optBoolean("aofEnabled", defaults.aofEnabled),
            timeoutSeconds = optInt("timeoutSeconds", defaults.timeoutSeconds),
            tcpKeepAlive = optInt("tcpKeepAlive", defaults.tcpKeepAlive),
            logLevel = optString("logLevel", defaults.logLevel),
            keepCpuAwake = optBoolean("keepCpuAwake", defaults.keepCpuAwake),
            extraConfig = optString("extraConfig", defaults.extraConfig),
        )
    }
}
