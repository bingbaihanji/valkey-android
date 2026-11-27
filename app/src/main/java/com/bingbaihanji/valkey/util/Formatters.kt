package com.bingbaihanji.valkey.util

object Formatters {

    fun uptime(totalSeconds: Long): String {
        if (totalSeconds <= 0) return "—"
        val days = totalSeconds / 86_400
        val hours = (totalSeconds % 86_400) / 3_600
        val minutes = (totalSeconds % 3_600) / 60
        val seconds = totalSeconds % 60
        return buildString {
            if (days > 0) append("${days}天 ")
            if (days > 0 || hours > 0) append("%02d时 ".format(hours))
            if (days > 0 || hours > 0 || minutes > 0) append("%02d分 ".format(minutes))
            append("%02d秒".format(seconds))
        }.trim()
    }

    fun ttl(seconds: Long): String = when {
        seconds == -1L -> "永久"
        seconds == -2L -> "不存在"
        seconds >= 86_400 -> "${seconds / 86_400}天"
        seconds >= 3_600 -> "${seconds / 3_600}小时"
        seconds >= 60 -> "${seconds / 60}分钟"
        else -> "${seconds}秒"
    }
}
