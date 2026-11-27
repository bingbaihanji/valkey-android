package com.bingbaihanji.valkey.ui.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.model.KeySummary
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.data.settings.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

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
