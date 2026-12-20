package com.hermes.chat.quick

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import kotlinx.coroutines.channels.Channel
import com.hermes.chat.*
import com.hermes.chat.data.local.MessageEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class QuickPrefs(
    val enabled: Boolean = false,
    val cid: String = "",
    val generation: String = ""
)

/** Never expose prompts, server-provided progress text, tool names or approval details by default. */
internal fun Live.safeLabel(): String = when {
    stopping -> "正在停止"
    label.startsWith("正在使用") -> "正在使用工具"
    label in setOf("正在连接", "等待 Hermes 回复", "等待任务完成", "正在恢复回复", "正在回复",
        "正在思考", "等待你的确认", "等待网络恢复") -> label
    else -> "正在处理"
}

/** One notification slot per selected conversation. The active service detaches it on completion. */
class QuickCenter(private val app: HermesApplication) {
    val manager = app.getSystemService(NotificationManager::class.java)
    private val prefs = app.getSharedPreferences("quick_chat", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(QuickPrefs(
        prefs.getBoolean("enabled", false), prefs.getString("cid", "").orEmpty(),
        prefs.getString("generation", "").orEmpty()))
    val state = _state.asStateFlow()
    val selected get() = _state.value
    var introduced: Boolean
        get() = prefs.getBoolean("introduced", false)
        set(value) { prefs.edit().putBoolean("introduced", value).apply() }

    private val rendering = Mutex()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastSent = 0L
    @Volatile private var lastCard: List<Any?>? = null
    private var lastOther = ""
    private var deliveryCheck: Job? = null
    val granted: Boolean get() = (Build.VERSION.SDK_INT < 33 ||
        app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "通知栏对话", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "在通知里追问、查看任务进度或打开小窗"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        })
        manager.createNotificationChannel(NotificationChannel(PROGRESS, "对话状态", NotificationManager.IMPORTANCE_LOW))
        app.workers.launch {
            for (ignored in changes) update()
        }
    }

    @Synchronized
    fun configure(enabled: Boolean, cid: String = selected.cid) {
        val p = QuickPrefs(enabled, cid.ifBlank { newId() }, newId())
        prefs.edit().putBoolean("enabled", enabled)
            .putString("cid", p.cid).putString("generation", p.generation).putBoolean("introduced", true).apply()
        _state.value = p
        refresh()
    }

    @Synchronized
    fun newChat() {
        val p = selected
        configure(p.enabled, newId())
    }

    @Synchronized
    fun deleted(cid: String) { if (selected.cid == cid) newChat() }

    /** A random generation invalidates old PendingIntents on rebind, deletion or a host change. */
    fun valid(i: Intent?, p: QuickPrefs = selected) = i != null && p.enabled &&
        i.getStringExtra(GENERATION) == p.generation && i.getStringExtra(CID) == p.cid &&
        p.generation.isNotBlank() && p.cid.isNotBlank()

    fun mainIntent(p: QuickPrefs) = target(MainActivity::class.java, OPEN, p)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
    fun miniIntent(p: QuickPrefs, writing: Boolean = false) = target(QuickChatActivity::class.java, if (writing) WRITE else MINI, p)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun target(clazz: Class<*>, actionName: String, p: QuickPrefs, anchor: String = "") =
        Intent(app, clazz).setAction(actionName).setIdentifier("$actionName/${p.generation}/$anchor")
            .putExtra(GENERATION, p.generation).putExtra(CID, p.cid).putExtra(ANCHOR, anchor)

    private fun fixedIntent(intent: Intent) = PendingIntent.getActivity(app, 0, intent, IMMUTABLE)

    private fun action(label: String, actionName: String, p: QuickPrefs, anchor: String): Notification.Action {
        val reply = actionName == REPLY
        val pi = if (actionName == MINI) fixedIntent(miniIntent(p)) else {
            val flags = if (!reply) IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            PendingIntent.getBroadcast(app, 0, target(QuickReceiver::class.java, actionName, p, anchor), flags)
        }
        val icon = Icon.createWithResource(app, R.drawable.ic_status)
        return Notification.Action.Builder(icon, label, pi).apply {
            setAllowGeneratedReplies(false)
            if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
            if (reply) {
                setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                addRemoteInput(RemoteInput.Builder(INPUT).setLabel(if (anchor.isBlank()) "问问 Hermes" else "继续这段对话")
                    .setAllowFreeFormInput(true).build())
            }
        }.build()
    }

    private fun common(channel: String, open: PendingIntent) = Notification.Builder(app, channel)
        .setSmallIcon(R.drawable.ic_status).setColor(Color.rgb(169, 73, 13))
        .setContentIntent(open).setOnlyAlertOnce(true).setShowWhen(false).setLocalOnly(true)
        .setAllowSystemGeneratedContextualActions(false)
        .setVisibility(Notification.VISIBILITY_SECRET)

    fun basic(text: String = "正在接收回复", ongoing: Boolean = true): Notification =
        common(PROGRESS, fixedIntent(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)))
            .setContentTitle("Hermes").setContentText(text).setOngoing(ongoing).setAutoCancel(!ongoing).build()

    // Android owns the notification shade. A tap opens the actual private text field in
    // QuickChatActivity. No question, answer or draft crosses into RemoteViews.
    private fun prompt(open: PendingIntent, label: String) =
        RemoteViews(app.packageName, R.layout.quick_prompt).apply {
            setTextViewText(R.id.prompt_label, label)
            setContentDescription(R.id.quick_input, "打开快捷小窗并输入消息")
            setOnClickPendingIntent(R.id.quick_input, open)
        }

    private fun card(p: QuickPrefs, last: MessageEntity?, live: Live?, hint: String?): Notification {
        val waiting = !last?.requestJson.isNullOrBlank() || live?.label == "等待你的确认"
        val orphan = live == null && last?.isStreaming == true
        val parked = live == null && last?.type == MessageEntity.TYPE_PAUSED_RUN
        val running = live != null || orphan
        val reply = last?.takeIf { it.role == "assistant" }
        val empty = last == null
        val failed = !reply?.failure.isNullOrEmpty()
        val label = when {
            parked -> "回复待恢复"
            orphan -> "回复曾被中断"
            waiting -> "需要你的确认"
            running -> live?.safeLabel() ?: "正在接收回复"
            hint != null -> "快捷对话"
            failed -> "本次回复未完成"
            empty -> "问问 Hermes"
            else -> "Hermes 已回复"
        }
        val body = when {
            parked -> "点开 Hermes 获取原任务结果"
            orphan -> "点开 Hermes 恢复任务"
            hint != null -> hint
            waiting -> "打开 Hermes 查看请求详情并决定是否允许"
            live?.label == "等待网络恢复" -> "网络恢复后会自动继续"
            running -> "可以离开应用，回复会保存到这段对话"
            failed -> "已保留记录，点开查看或重试"
            empty -> "点一下打开小窗，直接输入"
            else -> "点开小窗输入，或直接追问"
        }
        val details = buildList {
            if (running) {
                live?.route?.let { add(it.label) }
                if (!reply?.content.isNullOrEmpty()) add("已收 ${reply!!.content.length} 字")
            } else add(when {
                parked -> "等待恢复"
                waiting -> "需要确认"
                failed -> "回复未完成"
                empty -> "快捷对话"
                else -> "已回复"
            })
        }.joinToString(" · ")
        val writable = !running && !waiting && !parked && hint == null
        val open = if (writable) fixedIntent(miniIntent(p, writing = true)) else fixedIntent(mainIntent(p))
        return common(CHANNEL, open).apply {
            setOngoing(true)
            setAutoCancel(false)
            setCategory(if (running) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_MESSAGE)
            setContentTitle(label)
            setContentText(body.replace('\n',' ').take(140))
            if (details.isNotBlank()) setSubText(details)
            if (running && !waiting && !orphan) {
                setProgress(0, 0, true)
                if (last != null) { setWhen(last.createdAt); setUsesChronometer(true); setShowWhen(true) }
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            if (writable) {
                val field = when {
                    failed -> "回复未完成 · 继续对话"
                    empty -> "问问 Hermes…"
                    else -> "继续问 Hermes…"
                }
                setStyle(Notification.DecoratedCustomViewStyle())
                setCustomContentView(prompt(open, field))
                setCustomBigContentView(prompt(open, field))
            } else {
                setStyle(Notification.BigTextStyle().bigText(body))
            }
            val anchor = last?.id.orEmpty()
            if (!running && !waiting && !parked) addAction(action(if (empty) "提问" else "追问", REPLY, p, anchor))
            addAction(action("小窗", MINI, p, anchor))
            if (running && live != null && !live.stopping) addAction(action("停止", STOP, p, live.id))
            if (!running && !empty) addAction(action("新对话", NEW, p, anchor))
        }.build()
    }

    /** A single immediate foreground post. Rapid token events are coalesced separately. */
    fun foreground(): Notification {
        lastSent = SystemClock.elapsedRealtime()
        lastCard = null
        val p = selected
        val live = app.engine.live.value[p.cid]
        if (p.enabled && granted) {
            if (live != null) return card(p, null, live, null)
            // An unrelated turn must not interrupt an inline editor on the fixed conversation.
            manager.activeNotifications.firstOrNull { it.id == CARD && it.notification.channelId == CHANNEL }
                ?.notification?.let { return it }
        }
        return basic()
    }

    fun refresh() { changes.trySend(Unit) }

    // Some Android builds silently shed bursts. Throttle, skip identical cards and verify that the
    // final state (including its reply action) actually replaced the progress notification.
    suspend fun update(hint: String? = null) = rendering.withLock {
        try {
            val wait = lastSent + 570 - SystemClock.elapsedRealtime()
            if (wait > 0) delay(wait)
            val p = selected
            val active = app.engine.live.value
            if (!p.enabled || !granted) {
                deliveryCheck?.cancel()
                if (active.isEmpty()) manager.cancel(CARD)
                if (lastOther.isNotBlank()) manager.cancel(OTHER)
                lastCard = null
                lastOther = ""
                return@withLock
            }
            val last = app.database.messageDao().getLastNMessages(p.cid, 1).firstOrNull()
            if (p != selected) return@withLock
            val live = app.engine.live.value[p.cid]
            val fields = listOf(p.generation, last?.id, last?.isStreaming, last?.failure?.isNotEmpty(),
                last?.requestJson?.isNotEmpty(), last?.content?.length, live?.safeLabel(), live?.route, hint)
            val shown = manager.activeNotifications.firstOrNull { it.id == CARD }?.notification
            if (fields != lastCard || shown == null) {
                val card = card(p, last, live, hint)
                lastSent = SystemClock.elapsedRealtime()
                manager.notify(CARD, card)
                lastCard = fields
                deliveryCheck?.cancel()
                if (live == null && last?.isStreaming != true) {
                    val expected = card.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                    deliveryCheck = app.workers.launch {
                        // Never recreate a dismissed card from a verification callback.
                        repeat(2) {
                            delay(1450)
                            if (p != selected || fields != lastCard || app.engine.live.value.containsKey(p.cid)) return@launch
                            val visible = runCatching { manager.activeNotifications.firstOrNull { it.id == CARD }?.notification }
                                .getOrNull() ?: return@launch
                            if (visible.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == expected &&
                                visible.actions.orEmpty().map { it.title to it.actionIntent } ==
                                card.actions.orEmpty().map { it.title to it.actionIntent }) return@launch
                            runCatching { manager.notify(CARD, card) }
                        }
                    }
                }
            }
            val other = app.engine.live.value.filterKeys { it != p.cid }
            val status = when (other.size) {
                0 -> ""
                1 -> "其他对话 · " + other.values.first().safeLabel()
                else -> "还有 ${other.size} 个对话正在回复"
            }
            if (status != lastOther) {
                if (status.isBlank()) manager.cancel(OTHER) else manager.notify(OTHER, basic(status))
                lastOther = status
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // Notification permission or channel can change mid-turn. Saving the reply must continue.
            lastCard = null
        }
    }

    fun background(cid: String, text: String) {
        if (app.visible || !app.settings.appearance.notifications || (selected.enabled && selected.cid == cid)) return
        runCatching { manager.notify(ALERT, basic(text, false)) }
    }

    companion object {
        const val CHANNEL = "hermes_quick_chat"
        const val PROGRESS = "hermes_replies"
        const val CARD = 1431
        const val ALERT = 1432
        const val OTHER = 1433
        const val REPLY = "hermes.quick.REPLY"
        const val STOP = "hermes.quick.STOP"
        const val NEW = "hermes.quick.NEW"
        const val OPEN = "hermes.quick.OPEN"
        const val MINI = "hermes.quick.MINI"
        const val WRITE = "hermes.quick.WRITE"
        const val INPUT = "hermes.quick.text"
        const val ANCHOR = "last"
        private const val CID = "conversation"
        private const val GENERATION = "generation"
        private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}
