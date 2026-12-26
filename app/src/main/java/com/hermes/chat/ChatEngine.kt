package com.hermes.chat

import android.os.SystemClock
import androidx.room.withTransaction
import com.hermes.chat.data.local.*
import com.hermes.chat.data.model.*
import com.hermes.chat.data.preferences.Draft
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Live(val id: String, val label: String, val route: Route? = null, val stopping: Boolean = false,
                val keepCpu: Boolean = true)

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
    internal val preparing = MutableStateFlow(0)
    private val recovery = Mutex()

    // Request the service while still handling the user's action, before attachment IO,
    // Keystore or a Room transaction can push the start past the screen-lock transition.
    private suspend fun <T> preparingReply(block: suspend () -> T): T {
        preparing.update { it + 1 }
        try {
            ReplyService.begin(app)
            return lock.withLock { block() }
        } finally {
            preparing.update { it - 1 }
        }
    }

    internal fun networkChanged(replaced: Boolean) {
        jobs.values.forEach { it.wake(replaced) }
    }

    internal suspend fun foreground() {
        if (jobs.isNotEmpty() || preparing.value > 0) ReplyService.begin(app)
        networkChanged(false)
        resumeParked()
    }

    /** A paused read can be resumed, but never an old stop, approval, or a new POST. */
    internal suspend fun resumeParked() {
        if (!recovery.tryLock()) return
        try {
            val since = System.currentTimeMillis() - 24 * 60 * 60_000L
            for (mid in messages.parkedIds(MessageEntity.TYPE_PAUSED_RUN, since)) {
                lock.withLock {
                    val m = messages.getById(mid) ?: return@withLock
                    if (m.type != MessageEntity.TYPE_PAUSED_RUN || m.isStreaming ||
                        !m.resumable || m.runId.isBlank() || jobs.containsKey(m.conversationId)) return@withLock
                    if (messages.getLastNMessages(m.conversationId, 1).firstOrNull()?.id != mid) return@withLock
                    if (chats.getById(m.conversationId)?.server != settings.server) return@withLock
                    val cfg = runCatching { settings.connection().validated() }.getOrNull() ?: return@withLock
                    resumeLocked(m, cfg)
                }
            }
        } finally { recovery.unlock() }
    }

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
                     expectedLast: String? = null, generation: String? = null) = preparingReply {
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
        start(Turn(bot, cfg), prepared = true)
    }

    suspend fun resume(item: MessageEntity) = lock.withLock {
        val m = messages.getById(item.id) ?: throw Problem("找不到原消息")
        val c = chats.getById(m.conversationId) ?: throw Problem("找不到原对话")
        if (jobs.containsKey(c.id) || m.runId.isBlank() || (!m.isStreaming && !m.resumable)) throw Problem("当前任务无法恢复")
        if (c.server.isNotEmpty() && c.server != settings.server) throw Problem("请使用原小主机")
        resumeLocked(m, settings.connection().validated())
    }

    private suspend fun resumeLocked(m: MessageEntity, cfg: Connection) {
        val pending = m.copy(isStreaming = true, failure = "", requestJson = "", type = MessageEntity.TYPE_NORMAL)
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

    private fun start(turn: Turn, prepared: Boolean = false) {
        val cid = turn.cid
        app.workers.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.job = coroutineContext.job
            jobs[cid] = turn
            turn.status("正在连接")
            if (!prepared) ReplyService.begin(app)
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
        private val wakeups = MutableStateFlow(0L)
        @Volatile private var lastSignal = SystemClock.elapsedRealtime()
        @Volatile private var reconnecting = false

        fun wake(networkReplaced: Boolean) {
            if (!stopping && (networkReplaced || reconnecting ||
                    SystemClock.elapsedRealtime() - lastSignal >= 4_000)) {
                wakeups.update { it + 1 }
            }
        }

        private suspend fun waitOrWake(ms: Long, before: Long) {
            withTimeoutOrNull(ms) { wakeups.first { it != before } }
        }

        fun status(label: String, keepCpu: Boolean = true) {
            _live.update { it + (cid to Live(id, label, selected?.endpoint?.route, stopping, keepCpu)) }
        }

        private suspend fun route(): Ready {
            val ready = api.choose(cfg)
            selected = ready
            if (settings.server == chats.getById(cid)?.server) connected.value = ready
            row = row.copy(route = ready.endpoint.route.name)
            return ready
        }

        /** A network handoff just after tapping Send can interrupt the probe, too.
         * Only probe GETs are retried here. Leave immediately once a route is ready. */
        private suspend fun firstRoute(): Ready = coroutineScope {
            val candidates = cfg.candidates()
            if (candidates.none { it.route == Route.TUNNEL }) return@coroutineScope connectWithRetry(8_000L)
            val budget = TUNNEL_BUDGET_MS + if (candidates.size > 1) 1500L else 0L
            val progress = launch {
                delay(3500)
                if (!stopping && selected == null && !reconnecting) status("正在连接公网，消息尚未发送")
            }
            try {
                withTimeoutOrNull(budget) { connectWithRetry(budget) }
                    ?: throw java.net.SocketTimeoutException()
            } finally { progress.cancelAndJoin() }
        }

        private suspend fun connectWithRetry(budget: Long): Ready {
            val start = SystemClock.elapsedRealtime()
            var attempts = 0
            while (true) {
                val revision = wakeups.value
                try {
                    return route()
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (!e.temporaryForRead() || (e is Status && e.code == 429) ||
                        attempts >= 2 || SystemClock.elapsedRealtime() - start >= budget) throw e
                    reconnecting = true
                    status("等待网络恢复")
                    waitOrWake(700L shl attempts, revision)
                    attempts++
                } finally { reconnecting = false }
            }
        }

        suspend fun work() {
            try {
                // Return control to the sender before the first blocking call. In particular,
                // a service restart must finish boot even if the network is still asleep.
                yield()
                if (row.runId.isNotBlank()) {
                    // The first probe after a process restart is just as fallible as a later one.
                    readRun(null)
                } else {
                    val ready = firstRoute()
                    val history = makeHistory(messages.getLastNMessages(cid, 100).asReversed(), id)
                    val session = chats.getById(cid)?.session.orEmpty().ifEmpty { "android-$cid" }
                    status("等待 Hermes 回复")
                    val runs = history.last().attachments.isEmpty() &&
                        (cfg.protocol == Protocol.RUNS || (cfg.protocol == Protocol.AUTO && ready.runs))
                    if (runs) {
                        val run = try {
                            api.create(cfg, ready, history, session, id)
                        } catch (e: IOException) {
                            currentCoroutineContext().ensureActive()
                            if (e is Status || !e.temporaryForRead()) throw e
                            throw Problem("${e.readable()}。无法确认消息是否送达，未自动重发")
                        }
                        withContext(NonCancellable) {
                            row = row.copy(runId = run, resumable = true)
                            writes.withLock { persist() }
                        }
                        readRun(ready)
                    } else {
                        try { api.chat(cfg, ready, history, ::receive) }
                        catch (e: IOException) {
                            currentCoroutineContext().ensureActive()
                            if (!e.temporaryForRead()) throw e
                            throw Problem(if (content.isNotEmpty()) "连接中断，已保留部分回复。此模式无法续传，未自动重发"
                                else "连接中断，无法确认小主机是否已收到。未自动重发")
                        }
                    }
                }
                if (!ended) throw Problem("未收到完成信号")
            } catch (_: CancellationException) {
                withContext(NonCancellable) {
                    val run = row.runId
                    var why = if (stopping) "已停止接收" else "后台连接已中断"
                    if (!stopping && run.isNotBlank()) {
                        park()
                        return@withContext
                    }
                    if (stopping && run.isNotBlank()) {
                        // Record stop intent first. A process death during /stop must not
                        // turn a manual stop into a background recovery on next launch.
                        fail("已停止接收，未确认服务端是否停止")
                        runCatching { writes.withLock { persist() } }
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
                        if (!stopping && row.type != MessageEntity.TYPE_PAUSED_RUN)
                            app.quick.background(cid, if (row.failure.isBlank()) "有一条新回复" else "有一条回复需要检查")
                    }.onFailure { runCatching { messages.markFailed(id, "未能保存完整回复") } }
                }
            }
        }

        /**
         * Once accepted, every recovery operation is a GET. A lost socket is not evidence
         * that the server stopped its run. The terminal snapshot replaces partial text.
         */
        private suspend fun readRun(initial: Ready?) {
            val run = row.runId
            var ready = initial
            var fresh = initial != null
            var pollOnly = false
            var shortStreams = 0
            var offlineSince = -1L
            var failures = 0
            while (!ended) {
                currentCoroutineContext().ensureActive()
                val revision = wakeups.value
                var inStream = false
                val previousSeq = row.wireSeq
                try {
                    val target = ready ?: route().also { ready = it }
                    if (!fresh) {
                        if (!reconnecting && pending == null && !pollOnly) status("正在恢复回复")
                        val state = try {
                            api.state(cfg, target.endpoint, run)
                        } catch (e: Status) {
                            if (e.code == 404 || e.code == 410)
                                throw Problem("原任务已过期或当前线路找不到它，已保留收到的内容")
                            throw e
                        }
                        if (state.str("run_id").ifBlank { run } != run) throw Problem("任务标识不匹配")
                        reconnecting = false
                        offlineSince = -1L
                        failures = 0
                        when (val phase = state.str("status")) {
                            "failed", "cancelled", "canceled", "completed", "interrupted" -> {
                                state.put("event", "run." + phase)
                                Wire.parse(Frame("", state.toString(), null), run).forEach { receive(it, null) }
                                return
                            }
                            "waiting_for_approval" -> {
                                state.optJSONObject("approval")?.let {
                                    it.put("event", "approval.request")
                                    Wire.parse(Frame("", it.toString(), null), run).forEach { s -> receive(s, null) }
                                }
                            }
                            "running", "queued", "starting", "stopping" -> Unit
                            else -> throw Problem("服务端任务状态未知")
                        }
                        // No cursor means replay could duplicate the already displayed prefix.
                        if (pollOnly || (row.wireSeq < 0 && content.isNotEmpty())) {
                            pollOnly = true
                            if (pending == null) status("等待任务完成", keepCpu = false)
                            waitOrWake(3_000, revision)
                            continue
                        }
                    }
                    fresh = false
                    if (pending == null) status("等待 Hermes 回复")
                    inStream = true
                    api.watch(cfg, target.endpoint, run, row.wireSeq,
                        wakeups.filter { it != revision }, ::receive)
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (ended) return
                    if (inStream) {
                        // Some servers expire the replay buffer before they expire the run.
                        // Missing events can still have a valid status and a final output.
                        when {
                            e is Status && e.code in setOf(404, 405, 410) -> pollOnly = true
                            e is ReplayGap -> pollOnly = true
                            !e.temporaryForRead() -> throw e
                            revision == wakeups.value -> {
                                shortStreams = if (previousSeq == row.wireSeq) shortStreams + 1 else 0
                                if (shortStreams >= 2) pollOnly = true
                            }
                        }
                        status("正在恢复回复", keepCpu = pending == null)
                        if (revision != wakeups.value ||
                            (ready?.endpoint?.route == Route.TUNNEL && e !is Problem)) ready = null
                        continue
                    }
                    if (!e.temporaryForRead()) throw e
                    ready = null
                    reconnecting = true
                    val now = SystemClock.elapsedRealtime()
                    if (offlineSince < 0) offlineSince = now
                    if (now - offlineSince >= 5 * 60_000L && revision == wakeups.value) {
                        park()
                        return
                    }
                    // Initially keep the CPU available to ride through a Wi-Fi handoff.
                    // After a short grace period rely on network/unlock signals or a timed retry.
                    status("等待网络恢复", keepCpu = now - offlineSince < 10_000 && pending == null)
                    val delayMs = (750L shl failures.coerceAtMost(6)).coerceAtMost(30_000L)
                    failures++
                    waitOrWake(if (e is Status && e.code == 429) maxOf(delayMs, 15_000L) else delayMs, revision)
                }
            }
        }

        private suspend fun park() = writes.withLock {
            if (!ended) {
                pending = null
                row = row.copy(isStreaming = false, type = MessageEntity.TYPE_PAUSED_RUN,
                    resumable = true, failure = "接收已暂停，已保存原任务，可继续获取结果")
                ended = true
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
            lastSignal = SystemClock.elapsedRealtime()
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
                    val changed = pending != signal.request
                    pending = signal.request
                    status("等待你的确认", keepCpu = false)
                    if (changed) app.quick.background(cid, "有一项请求需要确认")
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
