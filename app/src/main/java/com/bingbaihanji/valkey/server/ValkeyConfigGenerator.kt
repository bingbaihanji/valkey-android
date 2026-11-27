package com.bingbaihanji.valkey.server

import com.bingbaihanji.valkey.data.settings.ServerConfig
import java.io.File

object ValkeyConfigGenerator {

    fun generate(config: ServerConfig, dataDir: File, pidFile: File): String {
        val protectedMode = if (config.allowLan && !config.hasPassword) "no" else "yes"
        val passwordLine = if (config.hasPassword) {
            "requirepass \"${escape(config.password)}\""
        } else {
            null
        }

        return buildString {
            appendLine("# 由 Valkey 服务器 App 自动生成，请勿手工修改")
            appendLine("bind ${config.bindAddress}")
            appendLine("port ${config.port}")
            appendLine("protected-mode $protectedMode")
            if (passwordLine != null) appendLine(passwordLine)
            appendLine("databases ${config.databases}")
            appendLine("dir ${dataDir.absolutePath}")
            appendLine("dbfilename dump.rdb")
            appendLine("pidfile ${pidFile.absolutePath}")
            appendLine("logfile \"\"")
            appendLine("loglevel ${config.logLevel}")
            appendLine("daemonize no")
            appendLine("supervised no")
            appendLine("always-show-logo no")
            // Android/ARM64 内核可能触发 Valkey 的 COW 检查并拒绝启动；官方建议用该配置放行
            appendLine("ignore-warnings ARM64-COW-BUG")
            appendLine("timeout ${config.timeoutSeconds}")
            appendLine("tcp-keepalive ${config.tcpKeepAlive}")
            appendLine("maxmemory ${if (config.maxMemoryMb == 0) "0" else "${config.maxMemoryMb}mb"}")
            appendLine("maxmemory-policy ${config.maxMemoryPolicy}")
            if (config.rdbEnabled) {
                appendLine("save 900 1")
                appendLine("save 300 10")
                appendLine("save 60 10000")
            } else {
                appendLine("save \"\"")
            }
            if (config.aofEnabled) {
                appendLine("appendonly yes")
                appendLine("appendfsync everysec")
            } else {
                appendLine("appendonly no")
            }
            appendLine("io-threads 1")
            appendLine("enable-debug-command no")
            if (config.extraConfig.isNotBlank()) {
                appendLine("# ---- 附加配置 ----")
                appendLine(config.extraConfig.trimEnd())
            }
        }
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
