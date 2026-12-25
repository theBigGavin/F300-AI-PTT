package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R144: voice-first goal command parsing and goal API response rendering. */
class GoalControlTest {
    @Test
    fun parsesStartCommandsWithColonSpaceOrNoSeparator() {
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "完成生产就绪度检查"), GoalVoiceCommandParser.parse("启动目标：完成生产就绪度检查"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "完成生产就绪度检查"), GoalVoiceCommandParser.parse("请帮我启动目标 完成生产就绪度检查"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "完成生产就绪度检查"), GoalVoiceCommandParser.parse("开始目标，完成生产就绪度检查。"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "整理发布清单"), GoalVoiceCommandParser.parse("开启目标模式整理发布清单"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "完成生产就绪度检查"), GoalVoiceCommandParser.parse("目标模式启动：完成生产就绪度检查"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, ""), GoalVoiceCommandParser.parse("启动目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.START, "fix build"), GoalVoiceCommandParser.parse("开始 goal: fix build"))
    }

    @Test
    fun parsesPauseResumeCompleteClearAndStatus() {
        assertEquals(GoalVoiceCommand(GoalVoiceAction.PAUSE), GoalVoiceCommandParser.parse("暂停目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.PAUSE), GoalVoiceCommandParser.parse("请暂停目标模式吧。"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.PAUSE), GoalVoiceCommandParser.parse("把目标暂停一下"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.RESUME), GoalVoiceCommandParser.parse("继续目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.RESUME), GoalVoiceCommandParser.parse("恢复目标模式"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.RESUME), GoalVoiceCommandParser.parse("声谈，继续 goal"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.COMPLETE), GoalVoiceCommandParser.parse("完成目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.COMPLETE), GoalVoiceCommandParser.parse("结束目标模式吧"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.CLEAR), GoalVoiceCommandParser.parse("清除目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.CLEAR), GoalVoiceCommandParser.parse("取消目标"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.STATUS), GoalVoiceCommandParser.parse("目标状态"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.STATUS), GoalVoiceCommandParser.parse("查看目标进度"))
        assertEquals(GoalVoiceCommand(GoalVoiceAction.STATUS), GoalVoiceCommandParser.parse("目标"))
    }

    @Test
    fun normalSentencesAreNotHijackedAsGoalCommands() {
        assertNull(GoalVoiceCommandParser.parse("继续目标讨论"))
        assertNull(GoalVoiceCommandParser.parse("我们继续目标讨论吧"))
        assertNull(GoalVoiceCommandParser.parse("今天天气怎么样"))
        assertNull(GoalVoiceCommandParser.parse("帮我看看这个目标文件"))
        assertNull(GoalVoiceCommandParser.parse("你好"))
        assertNull(GoalVoiceCommandParser.parse("   "))
    }

    @Test
    fun parsesGoalStateAndBarLineAndErrors() {
        val get = GoalJson.parseGet("""{"status":"ok","live":true,"goal":{"id":"goal-1","revision":7,"objective":"解决生产就绪度问题","phase":"active","maxGoalRounds":256,"roundsStarted":12,"activation":"armed","createdAt":1,"updatedAt":2}}""")
        assertTrue(get.ok)
        assertTrue(get.live)
        val g = get.goal!!
        assertEquals("goal-1", g.id)
        assertEquals(7, g.revision)
        assertEquals(12, g.roundsStarted)
        assertEquals("进行中", g.phaseLabel)
        assertEquals("◎ 目标 · 进行中 · 第 12/256 轮 · 解决生产就绪度问题", g.barLine())
        val paused = g.copy(phase = "paused", activation = "disarmed")
        assertEquals("已暂停", paused.phaseLabel)
        assertTrue(paused.barLine().contains("已暂停"))
        val long = g.copy(objective = "这是一个非常非常长的目标描述用于验证气泡栏会截断而不是撑爆整个屏幕宽度")
        assertTrue(long.barLine().contains("…"))
        val notLive = GoalJson.parseGet("""{"status":"ok","live":false,"goal":null,"message":"当前会话未在主机上实时运行"}""")
        assertTrue(notLive.ok)
        assertFalse(notLive.live)
        assertNull(notLive.goal)
        val post = GoalJson.parsePost("""{"status":"ok","live":true,"goal":{"id":"goal-2","revision":2,"objective":"整理文档","phase":"paused","maxGoalRounds":256,"roundsStarted":3,"activation":"disarmed"},"message":"目标已暂停：整理文档（第 3/256 轮）"}""")
        assertTrue(post.ok)
        assertEquals("目标已暂停：整理文档（第 3/256 轮）", post.message)
        val err = GoalJson.parsePost("""{"status":"error","error":{"code":"agent_not_live","message":"当前会话未在主机上实时运行"}}""")
        assertFalse(err.ok)
        assertEquals("agent_not_live", err.errorCode)
        assertEquals("当前会话未在主机上实时运行", err.errorMessage)
        assertFalse(GoalJson.parsePost("not json").ok)
    }
}
