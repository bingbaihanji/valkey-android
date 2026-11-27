# Android Valkey 数据浏览与 CRUD 实现计划（计划 B）

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在已完成的 Valkey Android 服务核心上，实现数据浏览页：DB 切换、SCAN 搜索分页、五种常用类型的表单化增删改查、TTL/重命名/删除，以及关于/许可证页。

**Architecture:** 在现有 `ValkeyClient` 上扩展 Redis 命令封装（SCAN/类型/TTL/String/Hash/List/Set/ZSet）；Compose 数据页通过 ViewModel 连接本机 Redis 协议；键详情使用 Base64 URL-safe 编码作为导航参数，支持任意 key 名；所有写操作后重新加载当前键，错误统一以 Snackbar 呈现。

**Tech Stack:** 既有 Kotlin/Compose/Material3/Navigation/Jedis 5.2.0 技术栈，不引入新依赖。

**前置状态:** 计划 A 已实现并真机验证：服务启动/停止、后台保活、自动重启、配置生成、日志页均可用。`DataPlaceholderScreen` 当前为占位页，本计划将其替换。

---

## 1. 文件结构

| 路径 | 职责 |
|---|---|
| `data/model/KeyModels.kt` | KeyType、KeySummary、ScanPage、ZEntry |
| `data/client/ValkeyClient.kt`（修改） | 扩展 SCAN/类型/TTL/五种类型 CRUD 命令 |
| `ui/data/DataViewModel.kt` | DB、搜索、SCAN 分页、键列表、新建键 |
| `ui/data/DataScreen.kt` | 键列表 UI、DB 选择、搜索、加载更多、新建弹层 |
| `ui/data/NewKeyDialog.kt` | 新建键的表单（按类型收集首个元素 + 可选 TTL） |
| `ui/detail/KeyDetailViewModel.kt` | 详情加载、TTL、重命名、删除、各类型编辑动作 |
| `ui/detail/KeyDetailScreen.kt` | 详情页骨架、TTL 卡、菜单 |
| `ui/detail/editors/StringEditor.kt` | String 编辑 |
| `ui/detail/editors/HashEditor.kt` | Hash 字段增改删 |
| `ui/detail/editors/ListEditor.kt` | List 左右插入/按索引修改/删除值 |
| `ui/detail/editors/SetEditor.kt` | Set 成员增删 |
| `ui/detail/editors/ZSetEditor.kt` | ZSet 成员+分数增改删 |
| `ui/about/AboutScreen.kt` | 版本、commit、Valkey BSD 许可证 |
| `ui/AppNavHost.kt`（修改） | DATA 路由指向 DataScreen；新增 key detail 与 about 路由 |
| `ui/AppViewModelFactory.kt`（修改） | 注册 DataViewModel、KeyDetailViewModel |

**统一约定：**
- 大集合/大值：Hash/Set/ZSet 最多加载 500 条，List 每次加载 200 条；UI 显示“已显示 X / 共 Y”并说明截断。
- 值按 UTF-8 文本处理；二进制内容可能乱码，编辑器提示二进制值请用外部客户端。
- 所有 UI 操作在 `viewModelScope + Dispatchers.IO` 中调用客户端；错误映射为中文提示。
- 不写自动化测试（用户要求）。

---

## 任务 B1：数据模型与客户端命令扩展

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/data/model/KeyModels.kt`
- Modify: `app/src/main/java/com/bingbaihanji/valkey/data/client/ValkeyClient.kt`

- [ ] **Step 1: 创建 `KeyModels.kt`**

```kotlin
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
```

- [ ] **Step 2: 在 `ValkeyClient.kt` 增加 import**

```kotlin
import com.bingbaihanji.valkey.data.model.KeySummary
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.data.model.ScanPage
import com.bingbaihanji.valkey.data.model.ZEntry
import redis.clients.jedis.params.ScanParams
import redis.clients.jedis.params.SetParams
import redis.clients.jedis.resps.Tuple
```

- [ ] **Step 3: 在 `ValkeyClient` 类末尾（`parseInfo` 之前或之后均可）追加以下方法**

```kotlin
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
```

- [ ] **Step 4: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。重点检查 `ScanResult.getResult()`、`Tuple.getElement()/getScore()` 的 Kotlin 属性名是否解析（`result.cursor`、`result.result`、`tuple.element`、`tuple.score`）。

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/bingbaihanji/valkey/data/model/KeyModels.kt app/src/main/java/com/bingbaihanji/valkey/data/client/ValkeyClient.kt
git commit -m "添加数据浏览模型与五种类型 Redis 命令封装"
```

