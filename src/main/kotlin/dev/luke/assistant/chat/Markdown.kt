package dev.luke.assistant

import org.intellij.markdown.MarkdownElementTypes as Block
import org.intellij.markdown.MarkdownTokenTypes as Token
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes as GFM
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as GFMToken
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false,
                val code: Boolean = false, val link: String? = null)

sealed interface ReplyBlock {
    data class Prose(val spans: List<Span>, val heading: Int, val quote: Boolean, val marker: String, val depth: Int) : ReplyBlock
    data class Code(val language: String, val text: String) : ReplyBlock
    data class TableRow(val cells: List<List<Span>>, val header: Boolean) : ReplyBlock
    data object Divider : ReplyBlock
}

// SDK 262 can fold a table into the preceding paragraph if the clipboard had no blank line.
private val adjacentTable = Regex("""\n(?=\|[^\n]+\|[ \t]*\n\|(?=[ \t:]*-)[ \t:|-]+\|[ \t]*(?:\n|$))""")

fun parseReply(body: String, streaming: Boolean = false,
               onTable: ((Int, Int, List<ReplyBlock.TableRow>) -> Unit)? = null): List<ReplyBlock> {
    val source: CharSequence = body.replace("\r\n", "\n")
    val hasPipeRows = "\n|" in source
    val parser = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
    val tree = parser.buildMarkdownTreeFromString(source)
    val blocks = mutableListOf<ReplyBlock>()
    fun ASTNode.raw() = source.substring(startOffset, endOffset)

    fun spansOf(node: ASTNode, bold: Boolean): List<Span> {
        val spans = mutableListOf<Span>()
        fun inline(n: ASTNode, style: Span) {
            when (n.type) {
                Block.STRONG, Block.EMPH -> {
                    val nested = if (n.type == Block.STRONG) style.copy(bold = true) else style.copy(italic = true)
                    n.children.filterNot { it.type == Token.EMPH }.forEach { inline(it, nested) }
                }
                Block.CODE_SPAN -> {
                    val text = source.substring(n.children.first().endOffset, n.children.last().startOffset)
                    spans += style.copy(text = text, code = true)
                }
                Block.INLINE_LINK -> {
                    val url = n.children.find { it.type == Block.LINK_DESTINATION }?.raw()
                    n.children.find { it.type == Block.LINK_TEXT }?.children?.drop(1)?.dropLast(1)
                        ?.forEach { inline(it, style.copy(link = url)) }
                }
                Token.BLOCK_QUOTE, Token.HARD_LINE_BREAK -> Unit
                else -> {
                    val text = n.raw()
                    if (text.isEmpty() || spans.isEmpty() && text.isBlank()) return
                    spans += style.copy(text = text)
                }
            }
        }
        var style = Span("", bold = bold)
        val unfinished = streaming && node.endOffset == source.length
        for (child in node.children) {
            // Until a closing delimiter arrives, the parser emits individual punctuation tokens.
            if (unfinished && child.type == Token.BACKTICK) style = style.copy(code = true)
            else if (unfinished && child.type == Token.EMPH && !style.code) style = style.copy(bold = true)
            else inline(child, style)
        }
        if (node.type == GFMToken.CELL && spans.lastOrNull()?.text?.isBlank() == true) spans.removeLast()
        // Markdown tokenizes the colon and hash of plain file references separately.
        if (spans.size < 2 || spans.none { ':' in it.text || '#' in it.text || it.link != null }) return spans
        return buildList {
            var i = 0
            while (i < spans.size) {
                val start = i
                val style = spans[i++]
                while (!style.code && i < spans.size && spans[i].copy(text = style.text) == style) i++
                add(if (i == start + 1) style else style.copy(text = spans.subList(start, i).joinToString("") { it.text }))
            }
        }
    }

    fun prose(node: ASTNode, heading: Int, quote: Boolean, marker: String, depth: Int) {
        // A pipe-led header is plain text until its separator arrives. Keep it out of the stream for that line.
        if (streaming && node.type == Block.PARAGRAPH && node.endOffset == source.length) {
            val lines = node.raw().trimStart()
            if (lines.startsWith('|') && lines.substringAfter('\n', "").all { it in "| -:" }) return
        }
        val spans = spansOf(node, heading > 0)
        if (spans.isNotEmpty()) blocks += ReplyBlock.Prose(spans, heading, quote, marker, depth)
    }

    fun visit(n: ASTNode, quote: Boolean = false, marker: String = "", depth: Int = 0) {
        when (n.type) {
            GFM.TABLE -> {
                val first = blocks.size
                val header = n.children.first { it.type == GFM.HEADER }
                val columns = header.children.count { it.type == GFMToken.CELL }
                for (row in n.children) {
                    if (row.type != GFM.HEADER && row.type != GFM.ROW) continue
                    val cells = row.children.filter { it.type == GFMToken.CELL }
                    val values = List(maxOf(columns, cells.size)) { i ->
                        cells.getOrNull(i)?.let { spansOf(it, row == header) }.orEmpty()
                    }
                    if (values.isNotEmpty()) blocks += ReplyBlock.TableRow(values, row == header)
                }
                onTable?.invoke(n.startOffset, n.endOffset, blocks.subList(first, blocks.size).filterIsInstance<ReplyBlock.TableRow>())
            }
            Block.CODE_FENCE -> {
                val lang = n.children.find { it.type == Token.FENCE_LANG }?.raw()?.trim()?.substringBefore(' ').orEmpty()
                val start = n.children.firstOrNull { it.type == Token.EOL }?.endOffset ?: return
                val end = n.children.last().takeIf { it.type == Token.CODE_FENCE_END }?.startOffset ?: n.endOffset
                var code = source.substring(start, end)
                if (streaming && n.endOffset == source.length && code.substringAfterLast('\n') in setOf("`", "``", "~", "~~"))
                    code = code.substringBeforeLast('\n', "")
                blocks += ReplyBlock.Code(lang.take(36), code.removeSuffix("\n"))
            }
            Block.CODE_BLOCK -> blocks += ReplyBlock.Code("", n.raw().trimIndent())
            Token.HORIZONTAL_RULE -> blocks += ReplyBlock.Divider
            Block.PARAGRAPH -> {
                var from = n.startOffset
                if (hasPipeRows && n.parent === tree) {
                    for (separator in adjacentTable.findAll(n.raw())) {
                        val end = n.startOffset + separator.range.first
                        visit(parser.buildMarkdownTreeFromString(source.subSequence(from, end), from))
                        from = end + 1
                    }
                }
                if (from == n.startOffset) prose(n, 0, quote, marker, depth)
                else visit(parser.buildMarkdownTreeFromString(source.subSequence(from, n.endOffset), from))
            }
            Block.ATX_1, Block.ATX_2, Block.ATX_3, Block.ATX_4, Block.ATX_5, Block.ATX_6,
            Block.SETEXT_1, Block.SETEXT_2 -> {
                val content = n.children.find { it.type == Token.ATX_CONTENT || it.type == Token.SETEXT_CONTENT } ?: return
                val large = n.type == Block.ATX_1 || n.type == Block.SETEXT_1
                prose(content, if (large) 1 else 2, quote, marker, depth)
            }
            Block.LIST_ITEM -> {
                val number = n.children.firstOrNull { it.type == Token.LIST_NUMBER }?.raw()?.trim()
                var label = number ?: "•"
                for (child in n.children) {
                    visit(child, quote, label, depth + 1)
                    if (child.type == Block.PARAGRAPH) label = ""
                }
            }
            Block.MARKDOWN_FILE, Block.BLOCK_QUOTE, Block.ORDERED_LIST, Block.UNORDERED_LIST ->
                n.children.forEach { visit(it, quote || n.type == Block.BLOCK_QUOTE, marker, depth) }
            GFM.BLOCK_MATH, GFM.ALERT, Block.HTML_BLOCK, Block.LINK_DEFINITION -> blocks += ReplyBlock.Prose(listOf(Span(n.raw())), 0, quote, marker, depth)
        }
    }
    visit(tree)
    return blocks
}
