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
        val tools: List<ToolRun>,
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
                result.add(ChatItem.AssistantMessageItem(message.key, message, runs))
            }
        }
    }
    return result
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
