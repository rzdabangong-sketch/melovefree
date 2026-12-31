package com.xiaozhi.ai.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.xiaozhi.ai.control.PhoneController
import com.xiaozhi.ai.control.VoiceVolumeParser
import com.xiaozhi.ai.viewmodel.ConversationViewModel

/**
 * 本地「手机控制」面板：不连服务端也能直接测试音量、应用列表、打开应用、打电话，
 * 避免以前"没连服务就没反应"的困惑。服务端下发的 MCP 调用走 McpHandler 到同一套能力。
 */
@Composable
fun PhoneControlDialog(viewModel: ConversationViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val controller = viewModel.phone()
    var result by remember { mutableStateOf("点任意一项即可测试；这些能力服务端也能通过 MCP 调用") }
    var volume by remember { mutableStateOf(controller.getVolumePercent()) }
    var apps by remember { mutableStateOf<List<PhoneController.AppInfo>>(emptyList()) }
    var number by remember { mutableStateOf("") }
    var voiceCmd by remember { mutableStateOf("把音量调到50") }
    var showApps by remember { mutableStateOf(false) }

    val callPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        result = if (granted) "已获得拨打权限，再点一次「直接呼叫」" else "未获得拨打权限，可用「打开拨号盘」"
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("手机控制", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(result, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))

                // 1. 音量
                Text("① 设置音量：当前 $volume%", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Slider(
                    value = volume.toFloat(),
                    onValueChange = { volume = it.toInt() },
                    onValueChangeFinished = { result = controller.setVolumePercent(volume); volume = controller.getVolumePercent() },
                    valueRange = 0f..100f,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        result = controller.adjustVolume(-10); volume = controller.getVolumePercent()
                    }) { Text("-10") }
                    Button(onClick = {
                        result = controller.adjustVolume(10); volume = controller.getVolumePercent()
                    }) { Text("+10") }
                    TextButton(onClick = {
                        volume = controller.getVolumePercent(); result = "读取到当前音量 $volume%"
                    }) { Text("读取") }
                }
                Spacer(Modifier.height(10.dp))

                // 2. 应用列表与打开
                Text("② 读取手机软件 / 打开软件", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        apps = controller.listApps(300); showApps = true
                        result = "读取到 ${apps.size} 个可启动应用，点条目可直接打开"
                    }) { Text("读取软件") }
                    TextButton(onClick = { showApps = !showApps }) { Text(if (showApps) "收起" else "展开") }
                }
                if (showApps) {
                    LazyColumn(modifier = Modifier.height(200.dp).fillMaxWidth()) {
                        items(apps) { app ->
                            Column(modifier = Modifier
                                .fillMaxWidth()
                                .clickable { result = controller.openApp(app.packageName) }
                                .padding(vertical = 6.dp, horizontal = 4.dp)) {
                                Text(app.label, fontSize = 14.sp)
                                Text(app.packageName, fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))

                // 3. 打电话
                Text("③ 打电话", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                OutlinedTextField(
                    value = number, onValueChange = { number = it },
                    label = { Text("电话号码") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { result = controller.dial(number) }) { Text("打开拨号盘") }
                    Button(onClick = {
                        if (androidx.core.content.ContextCompat.checkSelfPermission(
                                context, Manifest.permission.CALL_PHONE
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) result = controller.makeCall(number)
                        else callPerm.launch(Manifest.permission.CALL_PHONE)
                    }) { Text("直接呼叫") }
                }
                Spacer(Modifier.height(10.dp))

                // ④ 离线验证「语音指令 → 音量」链路，不连服务也能自证修复是否生效
                Text("④ 测试语音音量指令（无需连服务）", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                OutlinedTextField(
                    value = voiceCmd, onValueChange = { voiceCmd = it },
                    label = { Text("说一句话，如：把音量调到50") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = {
                    result = when (val v = VoiceVolumeParser.parse(voiceCmd)) {
                        is VoiceVolumeParser.Intent.Absolute -> controller.setVolumePercent(v.value)
                        is VoiceVolumeParser.Intent.Relative -> controller.adjustVolume(v.delta)
                        VoiceVolumeParser.Intent.Query -> "当前媒体音量：${controller.getVolumePercent()}%"
                        VoiceVolumeParser.Intent.None -> "未识别为音量指令，会交给服务端处理"
                    }
                    volume = controller.getVolumePercent()
                }) { Text("执行这句") }

                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}
