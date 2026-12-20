@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.hermes.chat.ui

import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.*
import com.hermes.chat.data.local.*
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*
import java.time.LocalDate

@Composable
fun Home(vm: HomeModel) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm) { for (s in vm.alerts) snack.showSnackbar(s, duration = SnackbarDuration.Short) }
    Box(Modifier.fillMaxSize().background(P.paper).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        when {
            vm.bootIssue -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                HermesMark(56.dp)
                Spacer(Modifier.height(18.dp))
                Text("未能打开本机记录", fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                Text("请保留旧版和本机数据，重新打开应用。若仍无法导入，请检查手机剩余空间。", color = P.secondary,
                    modifier = Modifier.padding(top = 12.dp))
            }
            !vm.loaded -> Box(Modifier.align(Alignment.Center)) { HermesMark(60.dp) }
            else -> {
                val flow = remember { vm.db.conversationDao().getAll() }
                val chats by flow.collectAsStateWithLifecycle(emptyList())
                val active by vm.engine.live.collectAsStateWithLifecycle()
                val drawer = rememberDrawerState(DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                val keyboard = LocalSoftwareKeyboardController.current
                val focus = LocalFocusManager.current
                var menu by remember { mutableStateOf<ConversationEntity?>(null) }
                fun close() {
                    focus.clearFocus()
                    keyboard?.hide()
                    scope.launch { drawer.close() }
                }
                BackHandler(enabled = vm.page != Page.CHAT || drawer.isOpen) {
                    if (drawer.isOpen) close() else vm.back()
                }
                ModalNavigationDrawer(
                    drawerState = drawer, gesturesEnabled = vm.page == Page.CHAT,
                    drawerContent = {
                        ModalDrawerSheet(Modifier.fillMaxWidth(.87f).widthIn(max = 385.dp), drawerContainerColor = P.paper,
                            drawerShape = RoundedCornerShape(topEnd = 25.dp, bottomEnd = 25.dp),
                            windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)) {
                            History(vm, chats, active, drawer, ::close) { menu = it }
                        }
                    }) {
                    AnimatedContent(vm.page, transitionSpec = {
                        val forward = targetState.ordinal > initialState.ordinal
                        (slideInHorizontally(tween(245)) { if (forward) it / 4 else -it / 7 } + fadeIn(tween(195)))
                            .togetherWith(slideOutHorizontally(tween(200)) { if (forward) -it / 6 else it / 4 } + fadeOut(tween(150)))
                    }, label = "页面") { page ->
                        when (page) {
                            Page.CHAT -> Chat(vm, chats.find { it.id == vm.id }, active[vm.id],
                                drawerOpen = { focus.clearFocus(); keyboard?.hide(); scope.launch { drawer.open() } },
                                menu = { menu = it })
                            Page.SETTINGS -> SettingsPage(vm)
                            Page.CONNECT -> ConnectPage(vm)
                        }
                    }
                }
                menu?.let { c -> ConversationMenu(vm, c, c.id in active) { menu = null } }
                vm.quickTarget?.let { target -> QuickSettings(vm, target) { vm.quickTarget = null } }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 12.dp, vertical = 55.dp).widthIn(max = 500.dp)) {
            Snackbar(it, shape = RoundedCornerShape(16.dp), containerColor = P.ink, contentColor = P.paper)
        }
    }
}

