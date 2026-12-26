package com.hermes.chat.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.BuildConfig
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*

@Composable
fun SettingsPage(vm: HomeModel) {
    val a = vm.appearance
    val ready by vm.engine.connected.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var screenOff by remember { mutableStateOf(false) }
    if (screenOff) ScreenOffSettings(vm) { screenOff = false }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.update(a.copy(notifications = it))
        if (!it) vm.alert("未开启通知，仍会在本机保存回复")
    }
    fun notifications(enabled: Boolean) {
        if (enabled && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else vm.update(a.copy(notifications = enabled))
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageTop("设置", vm::back)
        Column(Modifier.widthIn(max = MaxWidth).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 36.dp)) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                HermesMark(52.dp)
                Column(Modifier.padding(start = 15.dp)) {
                    Text("Hermes", fontWeight = FontWeight.SemiBold, fontSize = 23.sp)
                    Text("Android  ·  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = P.secondary, fontSize = 13.sp)
                }
            }
            Caption("我的小主机")
            Group {
                NavRow(Icons.Rounded.Dns, "连接设置", when {
                    ready != null -> "${ready!!.endpoint.route.label}已连接 · ${ready!!.latency} ms"
                    !vm.cfg.configured -> "添加局域网或 Cloudflare Tunnel"
                    vm.connection.checking -> "正在检查连接"
                    else -> "连接待检查"
                }) { vm.show(Page.CONNECT) }
            }
            val quick by vm.app.quick.state.collectAsStateWithLifecycle()
            Spacer(Modifier.height(10.dp))
            Group {
                NavRow(Icons.Rounded.NotificationsActive, "通知栏对话",
                    if (quick.enabled && vm.app.quick.granted) "已固定 · 通知不显示正文" else "直接回复、任务进度和快捷小窗") {
                    vm.quickTarget = ""
                }
                NavRow(Icons.Rounded.ScreenLockPortrait, "锁屏接收", "自动恢复长任务 · 后台耗电设置") {
                    screenOff = true
                }
            }
            Caption("外观")
            Group {
                Column(Modifier.padding(16.dp)) {
                    Options(listOf("system", "light", "dark"), a.mode,
                        { when (it) { "light" -> "浅色"; "dark" -> "深色"; else -> "跟随系统" } }) {
                        vm.update(a.copy(mode = it))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("对话字号", Modifier.weight(1f), fontSize = a.font.sp)
                        ActionIcon(Icons.Rounded.Remove, "减小字号", enabled = a.font > 14) { vm.update(a.copy(font = a.font - 1)) }
                        Text(a.font.toString(), fontWeight = FontWeight.Medium)
                        ActionIcon(Icons.Rounded.Add, "增大字号", enabled = a.font < 21) { vm.update(a.copy(font = a.font + 1)) }
                    }
                }
            }
            Caption("隐私与提醒")
            Group {
                Toggle(Icons.Rounded.VisibilityOff, "屏幕隐私保护", "隐藏任务预览，限制截屏和录屏", a.privateScreen) {
                    vm.update(a.copy(privateScreen = it))
                }
                Toggle(Icons.Rounded.NotificationsNone, "其他对话提醒", "通知中隐藏消息和对话标题", a.notifications, ::notifications)
                Toggle(Icons.Rounded.LightMode, "聊天时常亮", "停留在对话页面时保持亮屏", a.keepAwake) {
                    vm.update(a.copy(keepAwake = it))
                }
            }
            BackupRows(vm)
            if (vm.receipt.isNotEmpty()) {
                Caption("旧版迁移")
                Group {
                    Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = P.green)
                        Text(vm.receipt, Modifier.padding(start = 12.dp), color = P.secondary)
                    }
                }
            }
            Text("记录保存在这台手机上。卸载前可在对话菜单中导出正文。发送的内容也会交给你配置的 Hermes 处理。",
                Modifier.padding(horizontal = 6.dp, vertical = 18.dp), color = P.secondary, fontSize = 12.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun Toggle(icon: ImageVector, text: String, sub: String, checked: Boolean, change: (Boolean) -> Unit) {
    NavRow(icon, text, sub, tail = { Switch(checked, onCheckedChange = null) }) { change(!checked) }
}

@Composable
private fun Field(name: String, text: String, hint: String = "", secret: Boolean = false,
                  uri: Boolean = false, multi: Boolean = false, change: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(15.dp)
    OutlinedTextField(text, onValueChange = { change(if (multi) it.take(8000) else it.trim().take(8192)) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        label = { Text(name, fontSize = 14.sp) },
        placeholder = { if (hint.isNotBlank()) Text(hint, color = P.muted, fontSize = 14.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = when {
            secret -> KeyboardType.Password
            uri -> KeyboardType.Uri
            else -> KeyboardType.Text
        }, autoCorrectEnabled = false, imeAction = if (multi) ImeAction.Default else ImeAction.Next),
        singleLine = !multi, minLines = if (multi) 3 else 1, maxLines = if (multi) 8 else 1,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = P.border, focusedBorderColor = P.gold,
            unfocusedContainerColor = P.panel, focusedContainerColor = P.panel,
            focusedTextColor = P.ink, unfocusedTextColor = P.ink),
        shape = shape,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (secret) {{ ActionIcon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            if (visible) "隐藏内容" else "查看内容", tint = P.secondary, size = 20) { visible = !visible } }} else null)
}

@Composable
fun ConnectPage(vm: HomeModel) {
    val initial = vm.cfg
    var c by remember { mutableStateOf(initial) }
    var access by remember { mutableStateOf(initial.cfId.isNotBlank()) }
    var advanced by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf<Connection?>(null) }
    var report by remember { mutableStateOf<Map<Route, Pair<Boolean, String>>>(emptyMap()) }
    var error by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val http = c.lan.isNotBlank() && !c.lan.startsWith("https://", true)
    val scroll = rememberScrollState()
    fun edit(v: Connection) {
        c = v
        report = emptyMap()
        error = ""
    }
    fun leave() { if (c == initial) vm.back() else discard = true }
    fun differentServer(): Boolean {
        if (!initial.configured) return false
        fun unchanged(a: String, b: String, route: Route) = a.isNotBlank() && b.isNotBlank() &&
            runCatching { endpoint(a, route) == endpoint(b, route) }.getOrDefault(false)
        return !unchanged(c.lan, initial.lan, Route.LAN) && !unchanged(c.tunnel, initial.tunnel, Route.TUNNEL)
    }
    fun save(reset: Boolean) {
        focus.clearFocus()
        scope.launch {
            busy = true
            try {
                vm.save(c, reset)
                vm.alert("连接设置已保存")
            } catch (e: Exception) { error = e.readable() } finally { busy = false }
        }
    }
    fun test() {
        focus.clearFocus()
        val snap = c
        report = emptyMap()
        error = ""
        scope.launch {
            busy = true
            testing = snap
            try {
                val checks = snap.candidates(Route.AUTO)
                val jobs = checks.map { ep ->
                    launch {
                        val result = try {
                            val ready = vm.app.api.probe(snap, ep)
                            val kind = if (ready.runs && c.protocol != Protocol.CHAT) "支持长任务" else "流式对话"
                            true to "已连接 · ${ready.latency} ms · $kind"
                        } catch (e: Exception) { false to e.readable() }
                        if (snap == c) report = report + (ep.route to result)
                    }
                }
                jobs.forEach { it.join() }
            } catch (e: Exception) { error = e.readable() } finally { busy = false; testing = null }
        }
    }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        PageTop(if (initial.configured) "连接设置" else "连接 Hermes", ::leave) {
            ActionIcon(Icons.AutoMirrored.Rounded.HelpOutline, "连接帮助") { guide = true }
        }
        Column(Modifier.widthIn(max = MaxWidth).weight(1f).fillMaxWidth().verticalScroll(scroll)
            .padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(12.dp))
            Text("同一台小主机，两个入口", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("只填一个也能用。自动模式优先尝试局域网，连不上时再走公网。", Modifier.padding(top = 6.dp, bottom = 15.dp),
                color = P.secondary, fontSize = 14.sp, lineHeight = 22.sp)
            Options(Route.entries, c.route, { it.label }) { edit(c.copy(route = it)) }
            Spacer(Modifier.height(13.dp))
            Field("局域网地址", c.lan, "192.168.1.10:8642", uri = true) {
                edit(c.copy(lan = it, allowLanHttp = if (it == c.lan) c.allowLanHttp else false))
            }
            AnimatedVisibility(http) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { edit(c.copy(allowLanHttp = !c.allowLanHttp)) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(c.allowLanHttp, { edit(c.copy(allowLanHttp = it)) })
                    Text("仅在可信内网使用 HTTP。密钥和消息将以明文传输。", Modifier.padding(end = 8.dp), color = P.secondary,
                        fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
            Field("公网地址 · Cloudflare Tunnel", c.tunnel, "https://hermes.example.com", uri = true) {
                edit(c.copy(tunnel = it))
            }
            Text("使用指向 API Server 的 HTTPS 域名，可带路径前缀。", Modifier.padding(horizontal = 3.dp, vertical = 4.dp),
                color = P.secondary, fontSize = 12.sp, lineHeight = 18.sp)
            Field("Hermes API 密钥", c.apiKey, "API_SERVER_KEY", secret = true) {
                edit(c.copy(apiKey = it.removePrefix("Bearer ").trim()))
            }
            Spacer(Modifier.height(10.dp))
            Group {
                NavRow(Icons.Rounded.Shield, "Cloudflare Access", "仅在域名开启 Access 时填写",
                    tail = { Switch(access, null) }) {
                    access = !access
                    if (!access) edit(c.copy(cfId = "", cfSecret = ""))
                }
                AnimatedVisibility(access) {
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                        Field("Client ID", c.cfId, secret = true) { edit(c.copy(cfId = it)) }
                        Field("Client Secret", c.cfSecret, secret = true) { edit(c.copy(cfSecret = it)) }
                        Text("使用服务令牌。凭据仅发往公网入口。", color = P.secondary, fontSize = 12.sp)
                    }
                }
                HorizontalDivider(color = P.border, modifier = Modifier.padding(horizontal = 16.dp))
                NavRow(Icons.Rounded.Tune, "高级设置", tail = {
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = P.secondary)
                }) { advanced = !advanced }
                AnimatedVisibility(advanced) {
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                        Options(Protocol.entries, c.protocol, { it.label }) { edit(c.copy(protocol = it)) }
                        Text("自动模式优先使用可恢复的长任务。发送图片时使用兼容接口。", color = P.secondary,
                            fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 8.dp))
                        Field("模型别名", c.model, "默认使用小主机的模型") { edit(c.copy(model = it)) }
                        Field("系统提示词", c.prompt, "可选", multi = true) { edit(c.copy(prompt = it)) }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        Column(Modifier.widthIn(max = MaxWidth).fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
            if (error.isNotBlank()) Text(error, Modifier.padding(bottom = 9.dp), color = P.red, fontSize = 13.sp)
            if (testing == c && c.tunnel.isNotBlank() && Route.TUNNEL !in report)
                Text("正在检测公网，最多等待 30 秒", Modifier.padding(bottom = 6.dp), color = P.secondary, fontSize = 13.sp)
            report.forEach { (route, info) ->
                Text("${route.label}　${info.second}", Modifier.padding(bottom = 6.dp),
                    color = if (info.first) P.green else P.red, fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = ::test, enabled = !busy, shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, P.border), modifier = Modifier.weight(.9f).heightIn(min = 50.dp)) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("测试连接", color = P.ink, fontSize = 15.sp)
                }
                Primary("保存", Modifier.weight(1f), enabled = !busy) {
                    if (differentServer()) confirm = true else save(false)
                }
            }
        }
    }
    if (discard) Confirm("放弃修改？", "未保存的连接设置将丢失。", "放弃", true, { discard = false }) { vm.back() }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("还是同一台 Hermes 吗？") },
        text = { Text("切换到其他主机将保留旧对话供阅读，并从新对话开始，避免把历史发往不同主机。") },
        confirmButton = { TextButton({ confirm = false; save(false) }) { Text("同一台主机") } },
        dismissButton = { TextButton({ confirm = false; save(true) }) { Text("切换到其他主机") } })
    if (guide) Confirm("找到 API 地址",
        "在小主机的 Hermes 中启用 API Server，设置 API 密钥，并允许局域网访问。\n\n内网填写小主机 IP 和端口，默认 8642。公网填写 Cloudflare Tunnel 映射到 API Server 的 HTTPS 域名。\n\n请勿填写管理后台地址或 Tunnel Token。测试连接只验证接口，不会发送对话。",
        "知道了", close = { guide = false }) {}
}
