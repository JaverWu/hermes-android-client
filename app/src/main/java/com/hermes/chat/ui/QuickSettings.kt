@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import com.hermes.chat.R
import com.hermes.chat.quick.HermesTile
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.quick.QuickCenter

@Composable
fun QuickSettings(vm: HomeModel, cid: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val center = vm.app.quick
    val p by center.state.collectAsStateWithLifecycle()
    val rebind = cid.isNotBlank() && (!p.enabled || p.cid != cid)
    var permitted by remember { mutableStateOf(center.granted) }
    var denied by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        permitted = center.granted
        onPauseOrDispose { }
    }
    fun done() {
        center.configure(true, cid.ifBlank { p.cid })
        vm.alert(if (rebind) "这段对话已固定到通知栏" else "已固定快捷对话，下拉通知栏即可提问")
        close()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permitted = center.granted
        if (ok && permitted) done() else denied = true
    }
    fun settings() {
        val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        if (center.manager.areNotificationsEnabled()) {
            i.action = Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
            i.putExtra(Settings.EXTRA_CHANNEL_ID, QuickCenter.CHANNEL)
        }
        runCatching { ctx.startActivity(i) }.onFailure { vm.alert("请在系统设置中允许 Hermes 通知") }
    }
    fun enable() {
        if (!vm.cfg.configured) {
            close()
            vm.show(Page.CONNECT)
        } else if (center.granted) done()
        else if (!denied && Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else settings()
    }
    fun offerTile() {
        val tip = "在控制中心的编辑菜单里添加「问 Hermes」"
        if (Build.VERSION.SDK_INT < 33) { close(); vm.alert(tip); return }
        val status = ctx.getSystemService(StatusBarManager::class.java)
        close()
        runCatching {
            status.requestAddTileService(ComponentName(ctx, HermesTile::class.java), "问 Hermes",
                Icon.createWithResource(ctx, R.drawable.ic_status), ctx.mainExecutor) { result ->
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> vm.alert("已添加「问 Hermes」")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> vm.alert("控制中心已有「问 Hermes」")
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> vm.alert(tip)
                }
            }
        }.onFailure { vm.alert(tip) }
    }
    val active = p.enabled && permitted
    ModalBottomSheet(onDismissRequest = close, containerColor = P.paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 19.dp, end = 19.dp, bottom = 16.dp)) {
            Text(if (rebind) "固定到通知栏" else "通知栏对话", fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
            Text(if (rebind) "通知栏将一直回复这段对话。此前固定的记录仍会保留。"
                else "下拉后点输入栏，直接开始打字。点「小窗」只查看回复，关闭后回到刚才的应用。",
                fontSize = 14.sp, lineHeight = 22.sp, color = P.secondary, modifier = Modifier.padding(vertical = 12.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(P.panel)
                .border(1.dp, P.border, RoundedCornerShape(22.dp)).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HermesMark(32.dp)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("Hermes", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("正在回复　·　已收 128 字", fontSize = 13.sp, color = P.secondary)
                    }
                    Text("示例", fontSize = 11.sp, color = P.muted)
                }
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 14.dp).height(3.dp),
                    color = P.gold, trackColor = P.tint)
            }
            Row(Modifier.padding(top = 15.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Lock, null, tint = P.green, modifier = Modifier.size(17.dp))
                Text("通知只显示状态、用时和字数。锁屏时隐藏，不在通知里审批操作。输入文字时请注意周围环境。",
                    Modifier.padding(start = 9.dp), color = P.secondary, fontSize = 12.sp, lineHeight = 19.sp)
            }
            if (denied && !permitted) Text("尚未取得通知权限，请在系统中允许通知后回来。", color = P.red, fontSize = 13.sp)
            if (!active || rebind) Primary(when {
                !vm.cfg.configured -> "连接我的 Hermes"
                denied && !permitted -> "打开系统通知设置"
                rebind -> "固定这段对话"
                else -> "开启并固定快捷对话"
            }, Modifier.padding(top = 8.dp).fillMaxWidth(), icon = Icons.Rounded.NotificationsActive, onClick = ::enable)
            else {
                Primary("打开快捷小窗", Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.OpenInNew) {
                    close()
                    ctx.startActivity(center.miniIntent(p))
                }
                NavRow(Icons.Rounded.DashboardCustomize, "添加到控制中心", "点「问 Hermes」直接输入消息", onClick = ::offerTile)
                TextButton(onClick = { center.refresh(); close(); vm.alert("已重新显示通知栏对话") },
                    modifier = Modifier.fillMaxWidth()) { Text("重新显示通知") }
            }
            if (p.enabled && !rebind) {
                TextButton(onClick = { center.configure(false); close(); vm.alert("已关闭，记录仍保存在手机") },
                    modifier = Modifier.fillMaxWidth()) { Text("关闭通知栏对话", color = P.secondary) }
            }
        }
    }
}
