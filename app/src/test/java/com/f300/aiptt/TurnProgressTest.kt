package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R143: parsing/formatting of bridge /shengtan/progress snapshots for the pending bubble. */
class TurnProgressTest {
    @Test
    fun parsesRunningSnapshotWithThinkingAndToolSteps() {
        val json = """
            {"status":"ok","turn":{"turnId":"turn-1","status":"running","phase":"tool","thinking":"先看看设置页的代码",
            "toolCalls":2,"elapsedMs":5300,"startedAt":1000,"finishedAt":0,
            "steps":[
              {"kind":"status","label":"开始处理","detail":"","at":1000},
              {"kind":"thinking","label":"思考","detail":"先看看设置页的代码","at":1200},
              {"kind":"tool_call","label":"read_file","detail":"TeSettingsActivity.kt","at":2000},
              {"kind":"tool_result","label":"read_file","detail":"完成","at":2400},
              {"kind":"tool_call","label":"bash","detail":"grep -n wifi TeSettingsActivity.kt","at":3000}
            ]}}
        """.trimIndent()
        val p = TurnProgress.fromJson(json)!!
        assertEquals("running", p.status)
        assertEquals("tool", p.phase)
        assertEquals(5300L, p.elapsedMs)
        assertEquals(2, p.toolCalls)
        assertEquals(5, p.steps.size)
        assertEquals("先看看设置页的代码", p.steps[1].detail)
        val lines = p.lines()
        assertEquals(5, lines.size)
        assertEquals("开始处理", lines[0])
        assertEquals("思考：先看看设置页的代码", lines[1])
        assertEquals("执行：read_file · TeSettingsActivity.kt", lines[2])
        assertEquals("返回：read_file · 完成", lines[3])
        assertEquals("执行：bash · grep -n wifi TeSettingsActivity.kt", lines[4])
        assertFalse(lines.joinToString("\n").contains("{"))
    }

    @Test
    fun linesKeepOnlyTheNewestEntriesAndDropBlankDetails() {
        val steps = (1..12).map { TurnProgressStep(kind = "tool_call", label = "tool$it", detail = "") }
        val p = TurnProgress(status = "running", phase = "tool", elapsedMs = 0, toolCalls = 12, steps = steps)
        val lines = p.lines(limit = 8)
        assertEquals(8, lines.size)
        assertEquals("执行：tool5", lines.first())
        assertEquals("执行：tool12", lines.last())
        assertEquals("执行：bash", TurnProgressStep(kind = "tool_call", label = "bash").displayLine())
        assertEquals("思考中…", TurnProgressStep(kind = "thinking", label = "思考").displayLine())
        assertEquals("返回：bash", TurnProgressStep(kind = "tool_result", label = "bash").displayLine())
    }

    @Test
    fun finishedSnapshotAndUnknownOrMalformedPayloadsAreHandled() {
        val done = TurnProgress.fromJson("""{"status":"ok","turn":{"status":"done","phase":"done","elapsedMs":12100,"toolCalls":1,"steps":[{"kind":"thinking","label":"思考","detail":"完成"}]}}""")!!
        assertEquals("done", done.status)
        assertEquals(12100L, done.elapsedMs)
        assertEquals(listOf("思考：完成"), done.lines())
        assertNull(TurnProgress.fromJson("""{"status":"ok","turn":null}"""))
        assertNull(TurnProgress.fromJson("not json"))
        assertNull(TurnProgress.fromJson(""))
        val empty = TurnProgress.fromJson("""{"status":"ok","turn":{"status":"running","phase":"thinking","steps":[]}}""")!!
        assertTrue(empty.lines().isEmpty())
    }
}
