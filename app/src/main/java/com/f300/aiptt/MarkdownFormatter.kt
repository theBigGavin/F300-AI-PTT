package com.f300.aiptt

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan

/**
 * R142: small, dependency-free Markdown subset for the unified assistant message bubble.
 *
 * Supported: paragraphs / hard line breaks, # ## ### headings, **bold** / __bold__, *italic* /
 * _italic_, `inline code`, fenced ``` code blocks, ~~strike~~, [label](url) links (styled, not
 * opened by the kiosk), - / * bullets, > quotes and --- horizontal rules. Raw HTML is never
 * interpreted and no external library is used.
 *
 * Parsing is pure Kotlin (JVM-testable); only [render] touches Android spans. [plainText] strips
 * the markup for TTS replay and accessibility descriptions.
 */
internal object MarkdownFormatter {
    enum class BlockKind { PARAGRAPH, HEADING1, HEADING2, HEADING3, BULLET, QUOTE, CODE, RULE }
    data class Block(val kind: BlockKind, val text: String)
    data class Inline(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val strike: Boolean = false,
        val link: Boolean = false,
    )

    private val heading = Regex("^(#{1,3})\\s+(.*?)\\s*#*\\s*$")
    private val bullet = Regex("^\\s*[-*+]\\s+(.*)$")
    private val quote = Regex("^\\s*>\\s?(.*)$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val ordered = Regex("^\\s*(\\d+)[.)]\\s+(.*)$")

