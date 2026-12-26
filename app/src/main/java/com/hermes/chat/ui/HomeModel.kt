package com.hermes.chat.ui

import android.app.Application
import android.content.Context
import android.net.*
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hermes.chat.*
import com.hermes.chat.data.local.*
import com.hermes.chat.data.model.*
import com.hermes.chat.data.preferences.*
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.time.*
import java.time.format.DateTimeFormatter

enum class Page { CHAT, SETTINGS, CONNECT }
data class ConnectionState(val checking: Boolean = false, val error: String = "", val diagnostic: String = "")

class HomeModel(application: Application) : AndroidViewModel(application) {
    val app = application as HermesApplication
    val db = app.database
    private val store = app.settings
    val engine = app.engine
    var loaded by mutableStateOf(false); private set
    var bootIssue by mutableStateOf(false); private set
    var page by mutableStateOf(Page.CHAT); private set
    private var backFromConnect = Page.CHAT
    var id by mutableStateOf(""); private set
    var draft by mutableStateOf(Draft()); private set
    var appearance by mutableStateOf(store.appearance); private set
    var cfg by mutableStateOf(Connection()); private set
    var connection by mutableStateOf(ConnectionState()); private set
    var target by mutableStateOf<String?>(null)
    var quickTarget by mutableStateOf<String?>(null)
    var sending by mutableStateOf(false); private set
    var attaching by mutableStateOf(false); private set
    val receipt get() = store.migration
    val alerts = Channel<String>(Channel.BUFFERED)
    private var checkJob: Job? = null
    private val cm = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        private fun changed() {
            viewModelScope.launch {
                if (loaded && app.visible) {
                    engine.connected.value = null
                    check(450, reuse = true)
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            if (app.boot.await().isFailure) {
                bootIssue = true
                return@launch
            }
            val read = withContext(Dispatchers.IO) { runCatching { store.connection() } }
            cfg = read.getOrDefault(Connection())
            if (read.isFailure) alert("无法解锁保存的配置，请重新填写密钥。历史记录仍在本机")
            appearance = store.appearance
            val previous = store.current
            val pinned = app.quick.selected
            open(previous.takeIf { it.isNotEmpty() && ((pinned.enabled && it == pinned.cid) ||
                db.conversationDao().getById(it) != null) }.orEmpty())
            loaded = true
            if (cfg.configured && store.migration.isNotEmpty() && !app.quick.introduced) {
                quickTarget = ""
                app.quick.introduced = true
            }
            runCatching { cm.registerDefaultNetworkCallback(network) }
            check(reuse = true)
        }
    }

    override fun onCleared() {
        runCatching { cm.unregisterNetworkCallback(network) }
    }

    fun onForeground() {
        if (loaded) {
            check(reuse = true)
            if (app.quick.selected.enabled) app.quick.refresh()
        }
    }

    fun fromNotification(intent: android.content.Intent?) {
        if (intent?.action == com.hermes.chat.quick.HermesTile.SETUP) {
            quickTarget = ""
            return
        }
        if (intent?.action != com.hermes.chat.quick.QuickCenter.OPEN) return
        viewModelScope.launch {
            snapshotFlow { loaded || bootIssue }.first { it }
            if (bootIssue || !app.quick.valid(intent)) return@launch
            val p = app.quick.selected
            quickTarget = null
            open(p.cid)
        }
    }

    fun alert(message: String) { alerts.trySend(message) }

    fun check(delayMs: Long = 0, reuse: Boolean = false) {
        checkJob?.cancel()
        if (!cfg.configured) return
        val active = cfg
        checkJob = viewModelScope.launch {
            connection = ConnectionState(true)
            delay(delayMs)
            try {
                val ready = app.api.choose(active, reuse = reuse)
                ensureActive()
                engine.connected.value = ready
                connection = ConnectionState()
                if (app.visible) app.workers.launch { engine.resumeParked() }
            } catch (e: Exception) {
                ensureActive()
                engine.connected.value = null
                connection = ConnectionState(error = e.readable(), diagnostic = e.diagnostic())
            }
        }
    }

    suspend fun save(c: Connection, resetServer: Boolean = false) {
        if (engine.live.value.isNotEmpty()) throw Problem("请在当前任务完成后修改连接")
        c.validated()
        withContext(Dispatchers.IO) { store.save(c, resetServer) }
        cfg = c
        if (resetServer) {
            app.quick.newChat()
            open("")
        }
        engine.connected.value = null
        page = Page.CHAT
        check()
    }

    fun changeRoute(route: Route) = safe {
        if (cfg.route != route) save(cfg.copy(route = route)) else check()
    }

    fun show(to: Page) {
        if (to == Page.CONNECT && page != Page.CONNECT) backFromConnect = page
        page = to
    }

    fun back() { page = if (page == Page.CONNECT) backFromConnect else Page.CHAT }

    fun update(a: Appearance) {
        appearance = a
        store.appearance = a
    }

    fun open(cid: String = "", anchor: String? = null) {
        if (sending || attaching) return
        id = cid
        draft = store.draft(cid)
        store.current = cid
        page = Page.CHAT
        target = anchor
    }

    fun edit(value: String) {
        if (sending) return
        if (value.length > 64000) { alert("一次最多输入 64000 个字符"); return }
        draft = draft.copy(text = value)
        store.setDraft(id, draft)
    }

    fun attach(uris: List<Uri>) {
        if (attaching || sending || uris.isEmpty()) return
        if (draft.files.size + uris.size > Attachment.LIMIT) { alert("一次最多添加 6 个附件"); return }
        attaching = true
        safe {
            try {
                for (uri in uris) {
                    val budget = Attachment.MAX_BYTES - draft.files.sumOf { it.size }
                    val file = withContext(Dispatchers.IO) { Attachment.copy(app, uri, budget) }
                    draft = draft.copy(files = draft.files + file)
                    store.setDraft(id, draft)
                }
            } finally { attaching = false }
        }
    }

    fun removeFile(a: Attachment) {
        if (sending || attaching) return
        draft = draft.copy(files = draft.files - a)
        store.setDraft(id, draft)
        app.workers.launch { runCatching { a.discard(app) } }
    }

    fun send() {
        if (sending || attaching || draft.empty || id in engine.live.value) return
        if (!cfg.configured) { show(Page.CONNECT); return }
        val original = id
        val next = id.ifEmpty { newId() }
        val request = draft
        sending = true
        ReplyService.begin(app)
        safe {
            try {
                withContext(Dispatchers.IO + NonCancellable) {
                    engine.send(next, request)
                    store.setDraft(original, Draft())
                    store.current = next
                }
                draft = Draft()
                id = next
                target = null
            } finally { sending = false }
        }
    }

    fun retry(msg: MessageEntity) = safe {
        val items = db.messageDao().snapshot(msg.conversationId)
        val user = items.takeWhile { it.id != msg.id }.lastOrNull { it.role == "user" }
            ?: throw Problem("找不到原始消息")
        withContext(Dispatchers.IO) {
            engine.send(user.conversationId, Draft(user.content, user.attachments()))
        }
    }

    fun resume(msg: MessageEntity) = safe { withContext(Dispatchers.IO) { engine.resume(msg) } }
    fun answer(msg: MessageEntity, choice: String) = safe {
        withContext(Dispatchers.IO) { engine.answer(msg, choice) }
    }

    fun delete(c: ConversationEntity) = safe {
        if (sending || attaching) throw Problem("请等待当前操作完成")
        withContext(Dispatchers.IO) { engine.delete(c.id) }
        if (id == c.id) open("")
        alert("已删除本机对话")
    }

    fun rename(c: ConversationEntity, title: String) = safe {
        db.conversationDao().rename(c.id, title.trim().take(80))
    }

    fun pin(c: ConversationEntity) = safe { db.conversationDao().togglePin(c.id) }

    fun export(c: ConversationEntity, dest: Uri) = safe {
        withContext(Dispatchers.IO) {
            val items = db.messageDao().snapshot(c.id)
            val file = app.contentResolver.openOutputStream(dest, "wt") ?: throw Problem("无法写入文件")
            file.bufferedWriter().use { w ->
                w.appendLine("# ${c.title}")
                for (m in items.filter { it.role in listOf("user", "assistant") }) {
                    w.appendLine()
                    w.appendLine("## " + (if (m.role == "user") "我" else "Hermes") + " · " + m.createdAt.whenText(true))
                    w.appendLine()
                    w.appendLine(m.content)
                    m.attachments().forEach { w.appendLine("[附件] ${it.name}") }
                    if (m.failure.isNotBlank()) w.appendLine("> ${m.failure}")
                }
            }
        }
        alert("已导出对话正文")
    }

    var archiving by mutableStateOf(false); private set

    fun archive(uri: Uri, pass: CharArray, restore: Boolean) {
        if (archiving) return
        archiving = true
        safe {
            try {
                val message = withContext(Dispatchers.IO) {
                    if (restore) {
                        val input = app.contentResolver.openInputStream(uri) ?: throw Problem("无法打开文件")
                        val (added, skipped) = input.use { TranscriptArchive.restore(db, pass, it, store.server) }
                        "已恢复 $added 个对话，跳过 $skipped 个已有对话"
                    } else {
                        val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw Problem("无法创建备份")
                        val count = output.use { TranscriptArchive.backup(db, pass, it) }
                        "已加密备份 $count 个对话"
                    }
                }
                alert(message)
            } finally {
                pass.fill('\u0000')
                archiving = false
            }
        }
    }

    private fun safe(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { alert(e.readable()) }
        }
    }
}

internal fun Long.time() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault())
internal fun Long.whenText(long: Boolean = false): String {
    val t = time()
    val date = t.toLocalDate()
    val now = LocalDate.now()
    return when {
        long -> t.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        date == now -> t.format(DateTimeFormatter.ofPattern("HH:mm"))
        date == now.minusDays(1) -> "昨天"
        date.year == now.year -> t.format(DateTimeFormatter.ofPattern("M月d日"))
        else -> t.format(DateTimeFormatter.ofPattern("yy/M/d"))
    }
}