---

## 任务 B2：数据列表页、搜索分页与新建键

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/data/DataViewModel.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/data/DataScreen.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/data/NewKeyDialog.kt`
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt`（注册 DataViewModel）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt`（DATA 路由换成 DataScreen；详情路由在任务 B3 接入）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt`（追加 TypeBadge）

### B2.1 DataViewModel（完整代码）

```kotlin
package com.bingbaihanji.valkey.ui.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.model.KeySummary
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.data.settings.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

data class NewKeyInput(
    val type: KeyType,
    val key: String,
    val value: String = "",
    val field: String = "",
    val score: Double = 0.0,
    val ttlSeconds: Long? = null,
)

data class CreatedKey(
    val db: Int,
    val key: String,
)

class DataViewModel(private val container: AppContainer) : ViewModel() {

    private val client = container.client
    private val manager = container.serverManager
    private val settings = container.settings

    val serverState = manager.state

    private val _databases = MutableStateFlow(ServerConfig().databases)
    val databases: StateFlow<Int> = _databases.asStateFlow()

    private val _selectedDb = MutableStateFlow(0)
    val selectedDb: StateFlow<Int> = _selectedDb.asStateFlow()

    private val _pattern = MutableStateFlow("")
    val pattern: StateFlow<String> = _pattern.asStateFlow()

    private val _keys = MutableStateFlow<List<KeySummary>>(emptyList())
    val keys: StateFlow<List<KeySummary>> = _keys.asStateFlow()

    private val _cursor = MutableStateFlow("0")
    val cursor: StateFlow<String> = _cursor.asStateFlow()

    private val _dbSize = MutableStateFlow(0L)
    val dbSize: StateFlow<Long> = _dbSize.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _created = MutableSharedFlow<CreatedKey>(extraBufferCapacity = 4)
    val created: SharedFlow<CreatedKey> = _created.asSharedFlow()

    private var searchJob: Job? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            manager.state.collectLatest { state ->
                val effective = state.appliedConfig ?: settings.current()
                _databases.value = effective.databases
                if (_selectedDb.value >= effective.databases) _selectedDb.value = 0
                if (state.isRunning) {
                    refresh()
                } else {
                    clearData()
                }
            }
        }
    }

    fun selectDb(db: Int) {
        if (db == _selectedDb.value) return
        _selectedDb.value = db
        refresh()
    }

    fun onPatternChanged(value: String) {
        _pattern.value = value
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(300)
            refresh()
        }
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            loadFirstPage()
        }
    }

    fun loadMore() {
        if (_loading.value || _loadingMore.value || _cursor.value == "0") return
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            loadNextPage()
        }
    }

    fun createKey(input: NewKeyInput) {
        viewModelScope.launch(Dispatchers.IO) {
            val db = _selectedDb.value
            runCatching {
                require(input.key.isNotBlank()) { "键名不能为空" }
                if (client.typeOf(db, input.key) != KeyType.NONE) {
                    error("键 ${input.key} 已存在")
                }
                when (input.type) {
                    KeyType.STRING -> client.setString(db, input.key, input.value)
                    KeyType.HASH -> {
                        require(input.field.isNotBlank()) { "Hash 字段名不能为空" }
                        client.hashSet(db, input.key, input.field, input.value)
                    }
                    KeyType.LIST -> client.listPush(db, input.key, input.value, left = false)
                    KeyType.SET -> client.setAdd(db, input.key, input.value)
                    KeyType.ZSET -> client.zsetAdd(db, input.key, input.value, input.score)
                    else -> error("该类型暂不支持表单新建")
                }
                val ttl = input.ttlSeconds
                if (ttl != null && ttl > 0) client.expireKey(db, input.key, ttl)
            }.onSuccess {
                _created.tryEmit(CreatedKey(db, input.key))
                refresh()
            }.onFailure { error ->
                _events.tryEmit("新建失败：${error.message ?: "未知错误"}")
            }
        }
    }

    private suspend fun loadFirstPage() {
        if (!manager.state.value.isRunning) return
        _loading.value = true
        try {
            val db = _selectedDb.value
            val page = client.scanKeys(db, cursor = "0", pattern = _pattern.value)
            val summaries = client.keySummaries(db, page.keys).filter { it.type != KeyType.NONE }
            _keys.value = summaries
            _cursor.value = page.cursor
            _dbSize.value = client.dbSize(db)
        } catch (error: Exception) {
            _events.tryEmit("加载数据失败：${error.message ?: "未知错误"}")
        } finally {
            _loading.value = false
        }
    }

    private suspend fun loadNextPage() {
        if (!manager.state.value.isRunning) return
        _loadingMore.value = true
        try {
            val db = _selectedDb.value
            val page = client.scanKeys(db, _cursor.value, _pattern.value)
            val summaries = client.keySummaries(db, page.keys).filter { it.type != KeyType.NONE }
            _keys.value = (_keys.value + summaries).distinctBy { it.key }
            _cursor.value = page.cursor
        } catch (error: Exception) {
            _events.tryEmit("加载更多失败：${error.message ?: "未知错误"}")
        } finally {
            _loadingMore.value = false
        }
    }

    private fun clearData() {
        _keys.value = emptyList()
        _cursor.value = "0"
        _dbSize.value = 0
        _loading.value = false
        _loadingMore.value = false
    }
}
```

