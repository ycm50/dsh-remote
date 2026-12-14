package com.dsh.remote.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 会话，对应协议文档中的 Session。
 * 所有字段都带默认值，服务端缺字段时按默认值兜底，不抛异常。
 */
data class Session(
    val id: String = "",
    val title: String = "",
    val cwd: String = "",
    val updatedAt: Long = 0L,
    val running: Boolean = false,
    val blank: Boolean = false,
    val available: Boolean = true,
    val origin: String = "",
    val parentId: String? = null,
    val preset: String = "",
    val workspaceId: String? = null,
    val archived: Boolean = false,
) {
    val displayTitle: String
        get() = title.trim().ifBlank { "未命名会话" }

    val displayCwd: String
        get() = cwd.trim().ifBlank { "（未知目录）" }

    companion object {
        fun fromJson(json: JSONObject): Session = Session(
            id = json.optString("id"),
            title = json.optString("title"),
            cwd = json.optString("cwd"),
            updatedAt = json.optLong("updatedAt", 0L),
            running = json.optBoolean("running", false),
            blank = json.optBoolean("blank", false),
            available = json.optBoolean("available", true),
            origin = json.optString("origin"),
            parentId = json.optStringOrNull("parentId"),
            preset = json.optString("preset"),
            workspaceId = json.optStringOrNull("workspaceId"),
            archived = json.optBoolean("archived", false),
        )

        fun fromRoot(root: JSONObject?): List<Session> = fromArray(root?.optJSONArray("sessions"))

        fun fromArray(array: JSONArray?): List<Session> {
            if (array == null) return emptyList()
            val result = ArrayList<Session>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                result.add(fromJson(item))
            }
            return result
        }
    }
}

/**
 * 工作区，对应 GET /api/workspaces 返回的一项。
 * sessionIds 是服务端给的归属顺序，仅用于兜底展示，分组以 Session.workspaceId 为准。
 */
data class Workspace(
    val id: String = "",
    val title: String = "",
    val path: String = "",
    val sessionIds: List<String> = emptyList(),
) {
    val displayTitle: String
        get() {
            val name = title.trim()
            if (name.isNotEmpty()) return name
            val dir = path.trim()
            if (dir.isNotEmpty()) return dir
            return "工作区"
        }

    companion object {
        fun fromJson(json: JSONObject): Workspace = Workspace(
            id = json.optString("id"),
            title = json.optString("title"),
            path = json.optString("path"),
            sessionIds = stringList(json.optJSONArray("sessionIds")),
        )

        fun fromRoot(root: JSONObject?): List<Workspace> = fromArray(root?.optJSONArray("workspaces"))

        fun fromArray(array: JSONArray?): List<Workspace> {
            if (array == null) return emptyList()
            val result = ArrayList<Workspace>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                result.add(fromJson(item))
            }
            return result
        }

        private fun stringList(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val result = ArrayList<String>(array.length())
            for (index in 0 until array.length()) {
                val value = array.optString(index, "")
                if (value.isNotEmpty()) result.add(value)
            }
            return result
        }
    }
}

/** 会话列表的分组：一个工作区（workspaceId 非空）或「未分组」（workspaceId 为 null）。 */
data class SessionGroup(
    val key: String,
    val title: String,
    val subtitle: String = "",
    val workspaceId: String? = null,
    val sessions: List<Session> = emptyList(),
)

/** Message.toolCalls 里的一项。 */
data class ToolCall(
    val id: String = "",
    val name: String = "",
    val title: String = "",
    val kind: String = "",
    val subtitle: String = "",
    val arguments: String = "",
) {
    /** 桌面端同款标题；Host 没给时退回工具名。 */
    val displayTitle: String
        get() = title.ifBlank { name.ifBlank { "tool" } }

    /** 这次调用干了什么（Host 给的 subtitle）；为空时由 ChatItems 用参数首行兜底。 */
    val displaySubtitle: String
        get() = subtitle.trim()

    companion object {
        fun fromArray(array: JSONArray?): List<ToolCall> {
            if (array == null) return emptyList()
            val result = ArrayList<ToolCall>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                result.add(
                    ToolCall(
                        id = item.optString("id"),
                        name = item.optString("name"),
                        title = item.optString("title"),
                        kind = item.optString("kind"),
                        subtitle = item.optString("subtitle"),
                        arguments = item.optString("arguments"),
                    )
                )
            }
            return result
        }
    }
}

/**
 * Message.images 里的一项：用户消息中的图片附件引用（不含像素数据）。
 * 像素要按 id 再去 POST /api/sessions/{id}/image 取回，见 Api.image。
 */
data class MessageImage(
    val id: String = "",
    val mediaType: String = "image/png",
    val bytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val name: String = "",
) {
    /** 请求 /image 时不能把空 mediaType 发过去，服务端按 image/png 兜底。 */
    val requestMediaType: String
        get() = mediaType.trim().ifBlank { "image/png" }

    companion object {
        fun fromArray(array: JSONArray?): List<MessageImage> {
            if (array == null) return emptyList()
            val result = ArrayList<MessageImage>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isEmpty()) continue
                result.add(
                    MessageImage(
                        id = id,
                        mediaType = item.optString("mediaType").ifBlank { "image/png" },
                        bytes = item.optLong("bytes", 0L),
                        width = item.optInt("width", 0),
                        height = item.optInt("height", 0),
                        name = item.optString("name"),
                    )
                )
            }
            return result
        }
    }
}

/**
 * 一条会话消息，对应协议文档中的 Message。
 * local=true 表示尚未被服务端确认的本地乐观回显；turn=0 表示未知轮次。
 */
