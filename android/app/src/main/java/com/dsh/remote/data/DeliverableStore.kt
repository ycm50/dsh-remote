package com.dsh.remote.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException

/**
 * 交付文件的本地落盘：
 * - 「下载」走系统下载目录：API 29+ 用 MediaStore.Downloads 写入 Download/DSH/，
 *   API 26–28 写应用私有的 getExternalFilesDir("downloads")（都不需要存储权限）。
 * - 「打开」先缓存到 getExternalFilesDir("deliverables")，再由 FileProvider 授权给其它应用。
 * 文件名统一消毒（去掉路径与非法字符），同一目录重名时追加 " (1)"。
 * 所有方法都是同步 IO，调用方必须放在 Dispatchers.IO 上。
 */
internal object DeliverableStore {

    private const val DOWNLOAD_SUBDIR = "DSH"
    private const val LEGACY_DOWNLOAD_DIR = "downloads"
    private const val CACHE_DIR = "deliverables"
    private const val MAX_NAME_LENGTH = 100
    private val ILLEGAL_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** 打开前的缓存目标：hit=true 表示磁盘上已有同大小文件，可直接打开。 */
    data class CacheTarget(val file: File, val hit: Boolean)

    /** 下载结果：文件名 + 给人看的位置（API 29+ 为「Download/DSH」，旧系统为绝对路径）。 */
    data class Saved(val name: String, val location: String)

    /** 去掉路径与非法字符，保留扩展名；超长时截断主干，空名兜底 file。 */
    fun sanitizeName(name: String): String {
        val raw = name.trim().substringAfterLast('/').substringAfterLast('\\')
        val builder = StringBuilder(raw.length)
        for (ch in raw) {
            val keep = ch.code >= 0x20 && ch.code != 0x7F && !ILLEGAL_CHARS.contains(ch)
            builder.append(if (keep) ch else '_')
        }
        var cleaned = builder.toString().trim().trim('.')
        if (cleaned.isEmpty()) return "file"
        if (cleaned.length > MAX_NAME_LENGTH) {
            val dot = cleaned.lastIndexOf('.')
            cleaned = if (dot > 0 && cleaned.length - dot <= 12) {
                val head = MAX_NAME_LENGTH - (cleaned.length - dot)
                cleaned.substring(0, head.coerceAtLeast(1)) + cleaned.substring(dot)
            } else {
                cleaned.substring(0, MAX_NAME_LENGTH)
            }
        }
        return cleaned.ifEmpty { "file" }
    }

    /** dir 下不冲突的文件：a.pdf -> a (1).pdf -> a (2).pdf。 */
    fun uniqueFile(dir: File, name: String): File {
        val safe = sanitizeName(name)
        val first = File(dir, safe)
        if (!first.exists()) return first
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val extension = if (dot > 0) safe.substring(dot) else ""
        for (index in 1..999) {
            val candidate = File(dir, stem + " (" + index.toString() + ")" + extension)
            if (!candidate.exists()) return candidate
        }
        return File(dir, stem + " (" + System.currentTimeMillis().toString() + ")" + extension)
    }

    fun cacheDirectory(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, CACHE_DIR)
    }

    /** 打开前的缓存：命中（同大小）直接返回，否则返回待写入的目标文件。 */
    fun cacheTarget(context: Context, name: String, size: Long): CacheTarget? {
        val dir = cacheDirectory(context)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, sanitizeName(name))
        if (target.isFile && (size <= 0L || target.length() == size)) return CacheTarget(target, true)
        if (target.isFile) target.delete()
        return CacheTarget(target, false)
    }

    /** 下载到系统下载目录：API 29+ MediaStore.Downloads，26–28 应用私有 downloads。 */
    fun saveToDownloads(context: Context, name: String, mediaType: String, bytes: ByteArray): Saved {
        val safe = sanitizeName(name)
        val type = mediaType.trim().ifBlank { "application/octet-stream" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveToMediaStore(context, safe, type, bytes)
        }
        val base = context.getExternalFilesDir(LEGACY_DOWNLOAD_DIR)
            ?: throw IOException("外部存储不可用，无法保存文件")
        if (!base.isDirectory && !base.mkdirs()) throw IOException("无法创建下载目录")
        val target = uniqueFile(base, safe)
        target.writeBytes(bytes)
        return Saved(target.name, target.absolutePath)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(
        context: Context,
        safeName: String,
        mediaType: String,
        bytes: ByteArray,
    ): Saved {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, mediaType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBDIR)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法在下载目录创建文件")
        try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("无法写入下载目录")
            stream.use { it.write(bytes) }
            val done = ContentValues()
            done.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (ignored: Exception) {
            }
            throw e
        }
        // MediaStore 在同名冲突时会自己追加 " (1)"，以落盘后的实际名字回报。
        var actualName = safeName
        try {
            resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val value = cursor.getString(index)
                        if (!value.isNullOrBlank()) actualName = value
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return Saved(actualName, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBDIR)
    }
}