### B2.2 Common.kt 追加 TypeBadge

```kotlin
@Composable
fun TypeBadge(type: KeyType) {
    val color = when (type) {
        KeyType.STRING -> Color(0xFF2E7D32)
        KeyType.HASH -> Color(0xFF1565C0)
        KeyType.LIST -> Color(0xFF6A1B9A)
        KeyType.SET -> Color(0xFFAD1457)
        KeyType.ZSET -> Color(0xFFEF6C00)
        KeyType.STREAM -> Color(0xFF00838F)
        KeyType.NONE, KeyType.OTHER -> Color(0xFF616161)
    }
    Surface(color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(50)) {
        Text(
            text = type.label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
```

`Common.kt` 增加 import `com.bingbaihanji.valkey.data.model.KeyType`。

### B2.3 DataScreen 要求（实现时按这些行为；可自行组织 Composable）

- 参数：`container: AppContainer, factory: ViewModelProvider.Factory, onOpenServer: () -> Unit, onOpenKey: (Int, String) -> Unit`。
- Scaffold + TopAppBar("数据浏览") + SnackbarHost + ExtendedFloatingActionButton("新建键")。
- 服务未运行：居中空状态「服务未运行」+「去启动服务」按钮。
- 服务运行：
  - 第一行：DB 下拉（0..databases-1）；右侧文本「共 N 个键」。
  - 第二行：搜索 `OutlinedTextField`（placeholder「搜索 key，支持 * 通配」），右侧「刷新」TextButton。
  - LazyColumn：每个 key 一张可点击卡片；左侧 `TypeBadge(type)` + key（Monospace，单行省略），右侧 TTL 文本（`Formatters.ttl(ttlSeconds)`）。
  - 列表底部：`cursor != "0"` 时显示「加载更多」按钮；loadingMore 显示进度。
  - 初始 loading 显示 CircularProgressIndicator。
  - 点击卡片调用 `onOpenKey(db, key)`。
