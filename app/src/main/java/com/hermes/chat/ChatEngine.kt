package com.hermes.chat

import androidx.room.withTransaction
import com.hermes.chat.data.local.*
import com.hermes.chat.data.model.*
import com.hermes.chat.data.preferences.Draft
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Live(val id: String, val label: String, val route: Route? = null, val stopping: Boolean = false)

internal fun newId(): String = UUID.randomUUID().toString()

/** A single writer per conversation. Room, not the Activity or a global buffer, owns the transcript. */
class ChatEngine(private val app: HermesApplication) {
    private val db = app.database
    private val messages = db.messageDao()
    private val chats = db.conversationDao()
    private val api = app.api
    private val settings = app.settings
    private val lock = Mutex()
    private val jobs = ConcurrentHashMap<String, Turn>()
    private val _live = MutableStateFlow<Map<String, Live>>(emptyMap())
    val live = _live.asStateFlow()
    val connected = MutableStateFlow<Ready?>(null)

    suspend fun recover() {
        for (m in messages.pending()) {
            if (m.runId.isBlank()) {
                messages.markFailed(m.id, "连接已中断，已保留收到的内容")
            } else {
                try { resume(m) } catch (_: Exception) { messages.markFailed(m.id, "未能恢复，请手动获取结果") }
            }
        }
    }

    suspend fun send(cid: String, draft: Draft, legacy: MessageEntity? = null,
                     expectedLast: String? = null, generation: String? = null) = lock.withLock {
        if (draft.empty) throw Problem("请输入消息")
        if (jobs.containsKey(cid)) throw Problem("当前对话仍在回复中")
        val cfg = settings.connection().validated()
        if (draft.files.size > Attachment.LIMIT || draft.files.sumOf { it.size } > Attachment.MAX_BYTES ||
            draft.files.any { !it.owned(app) }) throw Problem("请重新选择附件")
        val previous = messages.getLastNMessages(cid, 1).firstOrNull()?.createdAt ?: 0L
        val now = maxOf(System.currentTimeMillis(), previous + 1)
        val content = draft.text.trim()
        // Validate the combined prompt before changing the transcript or clearing the draft.
        ChatMessage("user", content, draft.files).prepare()
        val user = MessageEntity(newId(), cid, "user", content, now, attachmentsJson = Attachment.listToJson(draft.files))
        val bot = MessageEntity(newId(), cid, "assistant", "", now + 1, isStreaming = true)
        db.withTransaction {
            val c = chats.getById(cid)
            if (expectedLast != null) {
                val p = app.quick.selected
                val prev = messages.getLastNMessages(cid, 1).firstOrNull()
                if (!p.enabled || p.generation != generation || p.cid != cid || prev?.id.orEmpty() != expectedLast)
                    throw Problem("对话已更新，请检查最新消息后再发")
                if (prev != null && prev.requestJson.isNotBlank()) throw Problem("请先回到应用核对确认请求")
            }
            if (c != null && c.server.isNotEmpty() && c.server != settings.server) {
                throw Problem("此对话属于此前的小主机，请新建对话")
            }
            if (legacy != null) {
                val item = messages.getById(legacy.id)
                if (item != legacy || item.conversationId != cid || item.requestJson.isEmpty()
                    || messages.getLastNMessages(cid, 1).firstOrNull()?.id != item.id) throw Problem("此确认已过期")
                messages.update(item.copy(requestJson = ""))
            }
            if (c == null) {
                val title = content.ifBlank { draft.files.first().name }.lineSequence().first().take(46)
                chats.insert(ConversationEntity(cid, title, now, now, server = settings.server))
            } else chats.touch(cid, now)
            messages.insert(user)
            messages.insert(bot)
        }
        start(Turn(bot, cfg))
    }

