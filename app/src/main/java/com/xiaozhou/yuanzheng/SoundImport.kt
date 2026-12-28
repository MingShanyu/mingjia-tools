package com.xiaozhou.yuanzheng

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns

/**
 * 自定义铃声：把你选的音频搬进手机音乐库（Music/鸣家工具屋），换回一个系统认得的 content:// 地址。
 *
 * 为什么不放 App 私有目录 + FileProvider？
 *   通知渠道的声音是 system_server 去播的，它读 App 的 FileProvider 会被权限挡住，
 *   结果是通知照弹、一点声都没有，而且不报错 —— 最难查的那种失败。
 *   MediaStore 的地址是系统自己的，读得动。
 *
 * 顺带的好处：进了音乐库，系统闹钟里也能把它选成铃声。
 * 代价：音乐 App 里会多一条，别在那儿删它 —— 删了铃声就哑了（会退回三连嘀嘀嘀）。
 */
object SoundImport {

    private const val DIR = "Music/鸣家工具屋"

    /** Android 10 以下写媒体库要额外权限，先只在这之上开放（你的手机是 13） */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** 选中的音频叫什么名字（系统文件选择器给的显示名） */
    fun displayName(ctx: Context, uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) return c.getString(i) ?: "我的铃声"
                    }
                }
        }
        return "我的铃声"
    }

    /**
     * 复制进音乐库，返回新地址；失败返回 null。
     * 用 IS_PENDING，拷完才对外可见 —— 半截文件不会被音乐 App 扫到。
     */
    fun import(ctx: Context, src: Uri, rawName: String, prefix: String = "远征铃声"): Uri? {
        if (!supported()) return null
        val res = ctx.contentResolver
        val mime = res.getType(src) ?: "audio/mpeg"
        val ext = extOf(mime, rawName)
        val stamp = System.currentTimeMillis()
        val shown = "${prefix}_${baseName(rawName)}_$stamp.$ext"

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, shown)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, DIR)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val dst = runCatching { res.insert(collection, values) }.getOrNull() ?: return null

        val ok = runCatching {
            res.openInputStream(src)?.use { input ->
                res.openOutputStream(dst)?.use { out -> input.copyTo(out, 64 * 1024) }
            } ?: error("打不开选中的音频")
            true
        }.getOrDefault(false)

        if (!ok) {
            runCatching { res.delete(dst, null, null) }
            return null
        }

        values.clear()
        values.put(MediaStore.Audio.Media.IS_PENDING, 0)
        runCatching { res.update(dst, values, null, null) }
        return dst
    }

    /** 换铃声时把上一次搬进去的那条删掉，别在音乐库里堆一串 */
    fun deleteOld(ctx: Context, uriText: String) {
        if (uriText.isBlank()) return
        runCatching { ctx.contentResolver.delete(Uri.parse(uriText), null, null) }
    }

    private fun extOf(mime: String, name: String): String {
        val byMime = when {
            mime.contains("wav", true) || mime.contains("x-wav", true) -> "wav"
            mime.contains("ogg", true) -> "ogg"
            mime.contains("m4a", true) || mime.contains("mp4", true) -> "m4a"
            mime.contains("flac", true) -> "flac"
            mime.contains("amr", true) -> "amr"
            mime.contains("mpeg", true) || mime.contains("mp3", true) -> "mp3"
            else -> ""
        }
        if (byMime.isNotEmpty()) return byMime
        return name.substringAfterLast('.', "mp3").lowercase().take(5)
    }

    private fun baseName(name: String): String =
        name.substringBeforeLast('.').take(18).ifBlank { "铃声" }
}
