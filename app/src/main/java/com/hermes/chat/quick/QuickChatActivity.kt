package com.hermes.chat.quick

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.*
import com.hermes.chat.data.preferences.Draft
import com.hermes.chat.data.remote.readable
import com.hermes.chat.ui.*
import kotlinx.coroutines.*

/** User-opened activity over the previous app, no overlay/accessibility permissions. */
class QuickChatActivity : ComponentActivity() {
    private val app get() = application as HermesApplication
    private var ticket by mutableStateOf<Intent?>(null)
    private var previouslyUnlocked = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ticket = intent
        setContent {
            val p by app.quick.state.collectAsStateWithLifecycle()
            val valid = app.quick.valid(ticket, p)
            if (!valid) {
                LaunchedEffect(Unit) { finish() }
            } else key(p.generation) {
                HermesTheme(app.settings.appearance.mode) {
                    QuickWindow(app, p, ticket, { finish() }) {
                        if (app.quick.valid(ticket, p)) startActivity(app.quick.mainIntent(p))
                        finish()
                    }
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ticket = intent
    }
    override fun onResume() {
        super.onResume()
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            // Reject a new locked launch, but keep an existing private window behind keyguard.
            if (!previouslyUnlocked) finish()
            return
        }
        previouslyUnlocked = true
        app.onChatVisible()
    }
}

@Composable
private fun QuickWindow(app: HermesApplication, p: QuickPrefs, entry: Intent?, close: () -> Unit, full: () -> Unit) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    val editor = remember { FocusRequester() }
    var needsFocus by remember(entry) { mutableStateOf(entry?.action == QuickCenter.WRITE) }
    val focus = LocalFocusManager.current
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val draftId = "quick/${p.cid}"
    var text by remember { mutableStateOf(app.settings.draft(draftId).text) }
    val tasks by app.engine.live.collectAsStateWithLifecycle()
    val live = tasks[p.cid]
    val data = remember(p.cid) { app.database.messageDao().recent(p.cid) }
    val messages by data.collectAsStateWithLifecycle(initialValue = null)
    val rows = messages.orEmpty()
    val last = rows.firstOrNull()
    val waiting = !last?.requestJson.isNullOrBlank()
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        loaded = app.boot.await().isSuccess
        if (!loaded) error = "请打开 Hermes 检查本机记录"
    }
    LaunchedEffect(last?.id) { if (rows.isNotEmpty()) list.scrollToItem(0) }
    // Wait for the shade to relinquish the window. Do this only once per explicit tap.
    // Replies, recompositions and the keyboard Back action must never steal focus again.
    LaunchedEffect(entry, loaded, messages != null) {
        if (!needsFocus || !loaded || messages == null) return@LaunchedEffect
        needsFocus = false
        if (waiting || live != null) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.first { it }
        withFrameNanos { }
        if (!waiting && app.quick.valid(entry) && app.engine.live.value[p.cid] == null) {
            editor.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
    }
    fun change(value: String) {
        if (value.length <= 64000) {
            text = value
            app.settings.setDraft(draftId, Draft(value))
        }
    }
    fun send() {
        if (text.isBlank() || live != null || submitting || !loaded || messages == null) return
        submitting = true
        error = ""
        focus.clearFocus()
        keyboard?.hide()
        val prompt = text
        val anchor = last?.id.orEmpty()
        ReplyService.begin(app)
        scope.launch {
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    app.engine.send(p.cid, Draft(prompt), expectedLast = anchor, generation = p.generation)
                    app.settings.setDraft(draftId, Draft())
                }
                text = ""
            } catch (e: Exception) { error = e.readable() }
            finally { submitting = false }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .padding(horizontal = 10.dp, vertical = 9.dp), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null, onClick = close))
        val targetHeight = when {
            rows.isEmpty() -> 266.dp
            rows.size <= 2 && rows.sumOf { it.content.length } <= 80 -> 300.dp
            rows.size <= 4 && rows.sumOf { it.content.length } <= 190 -> 375.dp
            else -> 488.dp
        }
        val cardHeight by animateDpAsState(targetHeight, tween(220), label = "小窗高度")
        val target = minOf(maxHeight, cardHeight)
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth().height(target),
            shape = RoundedCornerShape(29.dp), color = P.paper, shadowElevation = 11.dp) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 17.dp, end = 7.dp, top = 7.dp, bottom = 6.dp)
                    .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    HermesMark(34.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text("Hermes", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        val stage = live?.let { task ->
                            val chars = last?.takeIf { it.id == task.id }?.content?.length ?: 0
                            task.safeLabel() + if (chars > 0) " · 已收 $chars 字" else ""
                        }
                        Text(stage ?: "通知栏对话", color = if (live == null) P.secondary else P.gold,
                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ActionIcon(Icons.Rounded.OpenInFull, "在 Hermes 中打开", size = 19, onClick = full)
                    ActionIcon(Icons.Rounded.Close, "关闭小窗", onClick = close)
                }
                if (live != null && !waiting) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),
                    color = P.gold, trackColor = P.tint) else HorizontalDivider(color = P.border)
                if (rows.isEmpty()) {
                    Column(Modifier.weight(1f).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("随时问我", fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                        Text("从通知栏发来的消息会保存在这里。", Modifier.padding(top = 8.dp), color = P.secondary, fontSize = 13.sp)
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(state = list, reverseLayout = true, modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 15.dp, vertical = 13.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(rows, key = { it.id }) { m ->
                                if (m.role == "user") {
                                    Box(Modifier.fillMaxWidth().padding(start = 36.dp), contentAlignment = Alignment.CenterEnd) {
                                        SelectionContainer {
                                            Text(m.content.ifBlank { "附件消息" }.takeLast(2200),
                                                Modifier.clip(RoundedCornerShape(17.dp,17.dp,4.dp,17.dp))
                                                    .background(P.bubble).padding(horizontal = 12.dp, vertical = 8.dp),
                                                fontSize = 15.sp, lineHeight = 23.sp, color = P.ink)
                                        }
                                    }
                                } else if (m.role == "assistant") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp)) {
                                        if (m.content.isNotBlank()) {
                                            val body = if (m.content.length > 12000)
                                                "…在完整对话中查看前文\n\n" + m.content.takeLast(12000) else m.content
                                            Markdown(body, 15)
                                        } else if (m.isStreaming && m.requestJson.isBlank()) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                HermesMark(23.dp)
                                                Spacer(Modifier.width(9.dp))
                                                Dots()
                                            }
                                        }
                                        if (m.failure.isNotBlank()) {
                                            Text(m.failure, Modifier.padding(top = 6.dp), color = P.red, fontSize = 13.sp)
                                            if (m.id == last?.id && m.resumable && m.runId.isNotBlank() && live == null) {
                                                TextButton(onClick = full) { Text("打开完整对话获取结果") }
                                            }
                                        }
                                    }
                                }
                            }
                            if (rows.size >= 16 || rows.any { it.content.length > 12000 }) item {
                                TextButton(full, Modifier.fillMaxWidth()) { Text("查看完整对话") }
                            }
                        }
                        val scroll by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 180 } }
                        if (scroll) Surface(Modifier.align(Alignment.BottomCenter).padding(4.dp), color = P.panel,
                            shape = CircleShape, shadowElevation = 3.dp) {
                            ActionIcon(Icons.Rounded.ArrowDownward, "回到最新", Modifier.size(40.dp)) {
                                scope.launch { list.animateScrollToItem(0) }
                            }
                        }
                    }
                }
                if (error.isNotBlank()) Text(error, Modifier.padding(horizontal = 16.dp), color = P.red, fontSize = 12.sp)
                if (waiting) {
                    Primary("回到 Hermes 核对请求", Modifier.padding(12.dp).fillMaxWidth(), onClick = full)
                } else Row(Modifier.padding(10.dp).fillMaxWidth().clip(RoundedCornerShape(23.dp)).background(P.field)
                    .padding(start = 15.dp, end = 3.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(value = text, onValueChange = ::change, readOnly = submitting, maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        modifier = Modifier.weight(1f).focusRequester(editor).padding(end = 8.dp).heightIn(min = 41.dp)
                            .semantics { contentDescription = "快捷消息" },
                        textStyle = LocalTextStyle.current.copy(fontSize = 15.sp, lineHeight = 22.sp, color = P.ink),
                        cursorBrush = SolidColor(P.gold), decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                                if (text.isEmpty()) Text(if (live == null) "问问 Hermes" else "可以先写下一条…",
                                    color = P.muted, fontSize = 15.sp)
                                inner()
                            }
                        })
                    val can = live != null || (loaded && messages != null && !submitting && text.isNotBlank())
                    IconButton(onClick = { if (live != null) app.engine.stop(p.cid, live.id) else send() },
                        enabled = can && live?.stopping != true) {
                        Box(Modifier.size(39.dp).clip(CircleShape).background(if (can) P.raised else P.panel),
                            contentAlignment = Alignment.Center) {
                            Icon(if (live != null) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                                if (live != null) "停止回复" else "发送快捷消息", tint = when {
                                    !can -> P.muted
                                    P.night -> P.paper
                                    else -> Color.White
                                })
                        }
                    }
                }
            }
        }
    }
}
