package com.bingbaihanji.valkey.data.model

enum class KeyType(
    val serverName: String,
    val label: String,
    val editable: Boolean,
) {
    STRING("string", "String", true),
    HASH("hash", "Hash", true),
    LIST("list", "List", true),
    SET("set", "Set", true),
    ZSET("zset", "ZSet", true),
    STREAM("stream", "Stream", false),
    NONE("none", "不存在", false),
    OTHER("other", "其他", false);

    companion object {
        fun fromServer(name: String?): KeyType =
            entries.firstOrNull { it.serverName == name } ?: OTHER
    }
}

data class ScanPage(
    val cursor: String,
    val keys: List<String>,
) {
    val isEnd: Boolean get() = cursor == "0"
}

data class KeySummary(
    val key: String,
    val type: KeyType,
    val ttlSeconds: Long,
)

data class ZEntry(
    val member: String,
    val score: Double,
)
