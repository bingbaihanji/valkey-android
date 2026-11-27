package com.bingbaihanji.valkey.server

import android.content.Context
import android.os.Process as AndroidProcess
import com.bingbaihanji.valkey.data.client.ValkeyClient
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class ValkeyServerManager(
    context: Context,
    private val settings: SettingsRepository,
    private val client: ValkeyClient,
    private val logStore: LogStore,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _metrics = MutableStateFlow<ServerMetrics?>(null)
    val metrics: StateFlow<ServerMetrics?> = _metrics.asStateFlow()

    val logs: StateFlow<List<LogLine>> = logStore.lines

    private val filesDir: File
        get() = appContext.filesDir
    private val configDir: File
        get() = File(filesDir, "config")
    private val dataDir: File
        get() = File(filesDir, "valkey-data")
    private val configFile: File
        get() = File(configDir, "valkey.conf")
    private val pidFile: File
        get() = File(filesDir, "valkey.pid")
    private val binaryFile: File
        get() = File(appContext.applicationInfo.nativeLibraryDir, "libvalkey-server.so")
    private val activeConfigStore: ActiveConfigStore
        get() = ActiveConfigStore(File(filesDir, "active-config.json"))

    private var process: Process? = null
    private var logReaderJob: Job? = null
    private var monitorJob: Job? = null
    private var restartJob: Job? = null

    @Volatile
    private var stopRequested = false

    init {
        // 历史日志最多 5MB，不能在 Application 主线程同步读取
        scope.launch { logStore.loadTail() }
    }

    suspend fun start(): Result<Unit> = mutex.withLock {
        startLocked(settings.current(), attempt = 0)
    }

    suspend fun stop(): Result<Unit> {
        stopRequested = true
        monitorJob?.cancel()
        restartJob?.cancel()
        return mutex.withLock { stopLocked() }
    }

    suspend fun restart(): Result<Unit> {
        stopRequested = true
        monitorJob?.cancel()
        restartJob?.cancel()
        return mutex.withLock {
            val stopped = stopLocked()
            if (stopped.isFailure) {
                stopped
            } else {
                stopRequested = false
                startLocked(settings.current(), attempt = 0)
            }
        }
    }

    suspend fun discoverAdopted(): Boolean = mutex.withLock {
        if (_state.value.phase != ServerPhase.STOPPED) return@withLock _state.value.isRunning
        if (!pidFile.exists()) return@withLock false
        adoptLocked(settings.current(), attempt = 0)
    }

    private suspend fun stopLocked(): Result<Unit> {
        return try {
            val snapshot = _state.value
            if (snapshot.phase == ServerPhase.STOPPED) {
                pidFile.delete()
                activeConfigStore.clear()
                return Result.success(Unit)
            }
            _state.value = snapshot.copy(phase = ServerPhase.STOPPING, errorMessage = null)
            logStore.appendSystem("正在停止服务…")

            // 使用实际生效的配置（可能是旧端口/旧密码），避免「仅保存未重启」时 SHUTDOWN 失败
            val activeConfig = snapshot.appliedConfig ?: activeConfigStore.load() ?: settings.current()
            client.reconfigure(activeConfig)
            client.shutdown()

            val current = process
            if (current != null) {
                waitForExit(current, 10_000)
                if (current.isAlive) current.destroy()
                if (current.isAlive) {
                    delay(3000)
                    current.destroyForcibly()
                }
            } else {
                val pid = snapshot.pid
                if (pid != null) {
                    waitForPidExit(pid, 10_000)
                    if (File("/proc/$pid").exists()) killPid(pid)
                }
            }

            process = null
            logReaderJob?.cancel()
            logReaderJob = null
            pidFile.delete()
            activeConfigStore.clear()
            _metrics.value = null
            _state.value = ServerState(ServerPhase.STOPPED)
            logStore.appendSystem("服务已停止")
            Result.success(Unit)
        } catch (error: Exception) {
            logStore.appendSystem("停止服务失败：${error.message}")
            _state.value = ServerState(
                ServerPhase.ERROR,
                errorMessage = "停止服务失败：${error.message}",
            )
            Result.failure(error)
        }
    }

    private suspend fun startLocked(config: ServerConfig, attempt: Int): Result<Unit> {
        if (_state.value.phase == ServerPhase.RUNNING) return Result.success(Unit)

        stopRequested = false
        val errors = config.validate()
        if (errors.isNotEmpty()) {
            val message = errors.joinToString("；")
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = "配置有误：$message")
            return Result.failure(IllegalArgumentException(message))
        }

        if (!binaryFile.exists()) {
            val message = "未找到 Valkey 可执行文件，请重新安装 APK：${binaryFile.absolutePath}"
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = message)
            logStore.appendSystem(message)
            return Result.failure(IllegalStateException(message))
        }

        ensureDirectories()
        client.reconfigure(config)

        if (adoptLocked(config, attempt)) return Result.success(Unit)

        // 如果 pidfile 仍指向存活的 Valkey 进程但无法连接，绝不能再启动第二个实例
        val orphanPid = readPidFile()?.takeIf { pid ->
            File("/proc/$pid").exists() &&
                readProcCmdline(pid)?.contains("valkey-server") == true
        }
        if (orphanPid != null) {
            if (_state.value.phase != ServerPhase.ERROR) {
                _state.value = ServerState(
                    ServerPhase.ERROR,
                    pid = orphanPid,
                    errorMessage = "检测到无法连接的 Valkey 进程（pid=$orphanPid），请核对配置或清理该进程",
                )
            }
            return Result.failure(IllegalStateException("存在无法连接的 Valkey 进程"))
        }

        if (isPortInUse(config.port)) {
            val message = "端口 ${config.port} 已被占用，请修改端口后重试"
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = message)
            logStore.appendSystem(message)
            return Result.failure(IllegalStateException(message))
        }

        _state.value = ServerState(ServerPhase.STARTING, restartAttempt = attempt)
        logStore.appendSystem("正在启动 Valkey（端口 ${config.port}）…")
        configFile.writeText(ValkeyConfigGenerator.generate(config, dataDir, pidFile))

        val builder = ProcessBuilder(binaryFile.absolutePath, configFile.absolutePath)
            .redirectErrorStream(true)
            .directory(dataDir)
        builder.environment()["TMPDIR"] = filesDir.absolutePath

        val newProcess = try {
            builder.start()
        } catch (error: Exception) {
            val message = "无法启动 Valkey 进程：${error.message}"
            logStore.appendSystem(message)
            _state.value = ServerState(ServerPhase.ERROR, restartAttempt = attempt, errorMessage = message)
            return Result.failure(error)
        }

        process = newProcess
        startLogReader(newProcess)

        if (!waitUntilReady(newProcess)) {
            val stoppedByUser = stopRequested
            newProcess.destroyForcibly()
            process = null
            if (stoppedByUser) {
                _state.value = ServerState(ServerPhase.STOPPED)
                return Result.failure(IllegalStateException("启动过程已被停止"))
            }
            val tail = logStore.lines.value.takeLast(8).joinToString(" | ") { it.text }
            if (tail.isNotBlank()) logStore.appendSystem("启动失败，最近日志：$tail")
            _state.value = ServerState(
                ServerPhase.ERROR,
                restartAttempt = attempt,
                errorMessage = "Valkey 启动失败，请查看日志",
            )
            return Result.failure(IllegalStateException("Valkey 启动失败"))
        }

        val newPid = readPidFile()
        activeConfigStore.save(config)
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = newPid,
            startedAtMillis = System.currentTimeMillis(),
            restartAttempt = attempt,
            appliedConfig = config,
        )
        logStore.appendSystem("服务已启动，pid=${newPid ?: "unknown"}")
        startMonitor()
        return Result.success(Unit)
    }

    private suspend fun adoptLocked(config: ServerConfig, attempt: Int): Boolean {
        if (!pidFile.exists()) return false
        val pid = pidFile.readText().trim().toLongOrNull()
        if (pid == null) {
            pidFile.delete()
            return false
        }
        val cmdline = readProcCmdline(pid)
        if (cmdline == null) {
            pidFile.delete()
            return false
        }
        if (!cmdline.contains("valkey-server")) {
            logStore.appendSystem("pidfile 指向非 Valkey 进程，忽略 pid=$pid")
            pidFile.delete()
            return false
        }

        // 优先使用上次实际生效的配置；再尝试当前设置与无密码，避免「仅保存未重启」误判
        val candidates = buildList {
            activeConfigStore.load()?.let { add(it) }
            add(config)
            if (config.hasPassword) add(config.copy(password = ""))
        }.distinctBy { it.port to it.password }

        var adoptedConfig: ServerConfig? = null
        for (candidate in candidates) {
            client.reconfigure(candidate)
            if (client.ping()) {
                adoptedConfig = candidate
                break
            }
        }

        if (adoptedConfig == null) {
            // 进程仍然存活但无法连接：保留 pidfile 与进程，等待用户核对配置后手动处理
            val message = "检测到正在运行的 Valkey 进程（pid=$pid），但无法使用当前或上次生效配置连接。" +
                "已保留该进程，避免丢失数据；请核对端口/密码后重试。"
            logStore.appendSystem(message)
            _state.value = ServerState(
                ServerPhase.ERROR,
                pid = pid,
                errorMessage = message,
            )
            return false
        }

        process = null
        activeConfigStore.save(adoptedConfig)
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = pid,
            startedAtMillis = null,
            adopted = true,
            restartAttempt = attempt,
            appliedConfig = adoptedConfig,
        )
        logStore.appendSystem("已接管正在运行的 Valkey 进程，pid=$pid")
        startMonitor()
        return true
    }

    private fun startLogReader(target: Process) {
        logReaderJob?.cancel()
        logReaderJob = scope.launch {
            try {
                target.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> logStore.append(line) }
                }
            } catch (error: Exception) {
                logStore.appendSystem("日志读取结束：${error.message}")
            }
        }
    }

    private fun startMonitor() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var failures = 0
            while (isActive) {
                delay(3000)
                val snapshot = _state.value
                if (snapshot.phase != ServerPhase.RUNNING) return@launch

                val alive = isTargetAlive(snapshot)
                val pingOk = alive && client.ping()
                if (!alive || !pingOk) {
                    failures = if (!alive) 3 else failures + 1
                    logStore.appendSystem("健康检查失败（$failures/3）")
                    if (failures >= 3) {
                        triggerAutoRestart()
                        return@launch
                    }
                } else {
                    failures = 0
                    updateMetrics()
                }
            }
        }
    }

    private suspend fun updateMetrics() {
        val info = client.info()
        if (info.isEmpty()) return
        val totalKeys = info.entries
            .filter { it.key.startsWith("db") }
            .sumOf { entry ->
                Regex("keys=(\\d+)").find(entry.value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            }
        val uptime = info["uptime_in_seconds"]?.toLongOrNull() ?: 0L
        _metrics.value = ServerMetrics(
            uptimeSeconds = uptime,
            connectedClients = info["connected_clients"]?.toIntOrNull() ?: 0,
            usedMemoryHuman = info["used_memory_human"] ?: "0B",
            totalCommands = info["total_commands_processed"]?.toLongOrNull() ?: 0,
            opsPerSec = info["instantaneous_ops_per_sec"]?.toIntOrNull() ?: 0,
            totalKeys = totalKeys,
            version = info["valkey_version"] ?: info["redis_version"] ?: "unknown",
        )
        _state.update { snapshot ->
            if (snapshot.startedAtMillis == null && uptime > 0 && snapshot.phase == ServerPhase.RUNNING) {
                snapshot.copy(startedAtMillis = System.currentTimeMillis() - uptime * 1000)
            } else {
                snapshot
            }
        }
    }

    private fun triggerAutoRestart() {
        val initialAttempt = _state.value.restartAttempt
        restartJob?.cancel()
        restartJob = scope.launch {
            var attempt = initialAttempt
            while (isActive && attempt < MAX_AUTO_RESTARTS) {
                attempt++
                if (stopRequested) return@launch
                _state.value = ServerState(
                    ServerPhase.RESTARTING,
                    restartAttempt = attempt,
                    errorMessage = "检测到服务异常，正在第 $attempt 次自动重启",
                )
                logStore.appendSystem("自动重启：第 $attempt 次")
                delay(backoffMillis(attempt))
                if (stopRequested) return@launch

                val result = mutex.withLock {
                    if (stopRequested) return@withLock Result.failure(IllegalStateException("已停止"))
                    process?.destroyForcibly()
                    process = null
                    _metrics.value = null
                    startLocked(settings.current(), attempt)
                }

                if (result.isSuccess) {
                    logStore.appendSystem("自动重启成功")
                    scope.launch {
                        delay(60_000)
                        _state.update { snapshot ->
                            if (snapshot.phase == ServerPhase.RUNNING) {
                                snapshot.copy(restartAttempt = 0)
                            } else {
                                snapshot
                            }
                        }
                    }
                    return@launch
                }
            }
            if (!stopRequested) {
                _state.value = ServerState(
                    ServerPhase.ERROR,
                    restartAttempt = MAX_AUTO_RESTARTS,
                    errorMessage = "连续 $MAX_AUTO_RESTARTS 次重启失败，请查看日志",
                )
                logStore.appendSystem("连续 $MAX_AUTO_RESTARTS 次重启失败，停止自动恢复")
            }
        }
    }

    private suspend fun waitUntilReady(target: Process): Boolean {
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (stopRequested) return false
            if (!target.isAlive) return false
            if (client.ping()) return true
            delay(500)
        }
        return false
    }

    private suspend fun waitForExit(target: Process, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (target.isAlive && System.currentTimeMillis() < deadline) {
            delay(100)
        }
    }

    private suspend fun waitForPidExit(pid: Long, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (File("/proc/$pid").exists() && System.currentTimeMillis() < deadline) {
            delay(100)
        }
    }

    private fun isTargetAlive(snapshot: ServerState): Boolean {
        val current = process
        if (current != null) return current.isAlive
        val pid = snapshot.pid ?: return false
        return File("/proc/$pid").exists()
    }

    private fun readPidFile(): Long? =
        runCatching { pidFile.readText().trim().toLongOrNull() }.getOrNull()

    private fun readProcCmdline(pid: Long): String? {
        val file = File("/proc/$pid/cmdline")
        if (!file.exists()) return null
        return runCatching {
            file.readText().replace('\u0000', ' ').trim()
        }.getOrNull()
    }

    private fun killPid(pid: Long) {
        runCatching { AndroidProcess.killProcess(pid.toInt()) }
        if (File("/proc/$pid").exists()) {
            runCatching { ProcessBuilder("kill", "-9", pid.toString()).start() }
        }
        logStore.appendSystem("已终止进程 pid=$pid")
    }

    private fun isPortInUse(port: Int): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 500)
            }
            true
        }.getOrDefault(false)
    }

    private fun ensureDirectories() {
        configDir.mkdirs()
        dataDir.mkdirs()
        File(filesDir, "logs").mkdirs()
    }

    private fun backoffMillis(attempt: Int): Long = when (attempt) {
        1 -> 1000L
        2 -> 3000L
        else -> 10_000L
    }

    companion object {
        private const val START_TIMEOUT_MS = 15_000L
        private const val MAX_AUTO_RESTARTS = 3
    }
}
