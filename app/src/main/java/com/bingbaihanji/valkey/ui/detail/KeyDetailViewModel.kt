package com.bingbaihanji.valkey.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.client.ValkeyClient
import com.bingbaihanji.valkey.data.model.KeyType
import com.bingbaihanji.valkey.data.model.ZEntry
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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

class KeyDetailViewModel(
    container: AppContainer,
    private val db: Int,
    initialKey: String,
) : ViewModel() {

    private val client: ValkeyClient = container.client
    private var currentKey: String = initialKey

    private val _state = MutableStateFlow(KeyDetailUiState(keyName = initialKey))
    val state: StateFlow<KeyDetailUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _deleted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val deleted: SharedFlow<Unit> = _deleted.asSharedFlow()

    private var reloadJob: Job? = null
    private val loadingMore = AtomicBoolean(false)

    init {
        reload()
    }

    fun reload() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(keyName = currentKey, loading = true, error = null)
            try {
                val type = client.typeOf(db, currentKey)
                val ttl = client.ttlOf(db, currentKey)
                _state.value = when (type) {
                    KeyType.NONE -> KeyDetailUiState(
                        keyName = currentKey,
                        loading = false,
                        type = type,
                        ttlSeconds = ttl,
                        error = "键不存在或已删除",
                    )

                    KeyType.STRING -> {
                        val value = client.getString(db, currentKey) ?: ""
                        val length = client.stringLength(db, currentKey)
                        KeyDetailUiState(
                            keyName = currentKey,
                            loading = false,
                            type = type,
                            ttlSeconds = ttl,
                            stringValue = value,
                            stringLength = length,
                        )
                    }

                    KeyType.HASH -> {
                        val total = client.hashSize(db, currentKey)
                        val entries = client.hashEntries(db, currentKey, HASH_PAGE)
                            .entries
                            .sortedBy { it.key }
                            .map { it.key to it.value }
                        KeyDetailUiState(
                            keyName = currentKey,
                            loading = false,
                            type = type,
                            ttlSeconds = ttl,
                            hashEntries = entries,
                            hashTotal = total,
                        )
                    }

                    KeyType.LIST -> {
                        val total = client.listSize(db, currentKey)
                        val values = client.listRange(db, currentKey, 0, LIST_PAGE)
                        KeyDetailUiState(
                            keyName = currentKey,
                            loading = false,
                            type = type,
                            ttlSeconds = ttl,
                            listValues = values,
                            listTotal = total,
                        )
                    }

                    KeyType.SET -> {
                        val total = client.setSize(db, currentKey)
                        val members = client.setMembers(db, currentKey, SET_PAGE)
                        KeyDetailUiState(
                            keyName = currentKey,
                            loading = false,
                            type = type,
                            ttlSeconds = ttl,
                            setMembers = members,
                            setTotal = total,
                        )
                    }

                    KeyType.ZSET -> {
                        val total = client.zsetSize(db, currentKey)
                        val entries = client.zsetRange(db, currentKey, 0, ZSET_PAGE)
                        KeyDetailUiState(
                            keyName = currentKey,
                            loading = false,
                            type = type,
                            ttlSeconds = ttl,
                            zsetEntries = entries,
                            zsetTotal = total,
                        )
                    }

                    KeyType.STREAM, KeyType.OTHER -> KeyDetailUiState(
                        keyName = currentKey,
                        loading = false,
                        type = type,
                        ttlSeconds = ttl,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    loading = false,
                    error = "加载失败：${e.message ?: "未知错误"}",
                )
            }
        }
    }

    fun loadMoreList() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.type != KeyType.LIST) return
        if (snapshot.listValues.size.toLong() >= snapshot.listTotal) return
        if (!loadingMore.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val offset = _state.value.listValues.size.toLong()
                val more = client.listRange(db, currentKey, offset, LIST_PAGE)
                _state.value = _state.value.copy(
                    listValues = _state.value.listValues + more,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emitError("加载更多失败", e)
            } finally {
                loadingMore.set(false)
            }
        }
    }

    fun saveString(value: String) {
        perform("保存 String 值失败") {
            client.setString(db, currentKey, value)
        }
    }

    fun setTtl(seconds: Long) {
        if (seconds <= 0) {
            emitValidation("过期时间必须大于 0 秒")
            return
        }
        perform("设置过期时间失败") {
            if (!client.expireKey(db, currentKey, seconds)) error("键不存在或已删除")
        }
    }

    fun persistTtl() {
        perform("移除过期时间失败") {
            client.persistKey(db, currentKey)
        }
    }

    fun rename(newKey: String) {
        if (newKey.isBlank()) {
            emitValidation("新键名不能为空")
            return
        }
        if (newKey == currentKey) {
            emitValidation("新键名与原键名相同")
            return
        }
        perform("重命名失败") {
            client.renameKey(db, currentKey, newKey)
            currentKey = newKey
        }
    }

    fun deleteKey() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.deleteKey(db, currentKey)) {
                    _deleted.tryEmit(Unit)
                } else {
                    _events.tryEmit("删除失败：键不存在或已删除")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emitError("删除失败", e)
            }
        }
    }

    fun hashAdd(field: String, value: String) {
        if (field.isBlank()) {
            emitValidation("字段名不能为空")
            return
        }
        if (value.isBlank()) {
            emitValidation("字段值不能为空")
            return
        }
        perform("添加字段失败") {
            client.hashSet(db, currentKey, field, value)
        }
    }

    fun hashUpdate(field: String, value: String) {
        if (field.isBlank()) {
            emitValidation("字段名不能为空")
            return
        }
        if (value.isBlank()) {
            emitValidation("字段值不能为空")
            return
        }
        perform("更新字段失败") {
            client.hashSet(db, currentKey, field, value)
        }
    }

    fun hashDelete(field: String) {
        if (field.isBlank()) {
            emitValidation("字段名不能为空")
            return
        }
        perform("删除字段失败") {
            client.hashDelete(db, currentKey, field)
        }
    }

    fun listPush(value: String, left: Boolean) {
        if (value.isBlank()) {
            emitValidation("插入值不能为空")
            return
        }
        perform(if (left) "左侧插入失败" else "右侧插入失败") {
            client.listPush(db, currentKey, value, left)
        }
    }

    fun listSet(index: Long, value: String) {
        if (index < 0) {
            emitValidation("索引必须为非负整数")
            return
        }
        if (value.isBlank()) {
            emitValidation("元素值不能为空")
            return
        }
        perform("修改元素失败") {
            client.listSet(db, currentKey, index, value)
        }
    }

    fun listRemoveValue(value: String) {
        if (value.isBlank()) {
            emitValidation("要删除的值不能为空")
            return
        }
        perform("删除元素失败") {
            if (client.listRemoveValue(db, currentKey, value) == 0L) error("未找到匹配的元素")
        }
    }

    fun setAdd(member: String) {
        if (member.isBlank()) {
            emitValidation("成员不能为空")
            return
        }
        perform("添加成员失败") {
            client.setAdd(db, currentKey, member)
        }
    }

    fun setDelete(member: String) {
        if (member.isBlank()) {
            emitValidation("成员不能为空")
            return
        }
        perform("删除成员失败") {
            if (client.setRemove(db, currentKey, member) == 0L) error("成员不存在")
        }
    }

    fun zsetAdd(member: String, score: Double) {
        if (member.isBlank()) {
            emitValidation("成员不能为空")
            return
        }
        if (score.isNaN() || score.isInfinite()) {
            emitValidation("分数必须是有效数字")
            return
        }
        perform("保存成员分数失败") {
            client.zsetAdd(db, currentKey, member, score)
        }
    }

    fun zsetDelete(member: String) {
        if (member.isBlank()) {
            emitValidation("成员不能为空")
            return
        }
        perform("删除成员失败") {
            if (client.zsetRemove(db, currentKey, member) == 0L) error("成员不存在")
        }
    }

    private fun perform(action: String, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emitError(action, e)
            }
        }
    }

    private fun emitError(action: String, error: Throwable) {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
        _events.tryEmit("$action：$detail")
    }

    private fun emitValidation(message: String) {
        _events.tryEmit(message)
    }

    private companion object {
        const val HASH_PAGE = 500
        const val LIST_PAGE = 200
        const val SET_PAGE = 500
        const val ZSET_PAGE = 500
    }
}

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