    fun parseBlocks(markdown: String): List<Block> {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<Block>()
        val paragraph = StringBuilder()
        var code: StringBuilder? = null
        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(Block(BlockKind.PARAGRAPH, paragraph.toString()))
                paragraph.setLength(0)
            }
        }
        for (raw in lines) {
            val trimmed = raw.trim()
            if (code != null) {
                if (trimmed.startsWith("```")) {
                    blocks.add(Block(BlockKind.CODE, code.toString().trimEnd('\n')))
                    code = null
                } else {
                    code.append(raw).append('\n')
                }
                continue
            }
            if (trimmed.startsWith("```")) {
                flushParagraph()
                code = StringBuilder()
                continue
            }
            if (trimmed.isEmpty()) {
                flushParagraph()
                continue
            }
            val h = heading.matchEntire(trimmed)
            if (h != null) {
                flushParagraph()
                val kind = when (h.groupValues[1].length) { 1 -> BlockKind.HEADING1; 2 -> BlockKind.HEADING2; else -> BlockKind.HEADING3 }
                blocks.add(Block(kind, h.groupValues[2].trim()))
                continue
            }
            if (rule.matches(trimmed)) {
                flushParagraph()
                blocks.add(Block(BlockKind.RULE, ""))
                continue
            }
            val b = bullet.matchEntire(raw)
            if (b != null) {
                flushParagraph()
                blocks.add(Block(BlockKind.BULLET, b.groupValues[1].trim()))
                continue
            }
            val q = quote.matchEntire(raw)
            if (q != null) {
                flushParagraph()
                blocks.add(Block(BlockKind.QUOTE, q.groupValues[1].trim()))
                continue
            }
            val o = ordered.matchEntire(raw)
            if (o != null) {
                flushParagraph()
                // Keep the user's own "1." marker; only - / * bullets get a rendered bullet glyph.
                blocks.add(Block(BlockKind.PARAGRAPH, "${o.groupValues[1]}. ${o.groupValues[2].trim()}"))
                continue
            }
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(raw.trimEnd())
        }
        if (code != null) blocks.add(Block(BlockKind.CODE, code.toString().trimEnd('\n')))
        flushParagraph()
        return blocks
    }

    fun parseInline(text: String): List<Inline> {
        val out = ArrayList<Inline>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) { out.add(Inline(plain.toString())); plain.setLength(0) }
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                plain.append(text[i + 1]); i += 2; continue
            }
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush(); out.add(Inline(text.substring(i + 1, end), code = true)); i = end + 1; continue
                }
            }
            if (c == '[') {
                val close = text.indexOf(']', i + 1)
                if (close > i && close + 1 < text.length && text[close + 1] == '(') {
                    val end = text.indexOf(')', close + 2)
                    if (end > close + 1) {
                        flush(); out.add(Inline(text.substring(i + 1, close), link = true)); i = end + 1; continue
                    }
                }
            }
            val pair = when {
                text.startsWith("**", i) -> "**"
                text.startsWith("__", i) -> "__"
                text.startsWith("~~", i) -> "~~"
                c == '*' || c == '_' -> c.toString()
                else -> null
            }
            if (pair != null) {
                val single = pair.length == 1
                // A single * or _ only opens emphasis when followed by non-whitespace and only
                // closes before non-whitespace (CommonMark-style flanking). This keeps prose such
                // as "a * b" literal instead of pairing the * with a later **bold** marker.
                var end = -1
                if (!single) {
                    end = text.indexOf(pair, i + pair.length)
                } else {
                    val next = text.getOrNull(i + 1)
                    if (next != null && !next.isWhitespace()) {
                        var search = i + 1
                        while (search < text.length) {
                            val found = text.indexOf(pair, search)
                            if (found < 0) break
                            if (found > i + 1 && !text[found - 1].isWhitespace()) { end = found; break }
                            search = found + 1
                        }
                    }
                }
                if (end > i + pair.length) {
                    val inner = text.substring(i + pair.length, end)
                    if (inner.isNotEmpty()) {
                        flush()
                        val nested = parseInline(inner)
                        out.addAll(nested.map {
                            when (pair) {
                                "**", "__" -> it.copy(bold = true)
                                "~~" -> it.copy(strike = true)
                                else -> it.copy(italic = true)
                            }
                        })
                        i = end + pair.length; continue
                    }
                }
            }
            plain.append(c); i++
        }
        flush()
        return out
    }

    /** Markup-free text for TTS replay and accessibility. */
    fun plainText(markdown: String): String {
        val sb = StringBuilder()
        for (block in parseBlocks(markdown)) {
            if (sb.isNotEmpty()) sb.append('\n')
            when (block.kind) {
                BlockKind.BULLET -> { sb.append("• "); sb.append(parseInline(block.text).joinToString("") { it.text }) }
                BlockKind.CODE, BlockKind.RULE -> sb.append(block.text)
                else -> sb.append(parseInline(block.text).joinToString("") { it.text })
            }
        }
        return sb.toString().trim()
    }

    /** Android span rendering for a bubble TextView (colors come from the active palette). */
    fun render(markdown: String, palette: TePalette): CharSequence {
        val blocks = parseBlocks(markdown)
        if (blocks.isEmpty()) return markdown
        val sb = SpannableStringBuilder()
        blocks.forEachIndexed { index, block ->
            if (index > 0) sb.append('\n')
            when (block.kind) {
                BlockKind.HEADING1 -> appendInline(sb, block.text, palette, bold = true, sizeScale = 1.30f)
                BlockKind.HEADING2 -> appendInline(sb, block.text, palette, bold = true, sizeScale = 1.20f)
                BlockKind.HEADING3 -> appendInline(sb, block.text, palette, bold = true, sizeScale = 1.12f)
                BlockKind.BULLET -> {
                    val start = sb.length
                    sb.append("• ")
                    sb.setSpan(ForegroundColorSpan(palette.tealInk), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInline(sb, block.text, palette)
                }
                BlockKind.QUOTE -> {
                    val start = sb.length
                    sb.append("▎ ")
                    sb.setSpan(ForegroundColorSpan(palette.muted), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val textStart = sb.length
                    appendInline(sb, block.text, palette, italic = true)
                    if (sb.length > textStart) sb.setSpan(ForegroundColorSpan(palette.onPageSoft), textStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                BlockKind.RULE -> {
                    val start = sb.length
                    sb.append("──────────────")
                    sb.setSpan(ForegroundColorSpan(palette.muted), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                BlockKind.CODE -> {
                    val start = sb.length
                    sb.append(block.text)
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(palette.inset), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(palette.onCard), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                BlockKind.PARAGRAPH -> appendInline(sb, block.text, palette)
            }
        }
        return sb
    }

    private fun appendInline(
        sb: SpannableStringBuilder,
        text: String,
        palette: TePalette,
        bold: Boolean = false,
        italic: Boolean = false,
        sizeScale: Float = 1f,
    ) {
        for (part in parseInline(text)) {
            val start = sb.length
            sb.append(part.text)
            val end = sb.length
            if (end <= start) continue
            if (bold || part.bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (italic || part.italic) sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (part.strike) sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (sizeScale != 1f) sb.setSpan(RelativeSizeSpan(sizeScale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (part.code) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(palette.inset), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (part.link) {
                sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(palette.tealInk), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