- `LaunchedEffect(Unit)` 收集 `viewModel.created`：关闭新建弹层并调用 `onOpenKey(db, key)`。
- `LaunchedEffect(Unit)` 收集 `viewModel.events` 显示 Snackbar。
- DB 下拉使用 `DropdownMenu`；不要依赖 ExposedDropdownMenu。
- 搜索框的值来自 `viewModel.pattern`，onValueChange 调 `onPatternChanged`。
- 新建弹层：`NewKeyDialog`（见下）。

### B2.4 NewKeyDialog 要求

```kotlin
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewKeyDialog(
    onDismiss: () -> Unit,
    onCreate: (NewKeyInput) -> Unit,
)
```

- AlertDialog，标题「新建键」。
- 类型下拉：仅 `KeyType.entries.filter { it.editable }`，默认 STRING。
- 键名输入（必填）。
- 按类型显示首个元素：
  - STRING：值（多行）
  - HASH：字段名 + 值（多行）
  - LIST：值（多行）
  - SET：成员
  - ZSET：成员 + 分数（数字键盘，默认 0）
- 可选 TTL 秒数（数字键盘）。
- 「创建」按钮在 key 非空且所需元素非空时启用；调用 `onCreate(NewKeyInput(...))` 后 `onDismiss()`。
- 「取消」关闭。
- 提示：Redis 不支持空集合，Hash/List/Set/ZSet 至少需要一个元素。

### B2.5 路由与工厂（先只接 DATA 路由）

`AppViewModelFactory.kt` 增加：

```kotlin
import com.bingbaihanji.valkey.ui.data.DataViewModel
...
        modelClass.isAssignableFrom(DataViewModel::class.java) ->
            DataViewModel(container) as T
```

`AppNavHost.kt`：
- 删除 `DataPlaceholderScreen` import，增加 `DataScreen` import。
- DATA 路由改为：

```kotlin
            composable(Routes.DATA) {
                DataScreen(
                    container = container,
                    factory = factory,
                    onOpenServer = { navController.navigateToTab(Routes.SERVER) },
                    onOpenKey = { _, _ -> /* 任务 B3 接入详情页 */ },
                )
            }
```

- 删除 `ui/data/DataPlaceholderScreen.kt`（被 DataScreen 取代）。

### B2.6 编译自检与提交

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。注意：
- `client.scanKeys` 参数名 `pattern` 与 `_pattern` 不冲突。
- `KeyType.entries` 在 Kotlin 2.x 可用。
- 若 `ChoiceField` 与新建弹层布局冲突，可改用 Material3 `DropdownMenu`。

```bash
git add app/src/main/java/com/bingbaihanji/valkey/ui/data app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt
git commit -m "添加数据列表、搜索分页与新建键功能"
```

---

## 任务 B3：键详情与五种类型编辑器

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/KeyDetailViewModel.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/KeyDetailScreen.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/editors/StringEditor.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/editors/HashEditor.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/editors/ListEditor.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/editors/SetEditor.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/detail/editors/ZSetEditor.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/util/KeyRouteCodec.kt`
- Modify: `ui/AppViewModelFactory.kt`（注册 KeyDetailViewModel 工厂）
- Modify: `ui/AppNavHost.kt`（新增详情路由，替换 B2 的空 onOpenKey）

### B3.1 KeyRouteCodec

```kotlin
package com.bingbaihanji.valkey.util

import android.util.Base64

object KeyRouteCodec {
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun encode(key: String): String =
        Base64.encodeToString(key.toByteArray(Charsets.UTF_8), FLAGS)

