package com.dsh.remote.data

import com.github.luben.zstd.ZstdInputStream
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** 一条缓存文件解析出的完整会话：可显示消息 + 已包含的最大事件序号。 */
data class ParsedSession(
    val messages: List<Message>,
    val lastSeq: Long,
)

/**
 * 把 DSH 原始会话日志（session.v4.jsonl / jsonl.zstd）映射成手机端 Message。
 * 规则与插件 lib/wire.js 的 messageFromEvent + tool title enrichment 保持一致，
 * 仅把动态 presentCall 标题退化为静态工具标题；在线 SSE 到达的消息仍用服务端增强结果。
 */
object SessionEvents {
    private const val TEXT_LIMIT_PLACEHOLDER = "…[已截断]"
    const val DEFAULT_TEXT_LIMIT = 8000

    private val TOOL_KINDS = mapOf(
        "run_code" to "command",
        "bash" to "command",
        "pwsh" to "command",
        "job_output" to "command",
        "job_kill" to "command",
        "web_search" to "web",
        "web_fetch" to "web",
        "read" to "read",
        "write" to "edit",
        "edit" to "edit",
        "str-replace-editor" to "edit",
        "grep" to "search",
        "glob" to "search",
        "todo_write" to "todo",
        "subagent" to "agent",
        "subagent_fork" to "agent",
        "send_message" to "agent",
        "present" to "file",
    )

    private val KIND_TITLES = mapOf(
        "command" to "运行命令",
        "web" to "网络搜索",
        "read" to "读取文件",
        "edit" to "编辑文件",
        "search" to "搜索文件",
        "todo" to "更新任务",
        "agent" to "派生智能体",
        "file" to "展示文件",
        "tool" to "工具调用",
    )

    private val TOOL_TITLES = mapOf(
        "run_code" to "运行代码",
        "bash" to "执行命令",
        "pwsh" to "执行命令",
        "read" to "读取文件",
        "write" to "写入文件",
        "edit" to "编辑文件",
        "str-replace-editor" to "编辑文件",
        "grep" to "搜索内容",
        "glob" to "查找文件",
        "web_search" to "搜索网页",
        "web_fetch" to "抓取网页",
        "todo_write" to "更新任务列表",
        "subagent" to "派生智能体",
        "subagent_fork" to "派生智能体",
        "send_message" to "发送消息",
        "present" to "展示文件",
        "job_output" to "读取后台任务",
        "job_kill" to "结束后台任务",
        "ask_user_question" to "询问用户",
        "schedule_create" to "创建定时任务",
        "skill" to "加载技能",
    )

    fun parseZstd(bytes: ByteArray, limit: Int = DEFAULT_TEXT_LIMIT): ParsedSession? {
        return try {
            val stream = ZstdInputStream(ByteArrayInputStream(bytes))
            stream.setContinuous(true)
            val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            parseJsonl(text, limit)
        } catch (e: Throwable) {
            null
        }
    }

