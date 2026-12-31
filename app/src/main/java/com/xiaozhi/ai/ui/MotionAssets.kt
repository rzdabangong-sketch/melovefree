package com.xiaozhi.ai.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * 形象动画素材管理。
 *
 * 内置两段 MP4（已去音轨、统一 760×1240 画布）：
 * builtin_idle.mp4 → 待机槽，builtin_talk.mp4 → 说话槽。
 * 首次进入时释放到 App 私有目录（VideoView 只能读文件路径，不能直接读 assets）。
 * 也支持用户用系统文件选择器（SAF，不需要"所有文件访问权限"）导入
 * GIF / animated WebP / MP4 覆盖任一槽位；有自定义素材时优先播放它。
 */
object MotionAssets {
    const val SLOT_IDLE = "motion_idle"
    const val SLOT_TALK = "motion_talk"

    private val EXTS = listOf("gif", "webp", "mp4")

    /** 内置视频：assets 文件名 → 槽位 */
    private val BUILTIN = mapOf(
        SLOT_IDLE to "builtin_idle.mp4",
        SLOT_TALK to "builtin_talk.mp4"
    )

    data class Source(val path: String, val video: Boolean, val name: String)

    private fun file(context: Context, slot: String, ext: String) =
        File(context.filesDir, "$slot.$ext")

    /** 找某个槽位已导入的素材 */
    fun resolve(context: Context, slot: String): Source? {
        for (ext in EXTS) {
            val f = file(context, slot, ext)
            if (f.exists() && f.length() > 0) {
                return Source(f.absolutePath, ext == "mp4", "$slot.$ext")
            }
        }
        return null
    }

    /**
     * 首次进入时把 assets 里的两段内置视频释放到私有目录。
     * 只在对应槽位没有任何素材时才写，用户导入的自定义素材永远优先。
     * 用临时文件 + 重命名，避免写到一半被读到损坏的 mp4。
     */
    fun ensureBuiltin(context: Context) {
        for ((slot, asset) in BUILTIN) {
            if (resolve(context, slot) != null) continue
            val target = file(context, slot, "mp4")
            val tmp = File(context.filesDir, "$slot.mp4.tmp")
            try {
                context.assets.open(asset).use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                if (tmp.length() > 0 && tmp.renameTo(target)) {
                    android.util.Log.d("MotionAssets", "释放内置视频: ${target.name}")
                } else {
                    tmp.delete()
                }
            } catch (e: Exception) {
                tmp.delete()
                android.util.Log.w("MotionAssets", "释放内置视频失败: $asset", e)
            }
        }
    }

    /** 说话时优先 talk 槽，待机优先 idle 槽；只导入一个时两边都能用 */
    fun resolveFor(context: Context, speaking: Boolean): Source? {
        ensureBuiltin(context)
        val primary = if (speaking) SLOT_TALK else SLOT_IDLE
        val fallback = if (speaking) SLOT_IDLE else SLOT_TALK
        return resolve(context, primary) ?: resolve(context, fallback)
    }

    private fun displayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else ""
            }.orEmpty()
        } catch (_: Exception) { "" }
    }

    private fun extOf(context: Context, uri: Uri): String {
        val name = displayName(context, uri).lowercase()
        for (e in EXTS) if (name.endsWith(".$e")) return e
        val mime = try { context.contentResolver.getType(uri).orEmpty() } catch (_: Exception) { "" }
        return when {
            mime.contains("gif") -> "gif"
            mime.contains("webp") -> "webp"
            mime.contains("mp4") || mime.startsWith("video/") -> "mp4"
            else -> "gif"
        }
    }

    /** 用 SAF 把选中的文件复制进私有目录；返回文件名或 null */
    fun import(context: Context, uri: Uri, slot: String): String? {
        return try {
            val ext = extOf(context, uri)
            // 清掉该槽位的其它扩展名文件，避免残留旧素材抢先命中
            for (e in EXTS) {
                val f = file(context, slot, e)
                if (e != ext && f.exists()) f.delete()
            }
            val target = file(context, slot, ext)
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            } ?: return null
            if (target.length() <= 0) return null
            "$slot.$ext (${target.length() / 1024}KB)"
        } catch (e: Exception) { null }
    }

    /** 恢复内置视频：删除两个槽位的自定义素材，再释放一次内置 MP4 */
    fun clear(context: Context) {
        for (slot in listOf(SLOT_IDLE, SLOT_TALK)) {
            for (e in EXTS) {
                val f = file(context, slot, e)
                if (f.exists()) f.delete()
            }
        }
        ensureBuiltin(context)
    }
}