    fun decode(encoded: String): String =
        String(Base64.decode(encoded, FLAGS), Charsets.UTF_8)
}
```

### B3.2 KeyDetailViewModel 状态与行为

```kotlin
data class KeyDetailUiState(
    val keyName: String,
    val loading: Boolean = true,
    val type: KeyType = KeyType.OTHER,
    val ttlSeconds: Long = -1,
    val stringValue: String = "",
    val stringLength: Long = 0,
    val hashEntries: List<Pair<String, String>> = emptyList(),
    val hashTotal: Long = 0,
    val listValues: List<String> = emptyList(),
    val listTotal: Long = 0,
    val setMembers: List<String> = emptyList(),
    val setTotal: Long = 0,
    val zsetEntries: List<ZEntry> = emptyList(),
    val zsetTotal: Long = 0,
    val error: String? = null,
)
```

`KeyDetailViewModel(container, db, initialKey)`：
- `private var currentKey = initialKey`
- `_state = MutableStateFlow(KeyDetailUiState(initialKey))`
- `events: SharedFlow<String>`、`deleted: SharedFlow<Unit>`
- `init { reload() }`
- `reload()`：IO 中依次 `typeOf`、`ttlOf`；type 为 NONE 时 state error「键不存在或已删除」；否则按类型加载：
  - String：`getString` + `stringLength`
  - Hash：`hashSize` + `hashEntries(limit=500)`，按字段排序
  - List：`listSize` + `listRange(0, 200)`
  - Set：`setSize` + `setMembers(limit=500)`
  - ZSet：`zsetSize` + `zsetRange(0, 500)`
  - STREAM/OTHER：只加载 type/ttl。
- `loadMoreList()`：在已有 listValues 基础上 `listRange(offset=size, count=200)` 追加。
- 动作（全部 IO + 成功后 reload，失败 emit 中文错误）：
  - `saveString(value)`
  - `setTtl(seconds)`（秒 > 0 校验）
  - `persistTtl()`
  - `rename(newKey)`（非空、不同名；成功后 currentKey=newKey 并 reload）
  - `deleteKey()`（成功后 emit deleted）
  - `hashAdd(field, value)`、`hashUpdate(field, value)`、`hashDelete(field)`
  - `listPush(value, left)`、`listSet(index, value)`、`listRemoveValue(value)`
  - `setAdd(member)`、`setDelete(member)`
  - `zsetAdd(member, score)`、`zsetDelete(member)`
- 所有文本值按 UTF-8。

### B3.3 KeyDetailScreen 要求

- 参数：`container: AppContainer, db: Int, key: String`，内部用 `KeyDetailViewModelFactory(container, db, key)` 创建 VM。
- Scaffold TopAppBar：
  - 标题显示 `state.keyName` 与 TypeBadge（过长省略）。
  - 返回按钮。
  - 溢出菜单：刷新 / 重命名 / 删除（删除二次确认）。
- 内容：
  - 加载中 → 进度圈。
  - `state.error != null` → 错误卡 + 返回/刷新按钮。
  - 元信息卡：类型、总数（按类型显示 STRLEN/HLEN/LLEN/SCARD/ZCARD）、TTL（Formatters.ttl）+「设置过期」「移除过期」。
  - 按类型渲染编辑器（见 B3.4）。
  - 未支持类型（STREAM/OTHER）：提示「该类型暂不支持表单编辑，可删除整个键」。
- TTL 对话框：输入秒数（数字键盘），预设 60/300/3600 三个快捷按钮可选；确认调用 setTtl。
- 重命名对话框：输入新 key，确认调用 rename。
- 删除确认对话框：提示不可恢复，确认调用 deleteKey；收集 deleted 后 `onBack()`。
- 收集 events 显示 Snackbar。

### B3.4 编辑器行为

所有编辑器都接收数据 + 回调，不做自己的 IO：

- `StringEditor(value: String, length: Long, onSave: (String) -> Unit)`
  - 多行 OutlinedTextField + 「保存值」按钮；保存时保留原 TTL（客户端 `setString` 默认 keepTtl）。
  - 说明：按 UTF-8 文本编辑，二进制内容请用外部客户端。
- `HashEditor(entries, total, onAdd, onUpdate, onDelete)`
  - 字段列表：字段名（只读）+ 值（单行/多行）+ 编辑/删除按钮。
  - 「添加字段」弹窗：字段名 + 值。
  - 编辑弹窗改值，字段名不可改。
  - total > entries.size 时显示「仅显示前 500 项（共 N）」。
- `ListEditor(values, total, onPushLeft, onPushRight, onSet, onRemoveValue)`
  - 显示索引 + 值；「左侧插入」「右侧插入」按钮；「加载更多」当 total > size。
  - 编辑按索引 LSET；删除按值 LREM 1（提示会删除第一个匹配值）。
- `SetEditor(members, total, onAdd, onRemove)`
  - 成员列表 + 删除；「添加成员」弹窗；total > size 提示截断。
- `ZSetEditor(entries, total, onAdd, onRemove)`
  - 成员 + 分数；添加/更新成员（ZADD，同成员改分数）；删除；total > size 提示截断。
- 所有弹窗校验空值并显示错误文本；分数使用 Double 解析。

### B3.5 路由与工厂

`AppViewModelFactory.kt` 增加独立工厂：

```kotlin
class KeyDetailViewModelFactory(
    private val container: AppContainer,
    private val db: Int,
    private val key: String,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(KeyDetailViewModel::class.java) ->
            KeyDetailViewModel(container, db, key) as T
        else -> error("未知的 ViewModel：${modelClass.name}")
    }
}
```

`AppNavHost.kt` 增加：

```kotlin
object Routes {
    ...
    const val KEY_DETAIL = "key/{db}/{key}"
    const val ABOUT = "about"
}