    fun parseJsonl(text: String, limit: Int = DEFAULT_TEXT_LIMIT): ParsedSession {
        val events = ArrayList<JSONObject>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            try {
                val value = JSONObject(trimmed)
                if (value.optString("type") != "session") events.add(value)
            } catch (e: JSONException) {
                // 忽略不完整/损坏的行
            }
        }
        return ParsedSession(messagesFromEvents(events, limit), lastSeqOf(events))
    }

    fun lastSeqOf(events: Iterable<JSONObject>): Long {
        var max = 0L
        for (event in events) {
            if (!event.has("seq") || event.isNull("seq")) continue
            val seq = event.optLong("seq", 0L)
            if (seq > max) max = seq
        }
        return max
    }

    fun eventSeq(event: JSONObject): Long {
        if (!event.has("seq") || event.isNull("seq")) return 0L
        return event.optLong("seq", 0L)
    }

    fun messagesFromEvents(events: List<JSONObject>, limit: Int = DEFAULT_TEXT_LIMIT): List<Message> {
        val messages = ArrayList<Message>()
        for (event in events) {
            messageFromEvent(event, limit)?.let { messages.add(it) }
        }
        linkToolNames(messages)
        enrichToolTitles(messages)
        return messages
    }

    fun messageFromEvent(event: JSONObject, limit: Int = DEFAULT_TEXT_LIMIT): Message? {
        val seq = event.optLong("seq", 0L)
        val time = event.optLong("time", 0L)
        val data = event.optJSONObject("data") ?: JSONObject()
        val turn = data.optInt("turn", 0)
        return when (event.optString("type")) {
            "user/message" -> {
                val source = data.optJSONObject("source") ?: JSONObject()
                Message(
                    id = data.optString("id").ifEmpty { "user:$seq" },
                    seq = seq,
                    role = "user",
                    text = boundText(blocksText(data.optJSONArray("content")), limit),
                    reasoning = "",
                    time = time,
                    turn = turn,
                    synthetic = source.optString("kind") != "user",
                    toolCalls = emptyList(),
                    toolCallId = null,
                    toolName = null,
                    toolTitle = null,
                    images = images(data.optJSONArray("content")),
                    isError = false,
                    interrupted = false,
                )
            }

            "assistant/message" -> {
                val message = data.optJSONObject("message") ?: JSONObject()
                val content = message.optJSONArray("content")
                val text = boundText(blocksText(content), limit)
                val calls = toolCalls(content)
                if (text.isEmpty() && calls.isEmpty()) {
                    null
                } else {
                    Message(
                        id = message.optString("id").ifEmpty { "assistant:$seq" },
                        seq = seq,
                        role = "assistant",
                        text = text,
                        reasoning = boundText(reasoningText(content), limit),
                        time = time,
                        turn = turn,
                        synthetic = false,
                        toolCalls = calls,
                        toolCallId = null,
                        toolName = null,
                        toolTitle = null,
                        images = images(content),
                        isError = false,
                        interrupted = data.optBoolean("interrupted", false),
                    )
                }
            }

            "tool/result" -> {
                val message = data.optJSONObject("message") ?: JSONObject()
                val content = message.optJSONArray("content")
                Message(
                    id = message.optString("id").ifEmpty { "tool:$seq" },
                    seq = seq,
                    role = "tool",
                    text = boundText(blocksText(content), limit),
                    reasoning = "",
                    time = time,
                    turn = turn,
                    synthetic = false,
                    toolCalls = emptyList(),
                    toolCallId = message.optString("toolCallId").ifEmpty { null },
                    toolName = null,
                    toolTitle = null,
                    images = images(content),
                    isError = message.optBoolean("isError", false),
                    interrupted = false,
                )
            }

            "turn/end" -> {
                val reason = data.optJSONObject("reason") ?: JSONObject()
                if (reason.optString("kind") != "error") {
                    null
                } else {
                    val failure = reason.optJSONObject("error") ?: JSONObject()
                    val detail = failure.optString("message").ifEmpty { "未知错误" }
                    val code = failure.optString("code").let { if (it.isEmpty()) "" else " (" + it + ")" }
                    Message(
                        id = "turn-end:$seq",
                        seq = seq,
                        role = "notice",
                        text = boundText("本轮失败：" + detail + code, limit),
                        reasoning = "",
                        time = time,
                        turn = turn,
                        synthetic = false,
                        toolCalls = emptyList(),
                        toolCallId = null,
                        toolName = null,
                        toolTitle = null,
                        images = images(data.optJSONArray("content")),
                        isError = true,
                        interrupted = false,
                    )
                }
            }

            else -> null
        }
    }

    private fun boundText(text: String, limit: Int): String {
        if (text.length <= limit) return text
        return text.take(limit) + "\n" + TEXT_LIMIT_PLACEHOLDER
    }

    private fun blockText(block: JSONObject): String {
        return when (block.optString("type")) {
            "text" -> block.optString("text")
            "image" -> ""
            "file" -> "[文件]"
            else -> ""
        }
    }

    private fun blocksText(content: JSONArray?): String {
        if (content == null) return ""
        val parts = ArrayList<String>()
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            val text = blockText(block)
            if (text.isNotEmpty()) parts.add(text)
        }
        return parts.joinToString("\n")
    }

    private fun reasoningText(content: JSONArray?): String {
        if (content == null) return ""
        val parts = ArrayList<String>()
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            if (block.optString("type") == "reasoning" && block.opt("text") is String) {
                parts.add(block.optString("text"))
            }
        }
        return parts.joinToString("\n")
    }

    private fun images(content: JSONArray?): List<MessageImage> {
        if (content == null) return emptyList()
        val result = ArrayList<MessageImage>()
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            if (block.optString("type") != "image") continue
            val attachment = block.optJSONObject("attachment") ?: continue
            val id = attachment.optString("attachmentId")
            if (id.isEmpty()) continue
            result.add(
                MessageImage(
                    id = id,
                    mediaType = attachment.optString("mediaType").ifEmpty { "image/png" },
                    bytes = attachment.optLong("bytes", 0L),
                    width = attachment.optInt("width", 0),
                    height = attachment.optInt("height", 0),
                    name = if (attachment.opt("name") is String) attachment.optString("name") else "",
                )
            )
        }
        return result
    }

    private fun toolCalls(content: JSONArray?): List<ToolCall> {
        if (content == null) return emptyList()
        val result = ArrayList<ToolCall>()
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            if (block.optString("type") != "tool-call") continue
            result.add(
                ToolCall(
                    id = block.optString("id"),
                    name = block.optString("name"),
                    title = "",
                    kind = "",
                    subtitle = "",
                    arguments = argumentsText(block.opt("arguments")),
                )
            )
        }
        return result
    }

    private fun argumentsText(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "\"\""
        is String -> value
        else -> value.toString()
    }

    private fun linkToolNames(messages: MutableList<Message>) {
        val names = HashMap<String, String>()
        for (message in messages) {
            if (message.role == "assistant") {
                for (call in message.toolCalls) if (call.id.isNotEmpty()) names[call.id] = call.name
            }
        }
        for (index in messages.indices) {
            val message = messages[index]
            if (message.role != "tool" || !message.toolName.isNullOrEmpty()) continue
            val id = message.toolCallId
            val name = if (id != null) names[id] else null
            if (name != null) messages[index] = message.copy(toolName = name)
        }
    }

    private fun enrichToolTitles(messages: MutableList<Message>) {
        val titles = HashMap<String, String>()
        for (index in messages.indices) {
            val message = messages[index]
            if (message.role != "assistant" || message.toolCalls.isEmpty()) continue
            val calls = ArrayList<ToolCall>(message.toolCalls.size)
            for (call in message.toolCalls) {
                val kind = TOOL_KINDS[call.name] ?: "tool"
                val title = if (call.title.isNotEmpty()) call.title
                else (KIND_TITLES[kind] ?: TOOL_TITLES[call.name] ?: "")
                val subtitle = if (call.subtitle.isNotEmpty()) call.subtitle else toolSubtitle(call.name, call.arguments)
                if (call.id.isNotEmpty() && title.isNotEmpty()) titles[call.id] = title
                calls.add(call.copy(kind = kind, title = title, subtitle = subtitle))
            }
            messages[index] = message.copy(toolCalls = calls)
        }
        for (index in messages.indices) {
            val message = messages[index]
            if (message.role != "tool" || !message.toolTitle.isNullOrEmpty()) continue
            val id = message.toolCallId
            val title = if (id != null) titles[id] else null
            if (!title.isNullOrEmpty()) messages[index] = message.copy(toolTitle = title)
        }
    }

    private fun toolSubtitle(name: String, argumentsText: String): String {
        if (argumentsText.isEmpty()) return ""
        try {
            val args = JSONObject(argumentsText)
            fun pick(key: String): String {
                val value = args.opt(key)
                return if (value is String) value else ""
            }
            val keys = listOf("description", "command", "file_path", "path", "pattern", "url", "prompt", "query")
            for (key in keys) {
                val value = pick(key)
                if (value.isNotEmpty()) return value.lineSequence().firstOrNull().orEmpty().take(80)
            }
            val queries = args.optJSONArray("queries")
            if (queries != null && queries.length() > 0) {
                val joined = ArrayList<String>(queries.length())
                for (index in 0 until queries.length()) joined.add(queries.optString(index))
                return joined.joinToString(" / ").take(80)
            }
            if (name == "run_code") {
                val code = args.opt("code")
                if (code is String) return code.lineSequence().firstOrNull().orEmpty().take(80)
            }
        } catch (e: JSONException) {
            // 参数不是合法 JSON：没有 subtitle
        }
        return ""
    }
}
