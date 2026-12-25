package com.f300.aiptt

import org.json.JSONObject

/** R144: voice-first goal-mode commands (F300 has no IME: spoken draft -> parsed intent). */
internal enum class GoalVoiceAction(val wire: String, val label: String) {
    START("start", "启动"),
    PAUSE("pause", "暂停"),
    RESUME("resume", "继续"),
    STATUS("status", "查看"),
    COMPLETE("complete", "完成"),
    CLEAR("clear", "清除"),
}

internal data class GoalVoiceCommand(val action: GoalVoiceAction, val objective: String = "")

/**
 * Parses spoken Chinese/English goal commands from the PTT transcript. Only whole-utterance
 * commands (after optional polite prefixes) are recognized, so normal sentences such as
 * "继续目标讨论" are NOT hijacked as control commands.
 */
internal object GoalVoiceCommandParser {
    private val polite = listOf("你好声谈", "声谈你好", "声谈", "你好", "请帮我", "帮我", "麻烦你", "麻烦", "请", "可以", "能不能")
    private val startA = Regex("^(启动|开始|开启|设置|新建|创建|进入)\\s*(目标模式|目标|goal模式|goal)\\s*[：:，,。;；\\s]*(.*)$", RegexOption.IGNORE_CASE)
    private val startB = Regex("^(目标模式|goal模式)\\s*(启动|开始|开启|进入)\\s*[：:，,。;；\\s]*(.*)$", RegexOption.IGNORE_CASE)
    private val pauseA = Regex("^(暂停|停止|先暂停|先停)\\s*(一下)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(吧|一下|执行|运行)?$", RegexOption.IGNORE_CASE)
    private val pauseB = Regex("^(把)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(暂停|停止)\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val resumeA = Regex("^(继续|恢复|接着|重新开始)\\s*(执行|运行)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val resumeB = Regex("^(把)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(继续|恢复|接着)\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val statusA = Regex("^(查看|看看|查询|显示|当前|现在)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(状态|进度|是什么|怎么样|如何)?\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val completeA = Regex("^(完成|结束|达成|做完)\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val completeB = Regex("^(把)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(完成|结束)\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val clearA = Regex("^(清除|删除|取消|移除|清空)\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)
    private val clearB = Regex("^(把)?\\s*(目标模式|目标|goal模式|goal)(模式)?\\s*(清除|删除|取消|移除)\\s*(吧|一下)?$", RegexOption.IGNORE_CASE)

    fun parse(raw: String): GoalVoiceCommand? {
        var text = raw.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return null
        var changed = true
        while (changed) {
            changed = false
            for (p in polite) {
                if (text.startsWith(p)) {
                    text = text.substring(p.length).trimStart(' ', '，', ',', '。', '、', '：', ':')
                    changed = true
                }
            }
        }
        if (text.isEmpty()) return null
        // Strip a trailing full stop/particle for whole-utterance commands.
        val normalized = text.trimEnd('。', '！', '!', '.', ' ', '？', '?')
        startA.matchEntire(text)?.let { return GoalVoiceCommand(GoalVoiceAction.START, it.groupValues[3].trim().trim('。', '！', '!', '.')) }
        startB.matchEntire(text)?.let { return GoalVoiceCommand(GoalVoiceAction.START, it.groupValues[3].trim().trim('。', '！', '!', '.')) }
        if (pauseA.matches(normalized) || pauseB.matches(normalized)) return GoalVoiceCommand(GoalVoiceAction.PAUSE)
        if (resumeA.matches(normalized) || resumeB.matches(normalized)) return GoalVoiceCommand(GoalVoiceAction.RESUME)
        if (completeA.matches(normalized) || completeB.matches(normalized)) return GoalVoiceCommand(GoalVoiceAction.COMPLETE)
        if (clearA.matches(normalized) || clearB.matches(normalized)) return GoalVoiceCommand(GoalVoiceAction.CLEAR)
        if (statusA.matches(normalized)) return GoalVoiceCommand(GoalVoiceAction.STATUS)
        return null
    }
}

internal data class GoalState(
    val id: String,
    val revision: Int,
    val objective: String,
    val phase: String,
    val maxGoalRounds: Int,
    val roundsStarted: Int,
    val activation: String = "",
    val blockedReason: String = "",
) {
    val phaseLabel: String
        get() = when (phase) {
            "active" -> if (activation == "disarmed") "进行中（未武装）" else "进行中"
            "paused" -> "已暂停"
            "blocked" -> "已阻塞"
            "complete" -> "已完成"
            else -> phase.ifBlank { "未知" }
        }

    fun barLine(): String {
        val obj = if (objective.length > 26) objective.take(25) + "…" else objective
        val rounds = "第 $roundsStarted/$maxGoalRounds 轮"
        return if (blockedReason.isNotBlank()) "◎ 目标 · $phaseLabel · $rounds · $obj · $blockedReason"
        else "◎ 目标 · $phaseLabel · $rounds · $obj"
    }
}

internal data class GoalResponse(
    val ok: Boolean,
    val live: Boolean = true,
    val goal: GoalState? = null,
    val message: String = "",
    val errorCode: String = "",
    val errorMessage: String = "",
)

internal object GoalJson {
    fun state(obj: JSONObject?): GoalState? {
        if (obj == null) return null
        val blocked = obj.optJSONObject("blockedReason")
        return GoalState(
            id = obj.optString("id"),
            revision = obj.optInt("revision", 0),
            objective = obj.optString("objective"),
            phase = obj.optString("phase"),
            maxGoalRounds = obj.optInt("maxGoalRounds", 0),
            roundsStarted = obj.optInt("roundsStarted", 0),
            activation = obj.optString("activation", ""),
            blockedReason = blocked?.optString("message", "").orEmpty(),
        )
    }

    fun parseGet(text: String): GoalResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") != "ok") {
            val err = root.optJSONObject("error")
            GoalResponse(ok = false, errorCode = err?.optString("code").orEmpty(), errorMessage = err?.optString("message").orEmpty())
        } else {
            GoalResponse(ok = true, live = root.optBoolean("live", true), goal = state(root.optJSONObject("goal")), message = root.optString("message", ""))
        }
    } catch (_: Throwable) {
        GoalResponse(ok = false, errorCode = "bad_response", errorMessage = "目标状态响应无法解析。")
    }

    fun parsePost(text: String): GoalResponse = try {
        val root = JSONObject(text)
        if (root.optString("status") == "ok") {
            GoalResponse(ok = true, live = root.optBoolean("live", true), goal = state(root.optJSONObject("goal")), message = root.optString("message", ""))
        } else {
            val err = root.optJSONObject("error")
            GoalResponse(ok = false, errorCode = err?.optString("code").orEmpty(), errorMessage = err?.optString("message").orEmpty())
        }
    } catch (_: Throwable) {
        GoalResponse(ok = false, errorCode = "bad_response", errorMessage = "目标控制响应无法解析。")
    }
}
