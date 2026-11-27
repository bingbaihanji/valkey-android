package com.bingbaihanji.valkey.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class LogStore(logDir: File) {

    private val lock = Any()
    private val logFile = File(logDir, "valkey.log").apply { parentFile?.mkdirs() }
    private val fileTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val fileLineRegex = Regex("^\\[(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})\\] (.*)$")

    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    @Volatile
    private var tailLoaded = false

    fun append(raw: String) {
        val line = LogLine(System.currentTimeMillis(), raw.trimEnd())
        synchronized(lock) {
            _lines.value = (_lines.value + line).takeLast(MAX_MEMORY_LINES)
            appendToFile(line)
        }
    }

    fun appendSystem(message: String) {
        append("[app] $message")
    }

    fun clear() {
        synchronized(lock) {
            _lines.value = emptyList()
            runCatching { logFile.delete() }
            runCatching { rotatedFile().delete() }
        }
    }

    /**
     * 由后台线程调用；不在 Application 主线程同步读取历史日志。
     */
    fun loadTail() {
        synchronized(lock) {
            if (tailLoaded) return
            tailLoaded = true
            if (!logFile.exists()) return
            runCatching {
                val tail = logFile.readLines().takeLast(300).map(::parseFileLine)
                _lines.value = (tail + _lines.value).takeLast(MAX_MEMORY_LINES)
            }
        }
    }

    private fun parseFileLine(raw: String): LogLine {
        val match = fileLineRegex.matchEntire(raw)
        if (match != null) {
            val timestamp = runCatching {
                LocalDateTime.parse(match.groupValues[1], fileTimeFormatter)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrDefault(System.currentTimeMillis())
            return LogLine(timestamp, match.groupValues[2])
        }
        return LogLine(System.currentTimeMillis(), raw)
    }

    private fun appendToFile(line: LogLine) {
        runCatching {
            if (logFile.length() >= MAX_FILE_BYTES) {
                val rotated = rotatedFile()
                rotated.delete()
                logFile.renameTo(rotated)
            }
            val stamp = Instant.ofEpochMilli(line.timestamp)
                .atZone(ZoneId.systemDefault())
                .format(fileTimeFormatter)
            logFile.appendText("[$stamp] ${line.text}\n")
        }
    }

    private fun rotatedFile(): File = File(logFile.parentFile, "${logFile.name}.1")

    companion object {
        const val MAX_MEMORY_LINES = 5000
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
    }
}