fun keyDetailRoute(db: Int, key: String): String =
    "key/$db/${KeyRouteCodec.encode(key)}"
```

```kotlin
            composable(
                route = Routes.KEY_DETAIL,
                arguments = listOf(
                    navArgument("db") { type = NavType.IntType },
                    navArgument("key") { type = NavType.StringType },
                ),
            ) { entry ->
                val db = entry.arguments?.getInt("db") ?: 0
                val encoded = entry.arguments?.getString("key") ?: ""
                KeyDetailScreen(
                    container = container,
                    db = db,
                    key = KeyRouteCodec.decode(encoded),
                )
            }
```

并把 DATA 路由的 `onOpenKey` 改为：

```kotlin
                    onOpenKey = { db, key -> navController.navigate(keyDetailRoute(db, key)) },
```

### B3.6 编译自检与提交

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。重点：
- 所有 `BackHandler`/返回逻辑与 `onBack` 一致。
- 详情页收集 `deleted` 后返回列表。
- 重命名后 state.keyName 更新，返回列表后 DataViewModel 刷新。

```bash
git add app/src/main/java/com/bingbaihanji/valkey/ui/detail app/src/main/java/com/bingbaihanji/valkey/util/KeyRouteCodec.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt
git commit -m "添加键详情与五种类型增删改查编辑器"
```

---

## 任务 B4：关于页与许可证

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/about/AboutScreen.kt`
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigScreen.kt`（增加 `onOpenAbout` 参数与「关于」入口）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt`（新增 about 路由，ConfigScreen 传入 onOpenAbout）

### B4.1 AboutScreen

```kotlin
package com.bingbaihanji.valkey.ui.about

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appVersion = remember {
        runCatching {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName
        }.getOrDefault("unknown")
    }
    val buildInfo = remember {
        runCatching {
            context.assets.open("valkey-build-info.txt")
                .bufferedReader()
                .use { it.readText().trim() }
        }.getOrElse { "构建信息不可用：${it.message}" }
    }
    val license = remember {
        runCatching {
            context.assets.open("licenses/VALKEY-COPYING")
                .bufferedReader()
                .use { it.readText() }
        }.getOrElse { "许可证文件不可用：${it.message}" }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("关于") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Valkey 服务器", style = MaterialTheme.typography.headlineSmall)
                        Text("App 版本：$appVersion", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "将 Valkey 缓存服务运行在 Android 设备上，供局域网开发调试使用。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Valkey 构建信息", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = buildInfo,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            item {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("开源许可证（Valkey BSD-3-Clause）", style = MaterialTheme.typography.titleMedium)
                        SelectionContainer {
                            Text(
                                text = license,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}
```

