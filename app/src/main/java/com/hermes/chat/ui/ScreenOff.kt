@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hermes.chat.ReplyServiceState
import com.hermes.chat.data.remote.Protocol

/** Report public Android signals only. The vendor-specific battery policy is not observable. */
@Composable
internal fun ScreenOffSettings(vm: HomeModel, close: () -> Unit) {
    val context = LocalContext.current
    val service by vm.app.replyService.collectAsStateWithLifecycle()
    val ready by vm.engine.connected.collectAsStateWithLifecycle()
    var restricted by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val vivo = remember {
        listOf(Build.MANUFACTURER, Build.BRAND).any { it.equals("vivo", true) || it.equals("iQOO", true) }
    }
    LifecycleResumeEffect(Unit) {
        restricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
        saving = context.getSystemService(PowerManager::class.java).isPowerSaveMode
        onPauseOrDispose { }
    }
    val limited = restricted || service == ReplyServiceState.RESTRICTED
    val status = when {
        restricted -> "系统已限制后台运行"
        service == ReplyServiceState.RESTRICTED -> "上次后台接收受限"
        saving -> "系统省电模式已开启"
        service == ReplyServiceState.ACTIVE -> "后台接收服务正在运行"
        else -> "发送时自动开启"
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = P.paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 22.dp)) {
            Text("锁屏接收", fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
            Text("发送后可以正常锁屏。接收时会短暂保持处理器工作，不会点亮屏幕。锁屏仍隐藏消息。",
                color = P.secondary, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.padding(vertical = 12.dp))
            Group {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val tint = if (limited || saving) P.gold else P.green
                        Icon(Icons.Rounded.BatteryChargingFull, null, tint = tint, modifier = Modifier.size(19.dp))
                        Text(status, Modifier.padding(start = 8.dp), fontSize = 15.sp, color = tint, fontWeight = FontWeight.Medium)
                    }
                    Text(when {
                        vm.cfg.protocol == Protocol.CHAT -> "已选兼容模式。断开后只能保留已收内容。可在连接设置的高级设置里选择自动模式。"
                        ready?.runs == true -> "小主机支持长任务。网络恢复后会继续取回原任务的结果。图片消息无法续传。"
                        ready != null -> "当前线路未报告长任务支持。普通流式回复断开后只保留已收内容。"
                        else -> "小主机支持长任务时，断网后可以继续获取结果。不会自动重发问题。"
                    }, Modifier.padding(top = 9.dp), color = P.secondary, fontSize = 13.sp, lineHeight = 20.sp)
                }
            }
            Caption(if (vivo) "如果 vivo 仍在锁屏后暂停" else "如果锁屏后仍会暂停")
            Text(if (vivo)
                "在手机「设置 → 电池 → 后台耗电管理」中找到黑白头像的 Hermes，按需选择「允许后台高耗电」。部分机型显示为「允许后台耗电」。"
                else "打开 Hermes 应用信息，检查电池用量和后台运行限制。允许后台运行可能增加耗电。",
                color = P.secondary, fontSize = 14.sp, lineHeight = 22.sp)
            Spacer(Modifier.height(18.dp))
            Primary("打开 Hermes 应用信息", Modifier.fillMaxWidth(), Icons.Rounded.Settings) {
                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null))) }
                    .onFailure { vm.alert("请在手机设置中找到 Hermes 的应用信息") }
            }
            TextButton(close, modifier = Modifier.fillMaxWidth().padding(top = 5.dp)) { Text("知道了") }
        }
    }
}
