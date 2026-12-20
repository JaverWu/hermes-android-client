package com.hermes.chat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

@Composable
fun BackupRows(vm: HomeModel) {
    var request by remember { mutableStateOf<Uri?>(null) }
    var restore by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null) { restore = false; request = it }
    }
    val read = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { restore = true; request = it }
    }
    Caption("本机记录")
    Group {
        NavRow(Icons.Rounded.Lock, "加密备份", "将全部对话正文存到文件") {
            if (vm.archiving) return@NavRow
            save.launch("Hermes-${java.time.LocalDate.now()}.hermes")
        }
        NavRow(Icons.Rounded.Restore, "从备份恢复", "只添加本机没有的对话") {
            if (!vm.archiving) read.launch(arrayOf("*/*"))
        }
        if (vm.archiving) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    val location = request ?: return
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val valid = password.length >= 8 && (restore || password == repeat)
    AlertDialog(onDismissRequest = { request = null }, containerColor = P.panel,
        title = { Text(if (restore) "恢复对话" else "设置备份密码", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (restore) "不会覆盖现有对话。恢复后继续聊天时，相关上下文会发送到当前配置的 Hermes。"
                    else "包含标题、正文和附件名，不包含附件文件、密钥或草稿。正文合计上限 16 MB。请妥善保管密码，忘记后无法找回。",
                    color = P.secondary, fontSize = 14.sp, lineHeight = 21.sp)
                @Composable fun secret(name: String, v: String, change: (String) -> Unit) {
                    OutlinedTextField(v, { change(it.take(128)) }, label = { Text(name, fontSize = 13.sp) },
                        modifier = Modifier.padding(top = 8.dp), shape = RoundedCornerShape(13.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
                secret(if (restore) "备份密码" else "密码，至少 8 个字符", password) { password = it }
                if (!restore) secret("再次输入密码", repeat) { repeat = it }
                if (!restore && repeat.isNotEmpty() && repeat != password) Text("两次输入的密码不一致", color = P.red, fontSize = 12.sp)
            }
        }, confirmButton = { TextButton(enabled = valid, onClick = {
            vm.archive(location, password.toCharArray(), restore)
            password = ""; repeat = ""; request = null
        }) { Text(if (restore) "恢复" else "加密保存") } },
        dismissButton = { TextButton({ request = null }) { Text("取消") } })
}
