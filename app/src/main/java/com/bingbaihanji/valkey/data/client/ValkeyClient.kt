package com.bingbaihanji.valkey.data.client

import com.bingbaihanji.valkey.data.settings.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.pool2.impl.GenericObjectPoolConfig
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool

class ValkeyClient {

    @Volatile
    private var pool: JedisPool? = null

    @Volatile
    private var currentConfig: ServerConfig? = null

    fun reconfigure(config: ServerConfig) {
        synchronized(this) {
            // 每次都重建连接池：服务重启后旧连接已失效，必须强制重连
            pool?.close()
            val poolConfig = GenericObjectPoolConfig<Jedis>().apply {
                maxTotal = 4
                maxIdle = 4
                minIdle = 0
                blockWhenExhausted = true
                setMaxWait(java.time.Duration.ofSeconds(2))
                // Android 没有 java.lang.management，必须关闭 commons-pool2 的 JMX 注册
                jmxEnabled = false
            }
            pool = JedisPool(
                poolConfig,
                "127.0.0.1",
                config.port,
                2000,
                5000,
                config.password.takeIf { it.isNotBlank() },
                0,
                "valkey-android",
            )
            currentConfig = config
        }
    }

    suspend fun <T> execute(block: (Jedis) -> T): T = withContext(Dispatchers.IO) {
        val currentPool = pool ?: error("Valkey 客户端尚未配置")
        currentPool.resource.use { jedis -> block(jedis) }
    }

    suspend fun ping(): Boolean =
        runCatching { execute { it.ping() == "PONG" } }.getOrDefault(false)

    suspend fun info(): Map<String, String> =
        runCatching { parseInfo(execute { it.info() }) }.getOrDefault(emptyMap())

    suspend fun shutdown() {
        runCatching { execute { it.shutdown() } }
    }

    fun close() {
        synchronized(this) {
            pool?.close()
            pool = null
            currentConfig = null
        }
    }

    private fun parseInfo(info: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        info.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val separator = line.indexOf(':')
            if (separator > 0) {
                result[line.substring(0, separator)] = line.substring(separator + 1)
            }
        }
        return result
    }
}
