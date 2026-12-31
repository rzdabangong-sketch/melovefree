package com.xiaozhi.ai.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.xiaozhi.ai.viewmodel.ConversationViewModel

/**
 * 「形象动画」对话框：直接导入 GIF / animated WebP / MP4 作为待机或说话动画。
 * 无需"所有文件访问权限"，用系统文件选择器选完即复制到 App 私有目录。
 */
@Composable
fun MotionDialog(viewModel: ConversationViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("已内置两段视频（无音轨）；也可导入自己的 GIF / WebP / MP4 覆盖") }

    fun refresh() {
        version++
        viewModel.bumpMotion()
    }

    val importTalk = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = MotionAssets.import(context, uri, MotionAssets.SLOT_TALK)
            status = if (name != null) "已导入说话动画：$name" else "导入失败，换一个 GIF / WebP / MP4 试试"
            refresh()
        }
    }
    val importIdle = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = MotionAssets.import(context, uri, MotionAssets.SLOT_IDLE)
            status = if (name != null) "已导入待机动画：$name" else "导入失败，换一个 GIF / WebP / MP4 试试"
            refresh()
        }
    }
    val mime = arrayOf("image/gif", "image/webp", "video/mp4", "video/*", "image/*")

    // version 变化时重新读取当前素材（无副作用读取，放在组合期）
    val idleName = remember(version) { MotionAssets.resolve(context, MotionAssets.SLOT_IDLE)?.name }
    val talkName = remember(version) { MotionAssets.resolve(context, MotionAssets.SLOT_TALK)?.name }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("形象动画", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(14.dp))

                Text("待机动画：${idleName ?: "内置视频"}", fontSize = 15.sp)
                Text("说话动画：${talkName ?: "内置视频（只导入一个时两段共用）"}", fontSize = 15.sp)
                Spacer(Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { importIdle.launch(mime) }) { Text("导入待机") }
                    Button(onClick = { importTalk.launch(mime) }) { Text("导入说话") }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    MotionAssets.clear(context)
                    status = "已恢复内置视频"
                    refresh()
                }) { Text("恢复内置视频") }
                Spacer(Modifier.height(10.dp))
                Text(
                    "内置两段 MP4 已去掉背景音、统一 760×1240 画布，静音循环播放；" +
                        "说话时自动切「说话动画」，待机/挂断后切「待机动画」。" +
                        "也可导入自己的 GIF / animated WebP / MP4 覆盖任一槽位，" +
                        "走系统文件选择器，不需要所有文件访问权限。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}