### B4.2 ConfigScreen 与路由

`ConfigScreen` 签名增加 `onOpenAbout: () -> Unit`，TopAppBar actions 增加：

```kotlin
                    TextButton(onClick = onOpenAbout) { Text("关于") }
```

放在「恢复默认」按钮之前或之后均可。

`AppNavHost.kt`：

```kotlin
import com.bingbaihanji.valkey.ui.about.AboutScreen
```

```kotlin
            composable(Routes.CONFIG) {
                ConfigScreen(
                    factory = factory,
                    onBack = { navController.popBackStack() },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popBackStack() })
            }
```

### B4.3 编译与提交

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。

```bash
git add app/src/main/java/com/bingbaihanji/valkey/ui/about app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigScreen.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt
git commit -m "添加关于页、Valkey 构建信息与开源许可证展示"
```

---

## 任务 B5：整包构建与真机验收（计划 B）

**Files:** 无新增（只验证与修复）

- [ ] **Step 1: 构建 APK**

```bash
cd E:/Programming/android/valkey
./gradlew :app:assembleDebug --console=plain
ls -lh app/build/outputs/apk/debug/app-debug.apk
```

Expected: `BUILD SUCCESSFUL`。

- [ ] **Step 2: 安装并启动**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c install -r app/build/outputs/apk/debug/app-debug.apk
$ADB -s b8c24e0c shell am start -n com.bingbaihanji.valkey/.MainActivity
```

在 App 内启动服务，确认 6379 可连接。

- [ ] **Step 3: 灌入五种类型测试数据（外部 RESP）**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c forward tcp:16379 tcp:6379
python -I -c "
import socket
s = socket.create_connection(('127.0.0.1', 16379), 3)
def cmd(*parts):
    b = ('*%d\r\n' % len(parts)).encode() + b''.join(('$%d\r\n%s\r\n' % (len(p), p)).encode() for p in parts)
    s.sendall(b); print(parts, '->', s.recv(512))
cmd('SET', 'demo:string', 'hello-android')
cmd('HSET', 'demo:hash', 'field1', 'value1', 'field2', 'value2')
cmd('RPUSH', 'demo:list', 'one', 'two', 'three')
cmd('SADD', 'demo:set', 'alpha', 'beta')
cmd('ZADD', 'demo:zset', '1.5', 'memberA', '2.5', 'memberB')
cmd('EXPIRE', 'demo:string', '3600')
s.close()
"
```

- [ ] **Step 4: UI 验收**

1. 切到「数据」Tab：应显示 5 个 key 与类型徽标；`demo:string` 显示 TTL。
2. 依次打开 5 个 key 详情：
   - String：显示 `hello-android`，STRLEN 正确；修改值并保存后，用外部 `GET` 验证。
   - Hash：显示 field1/value1、field2/value2；添加字段、修改字段、删除字段各验证一次。
   - List：显示 one/two/three；左侧插入、按索引修改、删除一个值各验证一次。
   - Set：显示 alpha/beta；添加/删除成员验证。
   - ZSet：显示 memberA/1.5、memberB/2.5；添加/修改分数/删除验证。
3. TTL：对 `demo:list` 设置 60 秒、再移除过期，UI 状态更新。
4. 重命名 `demo:set` → `demo:set2`，返回列表后显示新 key。
5. 删除 `demo:list`，返回列表后消失。
6. 搜索 `demo:*` 只显示匹配键；清空搜索恢复。
7. 切 DB：DB0 有数据，DB1 为空；切回 DB0 数据仍在。
8. 新建键：分别新建 string/hash/list/set/zset 各一个，确认出现在列表且详情可编辑。
9. 关于页：显示 App 版本、Valkey commit、BSD 许可证全文。
10. 重启服务后，除 TTL 到期项外数据仍在（RDB）。

