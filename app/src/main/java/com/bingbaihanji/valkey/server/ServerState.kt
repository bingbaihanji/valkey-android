package com.bingbaihanji.valkey.server

import com.bingbaihanji.valkey.data.settings.ServerConfig

enum class ServerPhase {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    RESTARTING,
    ERROR,
}

data class ServerState(
    val phase: ServerPhase = ServerPhase.STOPPED,
    val pid: Long? = null,
    val startedAtMillis: Long? = null,
    val adopted: Boolean = false,
    val restartAttempt: Int = 0,
    val appliedConfig: ServerConfig? = null,
    val errorMessage: String? = null,
) {
    val isRunning: Boolean
        get() = phase == ServerPhase.RUNNING
}

data class ServerMetrics(
    val uptimeSeconds: Long = 0,
    val connectedClients: Int = 0,
    val usedMemoryHuman: String = "0B",
    val totalCommands: Long = 0,
    val opsPerSec: Int = 0,
    val totalKeys: Long = 0,
    val version: String = "unknown",
)

data class LogLine(
    val timestamp: Long,
    val text: String,
) {
    val isWarningOrError: Boolean
        get() = text.contains(" # ") || text.contains("!!!") || text.contains("FATAL")
}