data class Message(
    val id: String = "",
    val seq: Long = 0L,
    val role: String = "assistant",
    val text: String = "",
    val reasoning: String = "",
    val time: Long = 0L,
    val synthetic: Boolean = false,
    val toolCalls: List<ToolCall> = emptyList(),
    val images: List<MessageImage> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolTitle: String? = null,
    val isError: Boolean = false,
    val interrupted: Boolean = false,
    val turn: Int = 0,
    val local: Boolean = false,
) {
    /** 列表唯一键：优先用服务端 id，缺失时退化为 seq。 */
    val key: String
        get() = if (id.isNotEmpty()) id else "seq-" + seq.toString()

    val isAssistant: Boolean
        get() = role == "assistant"

    companion object {
        fun fromJson(json: JSONObject): Message = Message(
            id = json.optString("id"),
            seq = json.optLong("seq", 0L),
            role = json.optString("role").ifBlank { "assistant" },
            text = json.optString("text"),
            reasoning = json.optString("reasoning"),
            time = json.optLong("time", 0L),
            synthetic = json.optBoolean("synthetic", false),
            toolCalls = ToolCall.fromArray(json.optJSONArray("toolCalls")),
            images = MessageImage.fromArray(json.optJSONArray("images")),
            toolCallId = json.optStringOrNull("toolCallId"),
            toolName = json.optStringOrNull("toolName"),
            toolTitle = json.optStringOrNull("toolTitle"),
            isError = json.optBoolean("isError", false),
            interrupted = json.optBoolean("interrupted", false),
            turn = json.optInt("turn", 0),
        )

        /** 本地乐观回显，收到服务端持久消息后按文本匹配移除。 */
        fun localEcho(text: String): Message = Message(
            id = "local-" + System.nanoTime().toString(),
            seq = 0L,
            role = "user",
            text = text,
            time = System.currentTimeMillis(),
            local = true,
        )
    }
}

/** GET /api/sessions/{id}/messages 的返回。 */
data class MessagesPage(
    val messages: List<Message> = emptyList(),
    val hasMore: Boolean = false,
    val cursor: Long = 0L,
)

/**
 * 交付文件，对应 GET /api/sessions/{id}/deliverables 返回 files 的一项。
 * path 是服务端主机上的绝对路径，也是 GET /file?path=… 的参数，同时作为列表唯一键。
 */
data class DeliverableFile(
    val path: String = "",
    val name: String = "",
    val description: String = "",
    val turn: Int = 0,
    val size: Long = 0L,
    val exists: Boolean = true,
    val mediaType: String = "",
) {
    /** 展示文件名：优先服务端 name，缺失时从 path 推断。 */
    val displayName: String
        get() {
            val trimmed = name.trim()
            if (trimmed.isNotEmpty()) return trimmed
            val fromPath = path.trim().substringAfterLast('/').substringAfterLast('\\')
            return fromPath.ifBlank { "交付文件" }
        }

    /** 徽标文字：扩展名大写，最多 4 个字；无扩展名或过长时给 FILE。 */
    val badge: String
        get() {
            val dot = displayName.lastIndexOf('.')
            if (dot < 0 || dot == displayName.length - 1) return "FILE"
            val extension = displayName.substring(dot + 1).uppercase(Locale.US)
            return if (extension.length <= 4) extension else "FILE"
        }

    val sizeLabel: String
        get() = when {
            size <= 0L -> "大小未知"
            size < 1024L -> size.toString() + " B"
            size < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", size / 1024.0)
            size < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", size / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.1f GB", size / (1024.0 * 1024.0 * 1024.0))
        }

    val turnLabel: String
        get() = if (turn > 0) "第 " + turn.toString() + " 轮" else "轮次未知"

    /** 卡片副标题：description 优先，没有就用「大小 · 第 N 轮」。 */
    val subtitle: String
        get() = description.trim().ifBlank { sizeLabel + " · " + turnLabel }

    /** 列表唯一键：path 唯一，缺失时退化。 */
    val key: String
        get() = if (path.isNotEmpty()) path else name + "#" + turn.toString()

    companion object {
        fun fromJson(json: JSONObject): DeliverableFile = DeliverableFile(
            path = json.optString("path"),
            name = json.optString("name"),
            description = json.optString("description"),
            turn = json.optInt("turn", 0),
            size = json.optLong("size", 0L),
            exists = json.optBoolean("exists", true),
            mediaType = json.optString("mediaType"),
        )

        fun fromArray(array: JSONArray?): List<DeliverableFile> {
            if (array == null) return emptyList()
            val result = ArrayList<DeliverableFile>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val file = fromJson(item)
                if (file.path.isEmpty()) continue
                result.add(file)
            }
            return result
        }
    }
}

/** 待发送附件的种类：图片走 prompt 的 image part，其余按文件落盘。 */
enum class AttachmentKind { IMAGE, FILE }

/**
 * 已读入内存、尚未发送的附件。
 * base64 为不带换行的标准 base64，序列化时直接作为 JSON 字符串字段，无需二次转义。
 */
data class PendingAttachment(
    val name: String,
    val mediaType: String,
    val base64: String,
    val kind: AttachmentKind,
    val sizeBytes: Long,
    val id: String = "att-" + System.nanoTime().toString(),
) {
    val displayName: String
        get() = (if (kind == AttachmentKind.IMAGE) "图片 · " else "文件 · ") + name

    val displaySize: String
        get() = when {
            sizeBytes < 1024L -> sizeBytes.toString() + " B"
            sizeBytes < 1024L * 1024L -> (sizeBytes / 1024L).toString() + " KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
        }
}

/** 读可空字符串字段：缺失或 JSON null 都返回 null。 */
internal fun JSONObject.optStringOrNull(name: String): String? {
    if (!has(name) || isNull(name)) return null
    val value = optString(name, "")
    return value.ifEmpty { null }
}