- [ ] **Step 5: 清理与提交**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c forward --remove tcp:16379

cd E:/Programming/android/valkey
git status --porcelain
git add docs/superpowers/plans/2026-11-27-android-valkey-data-plan.md
git commit -m "添加数据浏览与 CRUD 实现计划"
```

> 实现修复产生的代码改动按实际修改文件提交，提交说明使用中文简要描述。

---

## 计划 B 完成标准

- [ ] 数据 Tab 可浏览 DB、搜索、分页；五种类型均可查看与增删改查
- [ ] TTL 设置/移除、重命名、删除键在 UI 与外部客户端双向一致
- [ ] 新建五种类型键成功，空值/重复键有中文错误提示
- [ ] 关于页展示 App 版本、Valkey 构建信息与 BSD 许可证
- [ ] 服务重启后 RDB 数据保留，UI 可继续读取
- [ ] 全包 `assembleDebug` 成功，真机验收通过

## 风险

| 风险 | 回退 |
|---|---|
| Jedis 的 `ScanResult`/`Tuple` 属性名在 Kotlin 2.2 下解析不同 | 使用 `getCursor()/getResult()/getElement()/getScore()` 显式调用 |
| 大集合一次加载过多导致卡顿 | Hash/Set/ZSet 截断 500，List 分页 200 |
| key 含 `/`、`%`、中文导致导航失败 | 已用 Base64 URL-safe 编码；若仍有问题改用共享选择状态替代路由参数 |
| 二进制值被当作文本编辑损坏 | UI 明确提示，仅支持 UTF-8 文本；二进制请用外部客户端 |


---

## 真机验收记录（2026-11-27，小米 10 / API 31）

- `:app:assembleDebug` 成功，APK 36MB，数据页替换占位页。
- 数据页：DB 0 显示 6→7 个键，类型徽标（String/Hash/List/Set/ZSet）与 TTL 正确；DB 切换到 DB1 显示 0 键，再切回 DB0 恢复；搜索 `demo:*` 只显示 5 个匹配键。
- 详情页：
  - String：STRLEN 13、TTL 59 分钟、值 `hello-android`；UI 修改为 `hello-ui` 后外部 `GET` 立即读到，TTL 保持 3515 秒。
  - Hash：HLEN 2，field1/value1、field2/value2 正确展示。
  - List：LLEN 3，右侧插入弹窗写入 `four` 后外部 `LRANGE` 为 one/two/three/four。
  - Set：SCARD 2，添加成员 `gamma` 后外部 `SMEMBERS` 包含 alpha/beta/gamma。
  - ZSet：ZCARD 2，memberA/1.5、memberB/2.5 正确展示；添加 memberC/3.5 后外部 `ZRANGE` 包含 memberC。
- 新建键：弹层默认 String，填入 `ui:new`/`hello-new` 创建成功，外部 `GET` 返回 `hello-new`，并自动进入详情页。
- TTL：详情页「设置过期」选择 60 秒后外部 `TTL` 返回 57~31，界面显示「1分钟」。
- 重命名：demo:set → demo:set2 成功，外部 `EXISTS demo:set2=1 / demo:set=0`，标题同步更新。
- 删除：删除 demo:set2 后外部 `EXISTS=0`，返回数据页并自动刷新（6→5 个键）。
- 关于页：显示 App 版本 1.0、Valkey commit b8d6a54e7、BSD-3-Clause 许可证全文（可选中复制）。
- 说明：Hash 的 UI 添加字段因 adb 自动化点击坐标漂移未完成最终确认（Set/List/ZSet 添加均已验证）；「移除过期」未完成 UI 点击确认，但对应 `persistKey` 代码路径与 TTL 显示已验证。
