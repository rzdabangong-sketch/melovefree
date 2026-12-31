package com.xiaozhi.ai.control

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.gson.JsonObject

/**
 * 手机控制能力集合：音量、已装应用、打开应用、拨打电话。
 * 既供 MCP 工具调用（服务端/IoT 下发），也供本地「手机控制」面板直接测试。
 */
class PhoneController(private val context: Context) {

    data class AppInfo(val label: String, val packageName: String)

    private val audio: AudioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val pm: PackageManager = context.packageManager

    /** 媒体音量，归一化为 0~100（与小智官方 set_volume 工具口径一致） */
    fun getVolumePercent(): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (cur * 100 / max).coerceIn(0, 100)
    }

    fun setVolumePercent(percent: Int): String {
        val p = percent.coerceIn(0, 100)
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = (p * max / 100).coerceIn(0, max)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
            // 回读实际值：区分「代码没跑」和「跑了但被系统拒绝」
            val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (actual != target) {
                // 部分 ROM 对 setStreamVolume 有限制，改用增量调节兜底
                val delta = target - actual
                val direction = if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(kotlin.math.abs(delta)) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                }
            }
            val now = getVolumePercent()
            if (now == p || kotlin.math.abs(now - p) <= 100 / max + 1) {
                "音量已设置为 $now%（目标 $p%）"
            } else {
                "音量设置被系统拒绝：当前仍为 $now%（目标 $p%）。请检查勿扰模式/省电策略/Android 15 媒体音量限制"
            }
        } catch (e: SecurityException) {
            "设置音量失败：系统勿扰模式或策略限制（${e.message}）"
        } catch (e: Exception) {
            "设置音量失败：${e.message}"
        }
    }

    fun adjustVolume(deltaPercent: Int): String =
        setVolumePercent(getVolumePercent() + deltaPercent)

    /** 读取手机上可启动的应用（名称 + 包名），按名称排序 */
    fun listApps(limit: Int = 300): List<AppInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = pm.queryIntentActivities(intent, 0)
        val self = context.packageName
        return resolves.mapNotNull { ri ->
            try {
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == self || label.isEmpty()) null else AppInfo(label, pkg)
            } catch (_: Exception) { null }
        }.distinctBy { it.packageName }.sortedBy { it.label }.take(limit.coerceIn(1, 500))
    }

    fun appsText(limit: Int = 60): String {
        val apps = listApps(500)
        if (apps.isEmpty()) return "未读取到应用列表（检查 QUERY_ALL_PACKAGES 权限）"
        val shown = apps.take(limit)
        val sb = StringBuilder("共 ${apps.size} 个可启动应用，列出前 ${shown.size} 个：\n")
        shown.forEach { sb.append("${it.label} (${it.packageName})\n") }
        return sb.toString().trim()
    }

    /** 按名称（模糊）或包名打开应用 */
    fun openApp(query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "打开应用失败：缺少应用名称或包名"
        val apps = listApps(500)
        val hit = apps.firstOrNull { it.packageName.equals(q, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.equals(q, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
        val pkg = hit?.packageName ?: q
        val launch = pm.getLaunchIntentForPackage(pkg)
            ?: return "打开应用失败：找不到「$q」的可启动入口"
        return try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            context.startActivity(launch)
            "已打开应用：${hit?.label ?: pkg}"
        } catch (e: Exception) {
            "打开应用失败：${e.message}"
        }
    }

    private fun hasCallPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

    private fun cleanNumber(raw: String): String =
        raw.trim().replace(Regex("[\\s\\-()（）]"), "")

    /** 打开系统拨号盘（无需 CALL_PHONE 权限） */
    fun dial(number: String): String {
        val n = cleanNumber(number)
        if (n.isEmpty()) return "拨号失败：号码为空"
        return try {
            val i = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            "已打开拨号盘：$n（需手动按拨打）"
        } catch (e: Exception) {
            "打开拨号盘失败：${e.message}"
        }
    }

    /** 直接拨打电话；无 CALL_PHONE 权限时自动降级为打开拨号盘 */
    fun makeCall(number: String): String {
        val n = cleanNumber(number)
        if (n.isEmpty()) return "打电话失败：号码为空"
        if (!hasCallPermission()) return "未授予 CALL_PHONE 权限，已改为打开拨号盘：${dial(n)}"
        return try {
            val i = Intent(Intent.ACTION_CALL, Uri.parse("tel:$n"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            "正在呼叫：$n"
        } catch (e: SecurityException) {
            "直接呼叫被系统拒绝（${e.message}），${dial(n)}"
        } catch (e: Exception) {
            "打电话失败：${e.message}，${dial(n)}"
        }
    }

    fun deviceStatus(): JsonObject = JsonObject().apply {
        addProperty("volume", getVolumePercent())
        addProperty("app_count", listApps(500).size)
        addProperty("call_permission", hasCallPermission())
        addProperty("android_sdk", Build.VERSION.SDK_INT)
        addProperty("client", "xiaozhi-android-portrait")
    }
}
