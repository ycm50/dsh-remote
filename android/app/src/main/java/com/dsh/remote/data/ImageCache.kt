package com.dsh.remote.data

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * 消息图片的磁盘缓存：应用内部存储 <filesDir>/tmp/graphs/。
 * 文件名 = 安全化后的图片 id + 按 mediaType 推断的扩展名（sha256:xxx -> sha256_xxx + .png）。
 * 所有方法都做同步磁盘 IO，调用方必须放在 Dispatchers.IO 上；失败一律静默。
 */
internal object ImageCache {

    private const val DIR_PARENT = "tmp"
    private const val DIR_NAME = "graphs"
    /** 文件名主干上限，避免超长 id 触发文件系统限制。 */
    private const val MAX_NAME_LENGTH = 120

    fun directory(context: Context): File = File(File(context.filesDir, DIR_PARENT), DIR_NAME)

    /** 图片 id 里的 ':'、'/' 等路径字符统一换成 '_'，并补扩展名。 */
    fun fileName(ref: MessageImage): String = sanitize(ref.id) + extension(ref.mediaType)

    fun fileFor(context: Context, ref: MessageImage): File = File(directory(context), fileName(ref))

    /** 命中磁盘时返回文件字节；不存在或读失败返回 null。 */
    fun read(context: Context, ref: MessageImage): ByteArray? {
        if (ref.id.isEmpty()) return null
        return try {
            val file = fileFor(context, ref)
            if (!file.isFile) null else file.readBytes()
        } catch (e: Exception) {
            null
        }
    }

    /** 写入磁盘；目录不存在就先 mkdirs，写失败不影响显示。 */
    fun write(context: Context, ref: MessageImage, bytes: ByteArray) {
        if (ref.id.isEmpty() || bytes.isEmpty()) return
        try {
            val dir = directory(context)
            if (!dir.isDirectory && !dir.mkdirs()) return
            val file = fileFor(context, ref)
            if (file.isFile && file.length() == bytes.size.toLong()) return
            file.writeBytes(bytes)
        } catch (e: Exception) {
            // 落盘失败只影响下次是否能走磁盘，不影响本次显示
        }
    }

    /** 当前缓存占用：字节数 to 文件数。 */
    fun stats(context: Context): Pair<Long, Int> {
        val dir = directory(context)
        if (!dir.isDirectory) return 0L to 0
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return 0L to 0
        var bytes = 0L
        var count = 0
        for (file in files) {
            if (!file.isFile) continue
            bytes += file.length()
            count += 1
        }
        return bytes to count
    }

    /** 清空目录下的所有文件，返回删除的文件数。 */
    fun clear(context: Context): Int {
        val dir = directory(context)
        if (!dir.isDirectory) return 0
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return 0
        var removed = 0
        for (file in files) {
            if (file.isFile && file.delete()) removed += 1
        }
        return removed
    }

    private fun sanitize(id: String): String {
        val builder = StringBuilder(id.length.coerceAtMost(MAX_NAME_LENGTH))
        for (ch in id) {
            val keep = ch.isLetterOrDigit() || ch == '-' || ch == '_'
            builder.append(if (keep) ch else '_')
            if (builder.length >= MAX_NAME_LENGTH) break
        }
        val name = builder.toString().trim('_')
        return name.ifEmpty { "image-" + id.hashCode().toString() }
    }

    private fun extension(mediaType: String): String {
        val subtype = mediaType.substringAfter('/', "").trim().lowercase(Locale.US)
        return when (subtype) {
            "png" -> ".png"
            "jpeg", "jpg" -> ".jpg"
            "webp" -> ".webp"
            "gif" -> ".gif"
            "bmp" -> ".bmp"
            "heic", "heif" -> ".heic"
            "avif" -> ".avif"
            else -> ".img"
        }
    }
}
