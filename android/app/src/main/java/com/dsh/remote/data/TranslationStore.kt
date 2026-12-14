package com.dsh.remote.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * 翻译结果的磁盘缓存：<filesDir>/tmp/translate/<sha256(engine + 原文)>.txt。
 * 与图片缓存的 tmp/graphs 同级；读取时优先复用，未命中才走网络翻译。
 * 按引擎分别缓存：切换 Bing / Google 时会重新翻译，但各自的结果都保留。
 */
object TranslationStore {
    private const val DIR_NAME = "translate"
    private const val MAX_BYTES = 64 * 1024

    fun directory(context: Context): File = File(File(context.filesDir, "tmp"), DIR_NAME)

    private fun key(provider: String, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((provider + "\n" + text).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun fileFor(context: Context, provider: String, text: String): File =
        File(directory(context), key(provider, text) + ".txt")

    /** 读取缓存；没有或为空返回 null。 */
    fun read(context: Context, provider: String, text: String): String? {
        val file = fileFor(context, provider, text)
        if (!file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8).trim().ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    /** 写入缓存（先写 .tmp 再改名，避免半截文件）；失败静默忽略。 */
    fun write(context: Context, provider: String, text: String, translated: String) {
        val value = translated.trim()
        if (value.isEmpty() || value.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return
        try {
            val dir = directory(context).apply { mkdirs() }
            val target = File(dir, key(provider, text) + ".txt")
            val temp = File(dir, target.name + ".tmp")
            temp.writeText(value, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(value, Charsets.UTF_8)
                temp.delete()
            }
        } catch (e: Exception) {
            // 缓存失败不影响显示
        }
    }

    /** @returns 文件数 to 总字节数。 */
    fun stats(context: Context): Pair<Int, Long> {
        val dir = directory(context)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".txt") } ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    /** 清空缓存，返回删除的文件数。 */
    fun clear(context: Context): Int {
        val dir = directory(context)
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (file.isFile && file.delete()) removed += 1
        }
        return removed
    }
}