@Composable
private fun History(vm: HomeModel, chats: List<ConversationEntity>, active: Map<String, Live>,
                    drawer: DrawerState, close: () -> Unit, menu: (ConversationEntity) -> Unit) {
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<MessageSearchRow>?>(emptyList()) }
    val q = query.trim()
    val list = rememberLazyListState()
    val quick by vm.app.quick.state.collectAsStateWithLifecycle()
    val matching = remember(q, chats) { chats.filter { it.title.contains(q, ignoreCase = true) } }
    LaunchedEffect(drawer.currentValue) { if (drawer.isClosed) query = "" }
    LaunchedEffect(q, chats) {
        found = emptyList()
        if (q.isNotBlank()) {
            found = null
            delay(180)
            found = vm.db.messageDao().search("%${escapeLikePattern(q)}%")
        }
    }
    LaunchedEffect(q) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 13.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            HermesMark(32.dp)
            Text("Hermes", Modifier.weight(1f).padding(start = 10.dp), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            ActionIcon(Icons.Rounded.Close, "收起侧栏", tint = P.secondary) { close() }
        }
        Row(Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 9.dp).clip(RoundedCornerShape(16.dp))
            .background(P.field).heightIn(min = 48.dp).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = P.secondary, modifier = Modifier.size(20.dp))
            BasicTextField(query, { query = it.take(120) }, Modifier.weight(1f).padding(start = 9.dp)
                .heightIn(min = 44.dp), singleLine = true, cursorBrush = SolidColor(P.gold),
                textStyle = TextStyle(color = P.ink, fontSize = 15.sp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text("搜索标题和消息", color = P.muted, fontSize = 14.sp)
                        inner()
                    }
                })
            if (query.isNotEmpty()) ActionIcon(Icons.Rounded.Cancel, "清空搜索", tint = P.muted, size = 19) { query = "" }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).clickable { close(); vm.open() }
            .heightIn(min = 50.dp).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AddComment, null, Modifier.size(21.dp), tint = P.gold)
            Text("新对话", Modifier.padding(start = 12.dp), color = P.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        }
        HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), color = P.border.copy(.75f))
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (matching.isEmpty() && found?.isEmpty() == true) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 54.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (q.isBlank()) Icons.Rounded.Forum else Icons.Rounded.SearchOff,
                        null, Modifier.size(30.dp), tint = P.muted)
                    Text(if (q.isBlank()) "对话会保存在这里" else "没有匹配的内容",
                        Modifier.padding(top = 12.dp), color = P.secondary)
                }
            }
            val today = LocalDate.now()
            val sections = matching.groupBy {
                val date = it.updatedAt.time().toLocalDate()
                when {
                    q.isNotEmpty() -> "对话"
                    it.pinned -> "已置顶"
                    date == today -> "今天"
                    date == today.minusDays(1) -> "昨天"
                    date.isAfter(today.minusDays(7)) -> "近 7 天"
                    else -> "更早"
                }
            }
            sections.forEach { (section, entries) ->
                item { Text(section, Modifier.padding(start = 12.dp, top = 15.dp, bottom = 7.dp),
                    color = P.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                items(entries, key = { "c" + it.id }) { c ->
                    val selected = c.id == vm.id
                    val color by animateColorAsState(if (selected) P.tint else P.paper, label = "当前对话")
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color)
                        .combinedClickable(onClick = { close(); vm.open(c.id) }, onLongClick = { menu(c) })
                        .heightIn(min = 54.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                            Text(highlight(c.title.ifBlank { "未命名对话" }, q),
                                color = if (selected) P.gold else P.ink, fontSize = 15.sp, maxLines = 1,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                overflow = TextOverflow.Ellipsis)
                            val pending = active[c.id]
                            if (pending != null) Text(pending.label, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = P.gold)
                        }
                        if (quick.enabled && quick.cid == c.id) Icon(Icons.Rounded.NotificationsActive, "通知栏对话",
                            Modifier.size(16.dp), tint = P.gold)
                        ActionIcon(Icons.Rounded.MoreHoriz, "管理对话", tint = P.muted, size = 19) { menu(c) }
                    }
                }
            }
            if (!found.isNullOrEmpty()) {
                item { Text("消息", Modifier.padding(start = 12.dp, top = 16.dp, bottom = 6.dp), color = P.muted, fontSize = 12.sp) }
                items(found.orEmpty(), key = { "m" + it.id }) { m ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable { close(); vm.open(m.conversationId, m.id) }.padding(12.dp)) {
                        Text(m.conversationTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        val start = (m.content.indexOf(q, ignoreCase = true) - 14).coerceAtLeast(0)
                        Text(highlight((if (start > 0) "…" else "") + m.content.drop(start).take(180).replace("\n"," "), q),
                            color = P.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                    }
                }
                if (found?.size == 150) item { Text("仅显示最近 150 条匹配消息", Modifier.padding(12.dp), color = P.muted) }
            }
        }
        HorizontalDivider(color = P.border, modifier = Modifier.padding(top = 6.dp))
        NavRow(Icons.Rounded.Settings, "设置") { close(); vm.show(Page.SETTINGS) }
    }
}

@Composable
private fun highlight(text: String, q: String): AnnotatedString {
    val gold = P.gold
    return buildAnnotatedString {
        append(text)
        if (q.isNotBlank()) {
            val i = text.indexOf(q, ignoreCase = true)
            if (i >= 0) addStyle(SpanStyle(color = gold, fontWeight = FontWeight.Bold), i, i + q.length)
        }
    }
}

@Composable
private fun ConversationMenu(vm: HomeModel, c: ConversationEntity, busy: Boolean, close: () -> Unit) {
    var dialog by remember { mutableStateOf("") }
    var title by remember { mutableStateOf(c.title) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri: Uri? ->
        if (uri != null) vm.export(c, uri)
        close()
    }
    when (dialog) {
        "rename" -> AlertDialog(onDismissRequest = close, containerColor = P.panel,
            title = { Text("重命名对话", fontSize = 20.sp) },
            text = { OutlinedTextField(title, { title = it.take(80) }, singleLine = true,
                shape = RoundedCornerShape(16.dp), label = { Text("标题") }) },
            dismissButton = { TextButton(onClick = close) { Text("取消") } },
            confirmButton = { TextButton(onClick = { vm.rename(c, title); close() }, enabled = title.isNotBlank()) { Text("保存") } })
        "delete" -> Confirm("删除这个对话？", "只会删除新版手机中的对话和附件。操作无法撤销。", "删除", true, close) { vm.delete(c) }
        "export" -> Confirm("导出到文件？", "将保存为可阅读的 Markdown 文件，包含消息正文和附件名。请选一个安全的位置。", "选择位置",
            close = { dialog = "cancel" }) { dialog = "waiting"; file.launch("Hermes-${System.currentTimeMillis()}.md") }
        "cancel" -> LaunchedEffect(Unit) { close() }
        "waiting" -> LaunchedEffect(Unit) { /* System document picker owns the next interaction. */ }
        else -> ModalBottomSheet(onDismissRequest = close, containerColor = P.panel, sheetState = rememberModalBottomSheetState(true)) {
            Text(c.title, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp), fontSize = 18.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            NavRow(Icons.Rounded.Edit, "重命名", tail = {}) { dialog = "rename" }
            NavRow(Icons.Rounded.PushPin, if (c.pinned) "取消置顶" else "置顶对话", tail = {}) { vm.pin(c); close() }
            val quick by vm.app.quick.state.collectAsStateWithLifecycle()
            val pinned = quick.enabled && quick.cid == c.id
            NavRow(Icons.Rounded.NotificationsActive, if (pinned) "已固定到通知栏" else "固定到通知栏", tail = {}) {
                close(); vm.quickTarget = c.id
            }
            NavRow(Icons.Rounded.FileDownload, "导出对话", tail = {}) { dialog = "export" }
            if (!busy) NavRow(Icons.Rounded.DeleteOutline, "删除对话", tint = P.red, tail = {}) { dialog = "delete" }
            Spacer(Modifier.height(14.dp))
        }
    }
}
