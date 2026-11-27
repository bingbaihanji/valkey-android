package com.bingbaihanji.valkey.data.client

import com.bingbaihanji.valkey.data.model.KeySummary
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.data.model.ScanPage
import com.bingbaihanji.valkey.data.model.ZEntry
import com.bingbaihanji.valkey.data.settings.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.pool2.impl.GenericObjectPoolConfig
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool
import redis.clients.jedis.params.ScanParams
import redis.clients.jedis.params.SetParams
import redis.clients.jedis.resps.Tuple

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
                // 失效连接检测：服务端空闲超时断开连接后，避免 watchdog 连续复用坏连接
                testOnBorrow = true
                testWhileIdle = true
                timeBetweenEvictionRuns = java.time.Duration.ofSeconds(30)
                minEvictableIdleTime = java.time.Duration.ofSeconds(60)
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

    // ---------------- 数据浏览 ----------------

    suspend fun dbSize(db: Int): Long = execute { jedis ->
        jedis.select(db)
        jedis.dbSize()
    }

    suspend fun scanKeys(
        db: Int,
        cursor: String,
        pattern: String,
        count: Int = 100,
    ): ScanPage = execute { jedis ->
        jedis.select(db)
        val params = ScanParams()
            .match(pattern.ifBlank { "*" })
            .count(count)
        val result = jedis.scan(cursor, params)
        ScanPage(result.cursor, result.result)
    }

    suspend fun keySummaries(db: Int, keys: List<String>): List<KeySummary> = execute { jedis ->
        jedis.select(db)
        keys.map { key ->
            KeySummary(
                key = key,
                type = KeyType.fromServer(jedis.type(key)),
                ttlSeconds = jedis.ttl(key),
            )
        }
    }

    suspend fun typeOf(db: Int, key: String): KeyType = execute { jedis ->
        jedis.select(db)
        KeyType.fromServer(jedis.type(key))
    }

    suspend fun ttlOf(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.ttl(key)
    }

    suspend fun deleteKey(db: Int, key: String): Boolean = execute { jedis ->
        jedis.select(db)
        jedis.del(key) == 1L
    }

    suspend fun expireKey(db: Int, key: String, seconds: Long): Boolean = execute { jedis ->
        jedis.select(db)
        jedis.expire(key, seconds) == 1L
    }

    suspend fun persistKey(db: Int, key: String): Boolean = execute { jedis ->
        jedis.select(db)
        jedis.persist(key) == 1L
    }

    suspend fun renameKey(db: Int, oldKey: String, newKey: String) {
        execute { jedis ->
            jedis.select(db)
            jedis.rename(oldKey, newKey)
        }
    }

    // ---------------- String ----------------

    suspend fun stringLength(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.strlen(key)
    }

    suspend fun getString(db: Int, key: String): String? = execute { jedis ->
        jedis.select(db)
        jedis.get(key)
    }

    suspend fun setString(db: Int, key: String, value: String, keepTtl: Boolean = true) {
        execute { jedis ->
            jedis.select(db)
            if (keepTtl) {
                jedis.set(key, value, SetParams().keepTtl())
            } else {
                jedis.set(key, value)
            }
        }
    }

    // ---------------- Hash ----------------

    suspend fun hashSize(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.hlen(key)
    }

    suspend fun hashEntries(db: Int, key: String, limit: Int = 500): Map<String, String> =
        execute { jedis ->
            jedis.select(db)
            val all = jedis.hgetAll(key)
            if (all.size <= limit) all else all.entries.take(limit).associate { it.key to it.value }
        }

    suspend fun hashSet(db: Int, key: String, field: String, value: String) {
        execute { jedis ->
            jedis.select(db)
            jedis.hset(key, field, value)
        }
    }

    suspend fun hashDelete(db: Int, key: String, field: String) {
        execute { jedis ->
            jedis.select(db)
            jedis.hdel(key, field)
        }
    }

    // ---------------- List ----------------

    suspend fun listSize(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.llen(key)
    }

    suspend fun listRange(db: Int, key: String, offset: Long, count: Int): List<String> =
        execute { jedis ->
            jedis.select(db)
            jedis.lrange(key, offset, offset + count - 1)
        }

    suspend fun listPush(db: Int, key: String, value: String, left: Boolean): Long =
        execute { jedis ->
            jedis.select(db)
            if (left) jedis.lpush(key, value) else jedis.rpush(key, value)
        }

    suspend fun listSet(db: Int, key: String, index: Long, value: String) {
        execute { jedis ->
            jedis.select(db)
            jedis.lset(key, index, value)
        }
    }

    suspend fun listRemoveValue(db: Int, key: String, value: String): Long =
        execute { jedis ->
            jedis.select(db)
            jedis.lrem(key, 1, value)
        }

    // ---------------- Set ----------------

    suspend fun setSize(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.scard(key)
    }

    suspend fun setMembers(db: Int, key: String, limit: Int = 500): List<String> =
        execute { jedis ->
            jedis.select(db)
            val members = jedis.smembers(key)
            if (members.size <= limit) members.toList() else members.take(limit)
        }

    suspend fun setAdd(db: Int, key: String, member: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.sadd(key, member)
    }

    suspend fun setRemove(db: Int, key: String, member: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.srem(key, member)
    }

    // ---------------- ZSet ----------------

    suspend fun zsetSize(db: Int, key: String): Long = execute { jedis ->
        jedis.select(db)
        jedis.zcard(key)
    }

    suspend fun zsetRange(db: Int, key: String, offset: Long, count: Int): List<ZEntry> =
        execute { jedis ->
            jedis.select(db)
            jedis.zrangeWithScores(key, offset, offset + count - 1).map { tuple: Tuple ->
                ZEntry(tuple.element, tuple.score)
            }
        }

    suspend fun zsetAdd(db: Int, key: String, member: String, score: Double): Long =
        execute { jedis ->
            jedis.select(db)
            jedis.zadd(key, score, member)
        }

    suspend fun zsetRemove(db: Int, key: String, member: String): Long =
        execute { jedis ->
            jedis.select(db)
            jedis.zrem(key, member)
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
