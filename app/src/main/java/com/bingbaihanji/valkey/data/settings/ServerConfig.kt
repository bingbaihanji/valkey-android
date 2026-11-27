package com.bingbaihanji.valkey.data.settings

data class ServerConfig(
    val port: Int = DEFAULT_PORT,
    val allowLan: Boolean = true,
    val password: String = "",
    val databases: Int = 16,
    val maxMemoryMb: Int = 0,
    val maxMemoryPolicy: String = "noeviction",
    val rdbEnabled: Boolean = true,
    val aofEnabled: Boolean = false,
    val timeoutSeconds: Int = 0,
    val tcpKeepAlive: Int = 300,
    val logLevel: String = "notice",
    val keepCpuAwake: Boolean = true,
    val extraConfig: String = "",
) {
    val bindAddress: String
        get() = if (allowLan) "0.0.0.0" else "127.0.0.1"

    val hasPassword: Boolean
        get() = password.isNotBlank()

    fun validate(): List<String> = buildList {
        if (port !in 1024..65535) add("端口必须在 1024–65535 之间")
        if (databases !in 1..64) add("数据库数量必须在 1–64 之间")
        if (maxMemoryMb < 0) add("最大内存不能为负数")
        if (timeoutSeconds < 0) add("客户端超时不能为负数")
        if (tcpKeepAlive < 0) add("TCP Keepalive 不能为负数")
        if (password.length > 512) add("密码长度不能超过 512 个字符")
        if (password.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            add("密码不能包含换行或空字符")
        }
        if (maxMemoryPolicy !in MAX_MEMORY_POLICIES) add("不支持的淘汰策略")
        if (logLevel !in LOG_LEVELS) add("不支持的日志级别")
        extraConfig.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.split(Regex("\\s+"), limit = 2).first().lowercase() }
            .filter { it in RESERVED_EXTRA_DIRECTIVES }
            .forEach { add("附加配置不能包含保留指令：$it") }
    }

    companion object {
        const val DEFAULT_PORT = 6379
        val MAX_MEMORY_POLICIES = listOf(
            "noeviction",
            "allkeys-lru",
            "allkeys-lfu",
            "allkeys-random",
            "volatile-lru",
            "volatile-lfu",
            "volatile-random",
            "volatile-ttl",
        )
        val LOG_LEVELS = listOf("debug", "verbose", "notice", "warning")
        val RESERVED_EXTRA_DIRECTIVES = setOf(
            "dir", "pidfile", "dbfilename", "daemonize", "logfile",
            "port", "bind", "protected-mode", "requirepass",
        )
    }
}
