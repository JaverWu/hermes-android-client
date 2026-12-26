@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.Live
import com.hermes.chat.ReplyServiceState
import com.hermes.chat.data.local.*
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*

@Composable
fun Chat(vm: HomeModel, conversation: ConversationEntity?, live: Live?, drawerOpen: () -> Unit, menu: (ConversationEntity) -> Unit) {
    val ready by vm.engine.connected.collectAsStateWithLifecycle()
    val service by vm.app.replyService.collectAsStateWithLifecycle()
    var screenOff by remember { mutableStateOf(false) }
    if (screenOff) ScreenOffSettings(vm) { screenOff = false }
    val cid = vm.id
    val quick by vm.app.quick.state.collectAsStateWithLifecycle()
    val pinned = quick.enabled && quick.cid == cid
    val fresh = cid.isEmpty()
    val focus = LocalFocusManager.current
    val editor = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var routes by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val cfg = vm.cfg
    val ime = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    fun hide() { focus.clearFocus(); keyboard?.hide() }
    fun settings() { hide(); vm.show(Page.CONNECT) }
    fun new() {
        if (cid.isNotEmpty()) vm.open()
        else { editor.requestFocus(); keyboard?.show() }
    }
    BackHandler(enabled = expanded) { expanded = false }
    Column(Modifier.fillMaxSize().background(P.paper).statusBarsPadding().navigationBarsPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (!expanded) {
            Row(Modifier.widthIn(max = 960.dp).fillMaxWidth().heightIn(min = 60.dp)
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(Icons.AutoMirrored.Rounded.Segment, "历史对话", size = 26, onClick = drawerOpen)
                if (!fresh) Spacer(Modifier.width(48.dp))
                Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .clickable { hide(); if (cfg.configured) routes = true else settings() }
                    .padding(horizontal = 5.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!fresh) Text(if (pinned) "通知栏对话" else conversation?.title?.ifBlank { "对话" } ?: "Hermes", color = P.ink,
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, overflow = TextOverflow.Ellipsis, maxLines = 1)
                    RouteLabel(vm, ready, live, fresh)
                }
                if (fresh) ActionIcon(Icons.Rounded.Tune, "设置") { hide(); vm.show(Page.SETTINGS) }
                else Box {
                    Row {
                        ActionIcon(Icons.Rounded.NoteAlt, "新对话", size = 21, onClick = ::new)
                        ActionIcon(Icons.Rounded.MoreHoriz, "对话选项", enabled = conversation != null) {
                            hide(); conversation?.let(menu)
                        }
                    }
                }
            }
            if (live != null && service == ReplyServiceState.RESTRICTED) {
                TextButton({ hide(); screenOff = true }) {
                    Icon(Icons.Rounded.BatterySaver, null, Modifier.size(17.dp))
                    Text("后台接收受限，点此查看锁屏设置", Modifier.padding(start = 8.dp), fontSize = 13.sp)
                }
            } else if (cfg.configured && ready == null && !vm.connection.checking && vm.connection.error.isNotBlank()) {
                Row(Modifier.widthIn(max = MaxWidth).padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(15.dp)).background(P.tint)
                    .clickable { settings() }.padding(start = 14.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.WifiOff, null, Modifier.size(17.dp), tint = P.gold)
                    Text(vm.connection.error, Modifier.padding(horizontal = 8.dp, vertical = 7.dp).weight(1f),
                        color = P.gold, fontSize = 12.sp, lineHeight = 18.sp)
                    TextButton({ vm.check() }) { Text("重试") }
                }
            }
            Box(Modifier.widthIn(max = MaxWidth).fillMaxWidth().weight(1f)) {
                when {
                    fresh && !cfg.configured -> Welcome(::settings)
                    fresh || (pinned && conversation == null) -> Prompts(ime) {
                        vm.edit(vm.draft.text + it)
                        editor.requestFocus()
                        keyboard?.show()
                    }
                    else -> key(cid) { Transcript(vm, cid, live, ::hide) {
                        editor.requestFocus()
                        keyboard?.show()
                    } }
                }
            }
        }
        if (cfg.configured || !fresh) {
            Composer(vm, editor, expanded, { expanded = !expanded }, live, if (expanded) Modifier.weight(1f) else Modifier) {
                hide()
                expanded = false
                vm.send()
            }
        }
    }
    if (routes) {
        ModalBottomSheet(onDismissRequest = { routes = false }, containerColor = P.panel, sheetState = rememberModalBottomSheetState(true)) {
            Column(Modifier.padding(start = 19.dp, end = 19.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("连接线路", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    TextButton(onClick = { routes = false; settings() }) { Text("连接设置") }
                }
                if (ready != null) Text("${ready!!.endpoint.route.label} · ${ready!!.latency} ms · " +
                    if (ready!!.runs && cfg.protocol != Protocol.CHAT) "支持长任务" else "流式对话",
                    color = P.green, fontSize = 13.sp)
                Spacer(Modifier.height(13.dp))
                Route.entries.forEach { r ->
                    val sub = when (r) {
                        Route.AUTO -> "优先局域网，不可达时走公网"
                        Route.LAN -> if (cfg.lan.isBlank()) "尚未设置" else "直连小主机"
                        Route.TUNNEL -> if (cfg.tunnel.isBlank()) "添加 Cloudflare Tunnel" else "Cloudflare Tunnel · HTTPS"
                    }
                    NavRow(when (r) {
                        Route.AUTO -> Icons.Rounded.AutoAwesome
                        Route.LAN -> Icons.Rounded.Wifi
                        Route.TUNNEL -> Icons.Rounded.Public
                    }, r.label, sub, tail = {
                        if (cfg.route == r) Icon(Icons.Rounded.CheckCircle, null, tint = P.gold)
                    }) {
                        routes = false
                        if ((r == Route.TUNNEL && cfg.tunnel.isBlank()) || (r == Route.LAN && cfg.lan.isBlank())) settings()
                        else vm.changeRoute(r)
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteLabel(vm: HomeModel, ready: Ready?, live: Live?, fresh: Boolean) {
    val route = live?.route ?: ready?.endpoint?.route
    val text = when {
        !vm.cfg.configured -> "未连接"
        route != null -> route.label + (if (fresh && vm.cfg.route == Route.AUTO) " · 自动" else "")
        vm.connection.checking -> "正在连接"
        else -> "离线"
    }
    val dot = when {
        live != null -> P.gold
        route != null -> P.green
        vm.connection.error.isNotBlank() -> P.red
        else -> P.muted
    }
    Row(Modifier.then(if (fresh) Modifier.clip(CircleShape).background(P.field).padding(horizontal = 13.dp, vertical = 7.dp) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Text(text, Modifier.padding(horizontal = 6.dp), fontSize = if (fresh) 13.sp else 11.sp,
            lineHeight = 17.sp, color = P.secondary, fontWeight = FontWeight.Medium)
        Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(15.dp), tint = P.secondary)
    }
}

@Composable
private fun Welcome(connect: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tall = maxHeight > 520.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 25.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (tall) Emblem() else HermesMark(54.dp)
            Spacer(Modifier.height(15.dp))
            Text("Hermes", fontSize = 46.sp, lineHeight = 55.sp, fontFamily = FontFamily.Serif,
                letterSpacing = (-1.6).sp, color = P.ink, fontWeight = FontWeight.SemiBold)
            Text("随时与自己的小主机对话", Modifier.padding(top = 8.dp),
                color = P.secondary, fontSize = 16.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(if (tall) 54.dp else 26.dp))
            Primary("连接我的 Hermes", Modifier.widthIn(max = 340.dp).fillMaxWidth(), Icons.Rounded.Link, onClick = connect)
            Text("支持局域网和 Cloudflare Tunnel", Modifier.padding(top = 15.dp), color = P.muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Prompts(ime: Boolean, pick: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = ime || maxHeight < 430.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (compact) HermesMark(50.dp) else Emblem()
            Spacer(Modifier.height(if (compact) 16.dp else 9.dp))
            Text("今天想聊点什么？", fontSize = if (compact) 21.sp else 25.sp, lineHeight = 34.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-.7).sp)
            if (!compact) {
                Text("我是 Hermes，随时待命。", fontSize = 14.sp, color = P.secondary, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(32.dp))
                Column(Modifier.widthIn(max = 410.dp).padding(horizontal = 23.dp)) {
                    Prompt(Icons.AutoMirrored.Rounded.EventNote, "排一排今天的优先级") { pick("请帮我把下面的任务按重要性和紧急度排序，列出今天最值得做的三件事。\n\n") }
                    Prompt(Icons.Rounded.Lightbulb, "一起想想新点子") { pick("围绕下面的主题，帮我想 5 个不同方向的点子，每个用一句话介绍。\n\n") }
                    Prompt(Icons.AutoMirrored.Rounded.Subject, "提炼一段文字的要点") { pick("请提炼下面这段文字的要点、结论和待办事项。\n\n") }
                }
            }
        }
    }
}

@Composable
private fun Prompt(icon: ImageVector, label: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).clickable(onClick = click)
        .padding(horizontal = 11.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(12.dp)).background(P.tint), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(19.dp), tint = P.gold)
        }
        Text(label, Modifier.weight(1f).padding(horizontal = 12.dp), color = P.secondary, fontSize = 15.sp)
        Icon(Icons.Rounded.ArrowOutward, null, Modifier.size(17.dp), tint = P.muted)
    }
}

@Composable
private fun Transcript(vm: HomeModel, cid: String, live: Live?, hide: () -> Unit, focusInput: () -> Unit) {
    val flow = remember(cid) { vm.db.messageDao().getByConversation(cid) }
    val list by flow.collectAsStateWithLifecycle(emptyList())
    val rows = remember(list) { list.asReversed() }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var highlight by remember { mutableStateOf<String?>(null) }
    var detailId by remember(cid) { mutableStateOf<String?>(null) }
    val jump by remember { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 220 } }
    // Reverse layout follows the latest token. While reading earlier text, retain the visible
    // snapshot so that appending new lines to the first item cannot push the reader away.
    val newest = rows.firstOrNull()
    var reading by remember(newest?.id) { mutableStateOf<MessageEntity?>(null) }
    LaunchedEffect(jump, newest?.id, newest?.requestJson) {
        reading = newest?.takeIf { jump && it.isStreaming && it.requestJson.isBlank() && it.content.isNotEmpty() }
    }
    val paused = reading != null && reading?.content != newest?.content
    LaunchedEffect(vm.target, rows.size) {
        val anchor = vm.target ?: return@LaunchedEffect
        val index = rows.indexOfFirst { it.id == anchor }
        if (index >= 0) {
            state.scrollToItem(index)
            highlight = anchor
            vm.target = null
        }
    }
    LaunchedEffect(highlight) { if (highlight != null) { delay(2200); highlight = null } }
    LaunchedEffect(rows.firstOrNull()?.id) {
        if (rows.firstOrNull()?.isStreaming == true && vm.target == null && highlight == null) state.scrollToItem(0)
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = state, reverseLayout = true, verticalArrangement = Arrangement.Top,
            modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 10.dp)) {
            itemsIndexed(rows, key = { _, m -> m.id }, contentType = { _, m -> m.role }) { idx, m ->
                val before = rows.getOrNull(idx + 1)
                val date = m.createdAt.time().toLocalDate()
                val bg by animateColorAsState(if (m.id == highlight) P.tint else Color.Transparent, label = "定位消息")
                Column(Modifier.fillMaxWidth().background(bg).padding(horizontal = 17.dp)) {
                    if (before == null || before.createdAt.time().toLocalDate() != date) {
                        Text(if (date == java.time.LocalDate.now()) "今天" else date.toString(),
                            Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 14.dp), color = P.muted,
                            fontSize = 12.sp)
                    }
                    val snapshot = if (idx == 0 && jump && m.requestJson.isEmpty()) reading else null
                    val displayed = snapshot ?: m
                    Message(vm, displayed, live?.takeIf { it.id == m.id }, idx == 0, hide, focusInput, snapshot != null) {
                        hide()
                        detailId = m.id
                    }
                }
            }
        }
        detailId?.let { id ->
            rows.firstOrNull { it.id == id }?.let { message ->
                key(cid, id) { ReplyDetails(message) { detailId = null } }
            }
        }
        AnimatedVisibility(jump, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
            Surface(shape = CircleShape, shadowElevation = 4.dp, color = P.panel) {
                Row(Modifier.clickable { scope.launch { state.animateScrollToItem(0) } }
                    .heightIn(min = 44.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ArrowDownward, "回到最新消息", Modifier.size(20.dp))
                    if (paused) Text("查看新内容", Modifier.padding(start = 5.dp, end = 3.dp), fontSize = 13.sp)
                }
            }
        }
    }
}
