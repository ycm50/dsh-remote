package com.dsh.remote.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** 极简 markdown 的一个块。只覆盖 **粗体**、`代码`、## 标题、- 列表、``` 代码块。 */
internal sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock

    data class Heading(val level: Int, val text: String) : MdBlock

    data class Bullet(val indent: Int, val text: String) : MdBlock

    data class Code(val language: String, val code: String) : MdBlock

    data class Table(val rows: List<List<String>>) : MdBlock

    data object Rule : MdBlock
}

/** 按行切块；遇到无法识别的语法原样保留为段落。 */
internal fun parseMarkdown(source: String): List<MdBlock> {
    val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split("\n")
    val blocks = ArrayList<MdBlock>()
    val paragraph = StringBuilder()

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paragraph.toString().trimEnd()))
            paragraph.setLength(0)
        }
    }

    var index = 0
    while (index < lines.size) {
        val raw = lines[index]
        val trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val language = trimmed.removePrefix("```").trim()
            val code = StringBuilder()
            index += 1
            while (index < lines.size && !lines[index].trim().startsWith("```")) {
                if (code.isNotEmpty()) code.append('\n')
                code.append(lines[index])
                index += 1
            }
            if (index < lines.size) index += 1
            blocks.add(MdBlock.Code(language, code.toString()))
            continue
        }
        if (trimmed.isEmpty()) {
            flushParagraph()
            index += 1
            continue
        }
        if (trimmed.startsWith("#")) {
            var level = 0
            while (level < trimmed.length && level < 6 && trimmed[level] == '#') level += 1
            val isHeading = level in 1..6 && trimmed.length > level + 1 && trimmed[level] == ' '
            if (isHeading) {
                flushParagraph()
                blocks.add(MdBlock.Heading(level, trimmed.substring(level + 1).trim()))
                index += 1
                continue
            }
        }
        if (isRule(trimmed)) {
            flushParagraph()
            blocks.add(MdBlock.Rule)
            index += 1
            continue
        }
        if (trimmed.startsWith("|")) {
            flushParagraph()
            val rows = ArrayList<List<String>>()
            while (index < lines.size && lines[index].trim().startsWith("|")) {
                val cells = splitTableRow(lines[index])
                if (cells.isNotEmpty() && !isTableSeparator(cells)) rows.add(cells)
                index += 1
            }
            if (rows.isNotEmpty()) blocks.add(MdBlock.Table(rows))
            continue
        }
        if (isBulletLine(trimmed)) {
            flushParagraph()
            val indent = (raw.length - raw.trimStart().length) / 2
            blocks.add(MdBlock.Bullet(indent, stripBullet(trimmed)))
            index += 1
            continue
        }
        if (trimmed.startsWith(">")) {
            flushParagraph()
            blocks.add(MdBlock.Paragraph("▏ " + trimmed.removePrefix(">").trim()))
            index += 1
            continue
        }
        if (paragraph.isNotEmpty()) paragraph.append('\n')
        paragraph.append(trimmed)
        index += 1
    }
    flushParagraph()
    return blocks
}

private fun isBulletLine(line: String): Boolean {
    if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")) return true
    var digits = 0
    while (digits < line.length && line[digits] in '0'..'9') digits += 1
    return digits > 0 && digits + 1 < line.length && line[digits] == '.' && line[digits + 1] == ' '
}

private fun splitTableRow(line: String): List<String> {
    var text = line.trim()
    if (text.startsWith("|")) text = text.substring(1)
    if (text.endsWith("|")) text = text.dropLast(1)
    return text.split("|").map { it.trim() }
}

private fun isTableSeparator(cells: List<String>): Boolean =
    cells.isNotEmpty() && cells.all { cell -> cell.isNotEmpty() && cell.all { it == '-' || it == ':' } }

private fun isRule(line: String): Boolean {
    if (line.length < 3) return false
    if (line.all { it == '-' } || line.all { it == '*' } || line.all { it == '_' }) return true
    return false
}

