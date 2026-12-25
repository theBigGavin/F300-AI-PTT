package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R142: pure Markdown subset parsing used by the unified assistant bubble. */
class MarkdownFormatterTest {
    @Test
    fun parsesHeadingsBulletsQuotesRulesAndFencedCode() {
        val blocks = MarkdownFormatter.parseBlocks(
            "# 标题一\n## 标题二\n### 标题三\n\n- 第一项\n2. 第二项\n> 引用\n\n---\n```kotlin\nval x = 1\nval y = 2\n```\n普通段落\n第二行",
        )
        assertEquals(
            listOf(
                MarkdownFormatter.BlockKind.HEADING1,
                MarkdownFormatter.BlockKind.HEADING2,
                MarkdownFormatter.BlockKind.HEADING3,
                MarkdownFormatter.BlockKind.BULLET,
                MarkdownFormatter.BlockKind.PARAGRAPH,
                MarkdownFormatter.BlockKind.QUOTE,
                MarkdownFormatter.BlockKind.RULE,
                MarkdownFormatter.BlockKind.CODE,
                MarkdownFormatter.BlockKind.PARAGRAPH,
            ),
            blocks.map { it.kind },
        )
        assertEquals("标题一", blocks[0].text)
        assertEquals("第一项", blocks[3].text)
        assertEquals("2. 第二项", blocks[4].text)
        assertEquals("引用", blocks[5].text)
        assertEquals("val x = 1\nval y = 2", blocks[7].text)
        assertEquals("普通段落\n第二行", blocks[8].text)
    }

    @Test
    fun parsesInlineBoldItalicCodeStrikeAndLinks() {
        val parts = MarkdownFormatter.parseInline("前 **粗体** 和 *斜体* 与 `code` 以及 ~~删~~ 和 [链接](https://example.invalid/x) 完")
        val text = parts.joinToString("") { it.text }
        assertEquals("前 粗体 和 斜体 与 code 以及 删 和 链接 完", text)
        assertTrue(parts.any { it.text == "粗体" && it.bold })
        assertTrue(parts.any { it.text == "斜体" && it.italic })
        assertTrue(parts.any { it.text == "code" && it.code })
        assertTrue(parts.any { it.text == "删" && it.strike })
        assertTrue(parts.any { it.text == "链接" && it.link })
        assertFalse(text.contains("**"))
        assertFalse(text.contains("https://"))
    }

    @Test
    fun supportsUnderscoreMarkersNestedBoldItalicAndBackslashEscapes() {
        val parts = MarkdownFormatter.parseInline("__粗__ _斜_ **粗斜** \\*不是斜体\\* `**不是粗体**`")
        val text = parts.joinToString("") { it.text }
        assertEquals("粗 斜 粗斜 *不是斜体* **不是粗体**", text)
        assertTrue(parts.any { it.text == "粗" && it.bold })
        assertTrue(parts.any { it.text == "斜" && it.italic })
        assertTrue(parts.any { it.text == "粗斜" && it.bold && !it.italic })
        assertTrue(parts.any { it.text == "**不是粗体**" && it.code && !it.bold })
        assertTrue(parts.any { it.text.trim() == "*不是斜体*" && !it.italic })
    }

    @Test
    fun plainTextStripsMarkupForReplayAndAccessibility() {
        val plain = MarkdownFormatter.plainText("# 标题\n\n**重点**：`code` 与 [链接](https://example.invalid)\n- 项目一\n> 引用\n```\nraw code\n```")
        assertEquals("标题\n重点：code 与 链接\n• 项目一\n引用\nraw code", plain)
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("```"))
        assertFalse(plain.contains("https://"))
        assertEquals("", MarkdownFormatter.plainText(""))
    }

    @Test
    fun leavesUnknownMarkdownAsPlainTextWithoutCrashing() {
        val text = "a * b _ c [broken](no-close ~~open `unclosed **bold"
        val plain = MarkdownFormatter.plainText(text)
        assertTrue(plain.contains("a * b"))
        assertTrue(plain.contains("unclosed"))
        val blocks = MarkdownFormatter.parseBlocks("")
        assertTrue(blocks.isEmpty())
    }
}
