package com.dsh.remote.data

import android.content.Context
import com.github.luben.zstd.Zstd
import java.io.File
import java.io.FileOutputStream

/** 清理失效会话缓存的结果。 */
data class ClearedSessionCaches(
    val sessions: Int,
    val bytes: Long,
)

/**
 * 会话缓存：应用内部存储 <filesDir>/tmp/sessions/，结构与桌面端
 * C:\\Users\\<用户>\\.dsh\\sessions 一致：
 *   --A-Downloads-ctf--/session-<uuid>/session.v4.jsonl.zstd
 * 首次点进会话时从 DSH 下载原始会话文件；之后收到的新消息按 zstd 帧增量追加。
 */
object SessionStore {
    private const val DIR_PARENT = "tmp"
    private const val DIR_NAME = "sessions"
    const val FILE_NAME = "session.v4.jsonl.zstd"

    fun root(context: Context): File = File(File(context.filesDir, DIR_PARENT), DIR_NAME)

    /** 与桌面端一致：A:\\Downloads\\ctf -> --A-Downloads-ctf--；分隔符折叠为单个 '-'。 */
    fun workspaceDirName(path: String?): String {
        val raw = path?.trim().orEmpty()
        if (raw.isEmpty()) return "--ungrouped--"
        val slug = buildString {
            var lastDash = false
            for (ch in raw) {
                val dash = ch == ':' || ch == '\\' || ch == '/'
                if (dash) {
                    if (!lastDash && isNotEmpty()) append('-')
                    lastDash = true
                } else {
                    append(ch)
                    lastDash = false
                }
            }
        }.trim('-')
        if (slug.isEmpty()) return "--ungrouped--"
        return "--" + slug + "--"
    }

    fun sessionDir(context: Context, workspacePath: String?, sessionId: String): File {
        val safeId = safeComponent(sessionId, "session")
        return File(File(root(context), workspaceDirName(workspacePath)), safeId)
    }

    fun cacheFile(context: Context, workspacePath: String?, sessionId: String): File =
        File(sessionDir(context, workspacePath, sessionId), FILE_NAME)

    /** 读取并解析完整缓存；文件缺失、损坏或解压失败返回 null。 */
    fun read(context: Context, workspacePath: String?, sessionId: String, limit: Int): ParsedSession? {
        return try {
            val file = cacheFile(context, workspacePath, sessionId)
            if (!file.isFile) return null
            SessionEvents.parseZstd(file.readBytes(), limit)
        } catch (e: Exception) {
            null
        }
    }

    /** 首次下载：原子写入原始会话文件（先写同目录 .tmp 再改名）。 */
    fun writeFile(context: Context, workspacePath: String?, sessionId: String, bytes: ByteArray): Boolean {
        return try {
            if (bytes.isEmpty()) return false
            val dir = sessionDir(context, workspacePath, sessionId)
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val target = File(dir, FILE_NAME)
            val temp = File(dir, FILE_NAME + ".tmp")
            FileOutputStream(temp).use { it.write(bytes) }
            if (target.exists() && !target.delete()) return false
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 增量写入：把若干条 DSH 原始事件（JSON 文本）拼成 JSONL，压成一个独立 zstd 帧追加到文件尾。
     * 桌面端会话文件本身就是多个 zstd 帧拼接，追加后仍可正常解压。
     */
    fun appendEvents(context: Context, workspacePath: String?, sessionId: String, events: List<String>): Boolean {
        if (events.isEmpty()) return true
        return try {
            val file = cacheFile(context, workspacePath, sessionId)
            if (!file.isFile) return false
            val text = events.joinToString("\n", postfix = "\n")
            val compressed = Zstd.compress(text.toByteArray(Charsets.UTF_8))
            FileOutputStream(file, true).use { it.write(compressed) }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 统计缓存：会话数 + 全部缓存文件字节数。 */
    fun stats(context: Context): Pair<Int, Long> {
        val root = root(context)
        if (!root.isDirectory) return 0 to 0L
        var sessions = 0
        var bytes = 0L
        for (workspaceDir in root.listFiles().orEmpty()) {
            if (!workspaceDir.isDirectory) continue
            for (sessionDir in workspaceDir.listFiles().orEmpty()) {
                if (!sessionDir.isDirectory) continue
                sessions += 1
                bytes += sizeOf(sessionDir)
            }
        }
        return sessions to bytes
    }

    /**
     * 删除服务端已不存在的会话缓存目录，并清掉因此变空的工作区目录。
     * @param existingIds 服务端当前全部会话 id（含归档/未分组）。
     */
    fun deleteOrphans(context: Context, existingIds: Set<String>): ClearedSessionCaches {
        val root = root(context)
        if (!root.isDirectory) return ClearedSessionCaches(0, 0L)
        var sessions = 0
        var bytes = 0L
        for (workspaceDir in root.listFiles().orEmpty()) {
            if (!workspaceDir.isDirectory) continue
            for (sessionDir in workspaceDir.listFiles().orEmpty()) {
                if (!sessionDir.isDirectory) continue
                if (existingIds.contains(sessionDir.name)) continue
                val size = sizeOf(sessionDir)
                if (sessionDir.deleteRecursively()) {
                    sessions += 1
                    bytes += size
                }
            }
            if (workspaceDir.listFiles().orEmpty().isEmpty()) workspaceDir.delete()
        }
        return ClearedSessionCaches(sessions, bytes)
    }

    private fun sizeOf(dir: File): Long {
        var total = 0L
        for (file in dir.listFiles().orEmpty()) {
            total += if (file.isDirectory) sizeOf(file) else file.length()
        }
        return total
    }

    private fun safeComponent(value: String, fallback: String): String {
        val cleaned = value.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") fallback else cleaned
    }
}
