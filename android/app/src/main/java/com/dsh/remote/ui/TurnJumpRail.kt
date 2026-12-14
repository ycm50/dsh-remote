package com.dsh.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * 计算轮数跳转目标。
 * offset = 1 表示第一轮；offset = -k（k>=1）表示从 currentTurn 往回第 k 轮，最多回到第一轮。
 * turns 必须按轮次升序排列。
 */
internal fun turnJumpTarget(turns: List<Int>, currentTurn: Int?, offset: Int): Int? {
    if (turns.isEmpty()) return null
    // 1 表示第一轮（轮次编号从 1 开始；更早的轮次可能还没加载，由聊天页按需补历史）
    if (offset == 1) return 1
    if (offset >= 0) return null
    val anchor = currentTurn ?: turns.last()
    // -1 上一轮、-2 上轮的上轮…；最多回到第一轮
    return (anchor + offset).coerceAtLeast(1)
}

/** 滚动位置对应的当前轮次：取视口第一条可见项所在（或之前最近的）轮次分隔；找不到时回退到第一轮。 */
internal fun currentTurnAt(firstVisibleIndex: Int, items: List<ChatItem>): Int? {
    if (items.isEmpty()) return null
    var index = firstVisibleIndex.coerceIn(0, items.lastIndex)
    while (index >= 0) {
        val item = items[index]
        if (item is ChatItem.TurnHeader) return item.turn
        index -= 1
    }
    return items.firstNotNullOfOrNull { (it as? ChatItem.TurnHeader)?.turn }
}

/** 精确匹配某一轮的分隔项索引；未加载该轮时返回 null。 */
internal fun exactTurnIndex(items: List<ChatItem>, turn: Int): Int? {
    val index = items.indexOfFirst { it is ChatItem.TurnHeader && it.turn == turn }
    return if (index >= 0) index else null
}

/** 找不到精确轮次时的退路：取该轮之后最近的分隔，否则取最后一个分隔。 */
internal fun nearestTurnIndex(items: List<ChatItem>, turn: Int): Int? {
    var after: Int? = null
    var last: Int? = null
    for ((index, item) in items.withIndex()) {
        val header = item as? ChatItem.TurnHeader ?: continue
        last = index
        if (header.turn >= turn) {
            after = index
            break
        }
    }
    return after ?: last
}

private fun offsetLabel(offset: Int): String = if (offset > 0) offset.toString() else offset.toString()

/**
 * 右侧「轮数滚轮」：
 * - 顶部的 1 = 第一轮；-1 = 上一轮；-2 = 上轮的上轮（滚轮可继续往后拖到 -3、-4…）
 * - 上下拖动滚轮选择偏移，松手跳转；点按滚轮直接按当前选中的偏移跳转
 * - 下方三个快捷按钮：1 / -1 / -2
 */
@Composable
internal fun TurnJumpRail(
    turns: List<Int>,
    currentTurn: Int?,
    onJump: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (turns.isEmpty()) return
    val offsets = remember(turns.size) {
        buildList {
            add(1)
            for (k in 1 until turns.size) add(-k)
        }
    }
    var selected by remember(turns.size) { mutableIntStateOf(0) }
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val stepPx = with(density) { 30.dp.toPx() }
    val latestTurn by rememberUpdatedState(currentTurn)
    val latestTurns by rememberUpdatedState(turns)
    val latestJump by rememberUpdatedState(onJump)

    Column(
        modifier = modifier
            .width(58.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
                RoundedCornerShape(18.dp),
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val turnNumber = currentTurn
        Text(
            text = if (turnNumber != null) "第" + turnNumber.toString() + "轮" else "轮次",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))

        // 滚轮本体：三行窗口（上一项 / 选中项 / 下一项），拖动改变选中项，松手跳转。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(turns.size) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        dragAccum = 0f
                        var moved = false
                        drag(down.id) { change ->
                            val dy = change.positionChange().y
                            dragAccum += dy
                            if (abs(dragAccum) >= stepPx) {
                                val steps = (dragAccum / stepPx).toInt()
                                dragAccum -= steps * stepPx
                                val next = (selected - steps).coerceIn(offsets.indices)
                                if (next != selected) {
                                    selected = next
                                    moved = true
                                }
                            }
                            change.consume()
                        }
                        val target = turnJumpTarget(latestTurns, latestTurn, offsets[selected.coerceIn(offsets.indices)])
                        if (target != null) latestJump(target)
                        if (moved) selected = 0
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val index = selected.coerceIn(offsets.indices)
            val previous = offsets.getOrNull(index - 1)
            val next = offsets.getOrNull(index + 1)
            Text(
                text = if (previous != null) offsetLabel(previous) else " ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1,
            )
            Text(
                text = offsetLabel(offsets[index]),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Text(
                text = if (next != null) offsetLabel(next) else " ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1,
            )
        }

        Spacer(Modifier.height(2.dp))
        QuickJumpButton(label = "1", hint = "首轮") {
            turnJumpTarget(turns, currentTurn, 1)?.let(onJump)
        }
        QuickJumpButton(label = "-1", hint = "上轮") {
            turnJumpTarget(turns, currentTurn, -1)?.let(onJump)
        }
        QuickJumpButton(label = "-2", hint = "上上轮") {
            turnJumpTarget(turns, currentTurn, -2)?.let(onJump)
        }
    }
}

@Composable
private fun QuickJumpButton(label: String, hint: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = onClick,
            modifier = Modifier.height(28.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}