    suspend fun resume(item: MessageEntity) = lock.withLock {
        val m = messages.getById(item.id) ?: throw Problem("找不到原消息")
        val c = chats.getById(m.conversationId) ?: throw Problem("找不到原对话")
        if (jobs.containsKey(c.id) || m.runId.isBlank() || (!m.isStreaming && !m.resumable)) throw Problem("当前任务无法恢复")
        if (c.server.isNotEmpty() && c.server != settings.server) throw Problem("请使用原小主机")
        val cfg = settings.connection().validated()
        val pending = m.copy(isStreaming = true, failure = "", requestJson = "")
        messages.update(pending)
        start(Turn(pending, cfg))
    }

    suspend fun delete(cid: String) = lock.withLock {
        if (jobs.containsKey(cid)) throw Problem("请先停止此对话中的任务")
        val files = messages.snapshot(cid).flatMap { it.attachments() } + settings.draft(cid).files
        db.withTransaction {
            messages.deleteByConversation(cid)
            chats.deleteById(cid)
        }
        settings.setDraft(cid, Draft())
        settings.setDraft("quick/$cid", Draft())
        app.quick.deleted(cid)
        files.forEach { runCatching { it.discard(app) } }
    }

    private fun start(turn: Turn) {
        val cid = turn.cid
        jobs[cid] = turn
        turn.status("正在连接")
        ReplyService.begin(app)
        turn.job = app.workers.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                turn.work()
            } finally {
                if (jobs.remove(cid, turn)) _live.update { map -> if (map[cid]?.id == turn.id) map - cid else map }
                app.quick.refresh()
            }
        }
    }

    fun stop(cid: String, expected: String? = null) {
        val turn = jobs[cid] ?: return
        if (expected != null && turn.id != expected) return
        turn.stopping = true
        turn.status("正在停止")
        turn.job?.cancel()
    }
    fun pauseAll() { jobs.values.forEach { it.job?.cancel() } }

    suspend fun answer(m: MessageEntity, choice: String) {
        val ask = ApprovalRequest.stored(m.requestJson) ?: throw Problem("请求已过期")
        if (ask.kind == "legacy") {
            if (choice !in ask.options || choice !in setOf("/approve", "/approve session", "/deny", "/reject")) {
                throw Problem("无效的请求")
            }
            send(m.conversationId, Draft(choice), legacy = m)
        } else {
            val turn = jobs[m.conversationId] ?: throw Problem("任务已结束")
            if (turn.id != m.id) throw Problem("请求已过期")
            turn.answer(ask, choice)
        }
    }

    private inner class Turn(private var row: MessageEntity, private val cfg: Connection) {
        val cid = row.conversationId
        val id = row.id
        @Volatile var job: Job? = null
        @Volatile var stopping = false
        private val content = StringBuilder(row.content)
        private val reasoning = StringBuilder(row.reasoning)
        private val tools = row.toolCalls().toMutableList()
        private val writes = Mutex()
        private val answers = Mutex()
        @Volatile private var selected: Ready? = null
        private var lastWrite = 0L
        private var ended = false
        private var pending: ApprovalRequest? = null

        fun status(label: String) {
            _live.update { it + (cid to Live(id, label, selected?.endpoint?.route, stopping)) }
        }

        private suspend fun route(fast: Boolean = true): Ready {
            val ready = api.choose(cfg, fast)
            selected = ready
            if (settings.server == chats.getById(cid)?.server) connected.value = ready
            row = row.copy(route = ready.endpoint.route.name)
            return ready
        }

        suspend fun work() {
            try {
                val ready = route()
                if (row.runId.isNotBlank()) {
                    reattach(ready)
                } else {
                    val history = makeHistory(messages.getLastNMessages(cid, 100).asReversed(), id)
                    val session = chats.getById(cid)?.session.orEmpty().ifEmpty { "android-$cid" }
                    status("等待 Hermes 回复")
                    val runs = history.last().attachments.isEmpty() &&
                        (cfg.protocol == Protocol.RUNS || (cfg.protocol == Protocol.AUTO && ready.runs))
                    if (runs) {
                        val run = api.create(cfg, ready, history, session, id)
                        row = row.copy(runId = run, resumable = true)
                        writes.withLock { persist() }
                        try {
                            api.watch(cfg, ready.endpoint, run, -1, ::receive)
                        } catch (e: IOException) {
                            currentCoroutineContext().ensureActive()
                            if (e is Status && e.code in setOf(401, 403)) throw e
                            reattach(ready)
                        }
                    } else api.chat(cfg, ready, history, ::receive)
                }
                if (!ended) throw Problem("未收到完成信号")
            } catch (_: CancellationException) {
                withContext(NonCancellable) {
                    val run = row.runId
                    var why = if (stopping) "已停止接收" else "后台连接已中断"
                    if (stopping && run.isNotBlank()) {
                        val ok = runCatching { api.stop(cfg, checkNotNull(selected).endpoint, run) }.isSuccess
                        why = if (ok) "任务已停止" else "已停止接收，未确认服务端是否停止"
                        if (ok) row = row.copy(resumable = false)
                    }
                    fail(why)
                }
            } catch (e: Exception) {
                withContext(NonCancellable) { fail(e.readable()) }
            } finally {
                withContext(NonCancellable) {
                    runCatching {
                        writes.withLock {
                            if (row.isStreaming) {
                                row = row.copy(isStreaming = false, failure = "回复中断")
                                pending = null
                            }
                            persist()
                        }
                        chats.touch(cid, maxOf(row.createdAt, System.currentTimeMillis()))
                        if (!stopping) app.quick.background(cid, if (row.failure.isBlank()) "有一条新回复" else "有一条回复需要检查")
                    }.onFailure { runCatching { messages.markFailed(id, "未能保存完整回复") } }
                }
            }
        }

        /** Once accepted, only read status or resume SSE. Never re-create a lost task. */
        private suspend fun reattach(initial: Ready) {
            var ready = initial
            var attempts = 0
            var poll = false
            val run = row.runId
            while (!ended) {
                currentCoroutineContext().ensureActive()
                try {
                    status(if (poll) "等待任务完成" else "正在恢复回复")
                    if (attempts > 0) {
                        delay(650L shl (attempts - 1).coerceIn(0, 3))
                        ready = route()
                    }
                    val state = api.state(cfg, ready.endpoint, run)
                    when (state.str("status")) {
                        "failed", "cancelled", "canceled", "completed", "interrupted" -> {
                            state.put("event", "run." + state.str("status"))
                            for (signal in Wire.parse(Frame("", state.toString(), null), run)) receive(signal, null)
                            return
                        }
                        "waiting_for_approval" -> {
                            state.optJSONObject("approval")?.let {
                                it.put("event", "approval.request").put("run_id", run)
                                Wire.parse(Frame("", it.toString(), null), run).forEach { s -> receive(s, null) }
                            }
                        }
                        "running", "queued", "starting", "stopping" -> Unit
                        else -> throw Problem("服务端任务状态未知")
                    }
                    if (poll || (row.wireSeq < 0 && content.isNotEmpty())) {
                        poll = true
                        attempts = 0
                        delay(2200)
                    } else {
                        try {
                            api.watch(cfg, ready.endpoint, run, row.wireSeq, ::receive)
                        } catch (e: Status) {
                            if (e.code !in setOf(404, 405, 410)) throw e
                            poll = true
                        }
                    }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (e is Status && e.code in setOf(401, 403, 404, 410)) throw e
                    if (++attempts > 4) throw e
                    if (attempts > 2) poll = true
                }
            }
        }

        private suspend fun fail(reason: String) = writes.withLock {
            if (!ended) {
                pending = null
                row = row.copy(failure = reason, isStreaming = false)
            }
        }

        suspend fun answer(ask: ApprovalRequest, choice: String) = answers.withLock {
            writes.withLock { if (pending != ask || ended || stopping) throw Problem("当前请求已过期") }
            api.answer(cfg, selected?.endpoint ?: throw Problem("尚未连接"), ask, choice)
            writes.withLock {
                if (pending == ask && !ended) {
                    pending = null
                    status("等待 Hermes 回复")
                    persist()
                }
            }
        }

        private suspend fun receive(signal: Signal, seq: Long?) = writes.withLock {
            if (ended) return@withLock
            if (seq != null) row = row.copy(wireSeq = seq)
            when (signal) {
                is Signal.Text -> {
                    if (appendBounded(signal.text)) status("正在回复")
                }
                is Signal.Note -> {
                    if (signal.replace) reasoning.clear()
                    if (reasoning.length < 80000) reasoning.append(signal.text.take(80000 - reasoning.length))
                    status("正在思考")
                }
                is Signal.Progress -> status(signal.text.ifBlank { "正在处理" })
                is Signal.Tool -> {
                    val t = signal.tool
                    val idx = if (t.id.isBlank()) {
                        if (t.status == "started") -1 else tools.indexOfLast { it.title == t.title && it.status == "started" }
                    } else tools.indexOfLast { it.id == t.id }
                    if (idx < 0) tools.add(t) else tools[idx] = t.copy(preview = t.preview.ifBlank { tools[idx].preview })
                    if (tools.size > 40) tools.removeAt(0)
                    status(if (t.status == "started") "正在使用 ${t.title}" else "正在处理")
                }
                is Signal.Ask -> {
                    pending = signal.request
                    status("等待你的确认")
                    app.quick.background(cid, "有一项请求需要确认")
                }
                Signal.Answered -> {
                    pending = null
                    status("等待 Hermes 回复")
                }
                is Signal.Final -> {
                    if (!signal.output.isNullOrBlank()) {
                        content.clear()
                        if (!appendBounded(signal.output)) { persist(); return@withLock }
                    }
                    val isLegacy = pending?.kind == "legacy"
                    if (!isLegacy) pending = null
                    val failure = if (content.isBlank() && !isLegacy) "Hermes 没有返回正文" else ""
                    row = row.copy(isStreaming = false, failure = failure, resumable = false)
                    if (signal.session.isNotBlank() && signal.session.length < 256) chats.setSession(cid, signal.session)
                    ended = true
                }
                is Signal.Failure -> {
                    if (!signal.partial.isNullOrBlank()) { content.clear(); content.append(signal.partial.take(310000)) }
                    pending = null
                    row = row.copy(isStreaming = false, failure = signal.reason, resumable = false)
                    ended = true
                }
            }
            val now = System.nanoTime() / 1_000_000
            if (ended || signal is Signal.Ask || signal is Signal.Answered || now - lastWrite >= 90) {
                persist()
                lastWrite = now
            }
        }

        // Keep the entire Room row (including progress and any approval) inside CursorWindow.
        private fun appendBounded(text: String): Boolean {
            val room = (310000 - content.length).coerceAtLeast(0)
            content.append(text.take(room))
            if (text.length <= room) return true
            pending = null
            row = row.copy(failure = "回复过长，已保存前 31 万字", isStreaming = false, resumable = false)
            ended = true
            return false
        }

        private suspend fun persist() {
            val text = content.toString()
            row = row.copy(content = text, reasoning = reasoning.toString().takeUnless { it == text }.orEmpty(),
                toolCallsJson = tools.toJsonString(), requestJson = pending?.json().orEmpty())
            messages.update(row)
        }
    }
}

/** Include only completed exchanges and the current prompt. Never resend old attachment bytes. */
internal fun makeHistory(all: List<MessageEntity>, assistantId: String): List<ChatMessage> {
    val items = all.takeWhile { it.id != assistantId }
    val last = items.lastOrNull()?.takeIf { it.role == "user" } ?: throw Problem("找不到待发送消息")
    val result = mutableListOf(ChatMessage("user", last.content, last.attachments()).prepare())
    var budget = 110_000
    var reply: MessageEntity? = null
    for (m in items.dropLast(1).asReversed()) {
        when (m.role) {
            "assistant" -> reply = m.takeIf { it.failure.isBlank() && !it.isStreaming && it.content.isNotBlank() }
            "user" -> {
                val answer = reply ?: continue
                val text = m.content.ifBlank { "[已发送附件]" }
                budget -= text.length + answer.content.length
                if (budget < 0) break
                result.add(ChatMessage("assistant", answer.content))
                result.add(ChatMessage("user", text))
                reply = null
            }
        }
    }
    return result.asReversed()
}