private fun stripBullet(line: String): String {
    for (marker in listOf("- ", "* ", "+ ")) {
        if (line.startsWith(marker)) return line.drop(marker.length).trim()
    }
    var digits = 0
    while (digits < line.length && line[digits] in '0'..'9') digits += 1
    if (digits > 0 && digits + 1 < line.length && line[digits] == '.' && line[digits + 1] == ' ') {
        return line.drop(digits + 2).trim()
    }
    return line
}

/** 行内格式：**粗体**、*斜体*、`代码`、[文本](链接)，其余原样输出。 */
private fun buildInline(text: String, codeBackground: Color, codeColor: Color): AnnotatedString =
    buildAnnotatedString {
        var index = 0
        while (index < text.length) {
            if (text[index] == '[') {
                val close = text.indexOf(']', index + 1)
                val open = if (close > 0) text.indexOf('(', close + 1) else -1
                val end = if (open > 0) text.indexOf(')', open + 1) else -1
                if (close > index + 1 && open == close + 1 && end > open + 1) {
                    withStyle(SpanStyle(color = codeColor, textDecoration = TextDecoration.Underline)) {
                        append(text.substring(index + 1, close))
                    }
                    index = end + 1
                    continue
                }
            }
            if (text[index] == '*' && !text.startsWith("**", index)) {
                val end = text.indexOf('*', index + 1)
                if (end > index + 1 && !text.startsWith("**", end)) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(index + 1, end))
                    }
                    index = end + 1
                    continue
                }
            }
            if (text.startsWith("**", index)) {
                val end = text.indexOf("**", index + 2)
                if (end > index + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(text.substring(index + 2, end))
                    }
                    index = end + 2
                    continue
                }
            }
            if (text[index] == '`') {
                val end = text.indexOf("`", index + 1)
                if (end > index + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBackground,
                            color = codeColor,
                        )
                    ) {
                        append(text.substring(index + 1, end))
                    }
                    index = end + 1
                    continue
                }
            }
            append(text.substring(index, index + 1))
            index += 1
        }
    }

/** 助手消息正文的轻量 markdown 渲染。 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    if (markdown.isBlank()) return
    val blocks = remember(markdown) { parseMarkdown(markdown) }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainer
    val codeColor = MaterialTheme.colorScheme.onSurface
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            when (block) {
                is MdBlock.Paragraph -> Text(
                    text = buildInline(block.text, codeBackground, codeColor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = color,
                )

                is MdBlock.Heading -> Text(
                    text = buildInline(block.text, codeBackground, codeColor),
                    style = if (block.level <= 2) {
                        MaterialTheme.typography.titleMedium
                    } else {
                        MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = color,
                )

                is MdBlock.Bullet -> Row(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width((8 + block.indent * 12).dp))
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = buildInline(block.text, codeBackground, codeColor),
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                    )
                }

                is MdBlock.Code -> CodeBlockView(block)

                is MdBlock.Table -> MarkdownTableView(block.rows, codeBackground, codeColor)

                is MdBlock.Rule -> androidx.compose.material3.HorizontalDivider(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** 渲染 markdown 表格：首行表头加粗、按列宽比例分配、行间细分隔线。 */
@Composable
private fun MarkdownTableView(rows: List<List<String>>, codeBackground: Color, codeColor: Color) {
    if (rows.isEmpty()) return
    val columns = rows.maxOf { it.size }.coerceAtLeast(1)
    val weights = remember(rows) {
        (0 until columns).map { column ->
            rows.maxOf { row -> row.getOrElse(column) { "" }.length }.coerceIn(4, 28).toFloat()
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            rows.forEachIndexed { rowIndex, row ->
                if (rowIndex > 0) {
                    androidx.compose.material3.HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                Row(Modifier.fillMaxWidth()) {
                    for (column in 0 until columns) {
                        Text(
                            text = buildInline(row.getOrElse(column) { "" }, codeBackground, codeColor),
                            modifier = Modifier
                                .weight(weights[column])
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (rowIndex == 0) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonospaceBlock(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun CodeBlockView(block: MdBlock.Code) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (block.language.isNotBlank()) {
                Text(
                    text = block.language,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = block.code.trimEnd(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}