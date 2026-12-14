package com.dsh.remote.ui

import com.dsh.remote.data.Message
import com.dsh.remote.data.ToolCall

/** 一条工具调用 + 按 toolCallId 配对到的输出消息。 */
internal data class ToolRun(
    val call: ToolCall,
    val result: Message?,
)

/** 聊天流中的一个渲染单元。 */
internal sealed interface ChatItem {
    val key: String

    /** 轮次分隔：第 N 轮 + 用时（进行中的轮次 ongoing=true）。 */
    data class TurnHeader(
        override val key: String,
        val turn: Int,
        val durationMs: Long,
        val ongoing: Boolean,
    ) : ChatItem

    data class UserMessageItem(
        override val key: String,
        val message: Message,
    ) : ChatItem

    data class AssistantMessageItem(
        override val key: String,
        val message: Message,
    ) : ChatItem

    /**
     * 一组连续同类工具调用（一条 assistant 消息内按顺序切分）。
     * label 是组头（如「运行命令」），runs.size > 1 时显示为「运行命令 ×3」。
     */
    data class ToolGroupItem(
        override val key: String,
        val kind: String,
        val label: String,
        val runs: List<ToolRun>,
    ) : ChatItem

    data class NoticeItem(
        override val key: String,
        val message: Message,
    ) : ChatItem

    /** 没有配对到调用方的 tool 消息，单独折叠展示。 */
    data class ToolOutputItem(
        override val key: String,
        val message: Message,
    ) : ChatItem
}

/**
 * 把消息列表整理成渲染项：
 * - turn 变化且 turn>0 时插入轮次分隔；
 * - assistant 消息的 toolCalls 与后续 role=tool 且 toolCallId 相同的消息配对，配对的 tool 消息不再单独出现。
 */
internal fun buildChatItems(
    messages: List<Message>,
    sessionRunning: Boolean,
): List<ChatItem> {
    if (messages.isEmpty()) return emptyList()

    val turnFirst = HashMap<Int, Long>()
    val turnLast = HashMap<Int, Long>()
    var maxTurn = 0
    for (message in messages) {
        val turn = message.turn
        if (turn <= 0) continue
        if (turn > maxTurn) maxTurn = turn
        val time = message.time
        if (time <= 0L) continue
        val first = turnFirst[turn]
        if (first == null || time < first) turnFirst[turn] = time
        val last = turnLast[turn]
        if (last == null || time > last) turnLast[turn] = time
    }

    val toolResults = HashMap<String, Message>()
    for (message in messages) {
        if (message.role != "tool") continue
        val callId = message.toolCallId
        if (callId != null && !toolResults.containsKey(callId)) toolResults[callId] = message
    }

    val result = ArrayList<ChatItem>(messages.size + 8)
    val pairedToolKeys = HashSet<String>()
    var lastTurn = -1
    for (message in messages) {
        val turn = message.turn
        if (turn > 0 && turn != lastTurn) {
            val first = turnFirst[turn] ?: 0L
            val last = turnLast[turn] ?: 0L
            val duration = if (first > 0L && last >= first) last - first else 0L
            val ongoing = sessionRunning && turn == maxTurn
            result.add(
                ChatItem.TurnHeader(
                    key = "turn-" + turn.toString(),
                    turn = turn,
                    durationMs = duration,
                    ongoing = ongoing,
                )
            )
            lastTurn = turn
        }
        when (message.role) {
            "user" -> result.add(ChatItem.UserMessageItem(message.key, message))
            "notice" -> result.add(ChatItem.NoticeItem(message.key, message))
            "tool" -> {
                if (!pairedToolKeys.contains(message.key)) {
                    result.add(ChatItem.ToolOutputItem(message.key, message))
                }
            }
            else -> {
                val runs = ArrayList<ToolRun>(message.toolCalls.size)
                for (call in message.toolCalls) {
                    val paired = toolResults[call.id]
                    if (paired != null) pairedToolKeys.add(paired.key)
                    runs.add(ToolRun(call, paired))
                }
                // 正文（含思考）单独一项；没有正文也没有中止标记时不占位。
                if (message.text.isNotBlank() || message.reasoning.isNotBlank() || message.interrupted) {
                    result.add(ChatItem.AssistantMessageItem(message.key, message))
                }
                // 工具调用按「连续同 kind」切组，顺序与原始 toolCalls 一致。
                var start = 0
                var groupIndex = 0
                while (start < runs.size) {
                    val kind = runs[start].call.kind.ifBlank { "tool" }
                    var end = start + 1
                    while (end < runs.size && runs[end].call.kind.ifBlank { "tool" } == kind) {
                        end += 1
                    }
                    val slice = ArrayList(runs.subList(start, end))
                    result.add(
                        ChatItem.ToolGroupItem(
                            key = message.key + "-tg" + groupIndex.toString(),
                            kind = kind,
                            label = toolGroupLabel(kind, slice),
                            runs = slice,
                        )
                    )
                    groupIndex += 1
                    start = end
                }
            }
        }
    }
    return result
}

/** 组头文案：优先按 kind 取桌面端同名小标题；老服务端不给 kind 时退回第一条的标题。 */
internal fun toolGroupLabel(kind: String, runs: List<ToolRun>): String {
    if (kind == "tool" && runs.all { it.call.kind.isBlank() }) {
        val title = runs.firstOrNull()?.call?.displayTitle.orEmpty()
        if (title.isNotEmpty()) return title
    }
    return when (kind) {
        "command" -> "运行命令"
        "web" -> "网络搜索"
        "read" -> "读取文件"
        "edit" -> "编辑文件"
        "search" -> "搜索文件"
        "todo" -> "更新任务"
        "agent" -> "派生智能体"
        "file" -> "展示文件"
        else -> "工具调用"
    }
}

/** 工具参数预览：取第一行压成单行并截断。 */
internal fun previewArguments(arguments: String, maxLength: Int = 90): String {
    if (arguments.isBlank()) return ""
    val firstLine = arguments.trim().lineSequence().firstOrNull() ?: ""
    val compact = firstLine.replace("\n", " ").trim()
    if (compact.length <= maxLength) return compact
    return compact.substring(0, maxLength) + "…"
}

/** 工具输出截断到 maxLength 字，并标注原始长度。 */
internal fun clipText(text: String, maxLength: Int = 3000): String {
    if (text.length <= maxLength) return text
    return text.substring(0, maxLength) + "\n…（已截断，共 " + text.length.toString() + " 字）"
}
