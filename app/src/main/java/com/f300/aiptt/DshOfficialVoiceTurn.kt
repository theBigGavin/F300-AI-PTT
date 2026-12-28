package com.f300.aiptt

import java.io.IOException

internal data class DshOfficialTurnResult(val ok: Boolean, val reply: String = "", val errorCode: String = "", val errorMessage: String = "")

/**
 * R191 experimental official voice turn: open official follow stream, submit queue prompt
 * through official controller, return the next durable official assistant/message text.
 * No local Agent, fake A2UI envelope or synthetic reply is produced here.
 */
internal class DshOfficialVoiceTurn(private val official: DshOfficialSessionClient) {
    private class TurnFinished : RuntimeException(null, null, false, false)

    fun cancel() = official.cancelActive()

    fun execute(config: AppConfig, sessionId: String, text: String): DshOfficialTurnResult {
        var baseline = -1L
        var submitted = false
        var requestId = ""
        var ownTurnStarted = false
        val assistantParts = ArrayList<String>()
        var reply = ""
        var failure: Throwable? = null
        official.events(config, sessionId, { snapshot, delta ->
            if (snapshot != null && !submitted) {
                baseline = snapshot.cursor
                val receipt = official.prompt(config, sessionId, text)
                if (!receipt.ok) {
                    failure = IOException(receipt.errorMessage.ifBlank { "官方会话未接受语音输入。" })
                    throw TurnFinished()
                }
                requestId = receipt.requestId
                submitted = true
            } else if (submitted && delta?.frameType == "event" && delta.record != null && delta.record.seq > baseline) {
                val record = delta.record
                if (record.type == "user/message") {
                    val source = record.data.optJSONObject("source")
                    val rpcId = source?.optString("rpcId").orEmpty()
                    if (rpcId == requestId) { ownTurnStarted = true; assistantParts.clear() }
                } else if (ownTurnStarted && record.type == "assistant/message") {
                    // Tool-using turns may emit preliminary assistant messages such as progress
                    // preambles. Keep them out of voice output until this turn reaches its end.
                    DshOfficialProtocol.visible(listOf(record)).firstOrNull { it.role == "assistant" }?.let { assistantParts.add(it.text) }
                } else if (ownTurnStarted && record.type == "turn/end") {
                    val kind = record.data.optJSONObject("reason")?.optString("kind").orEmpty()
                    if (kind == "completed" || kind == "max-tokens") reply = assistantParts.lastOrNull().orEmpty()
                    else failure = IOException("官方回合未完成（$kind）。")
                    throw TurnFinished()
                }
            }
        }, { error -> if (reply.isEmpty() && failure == null) failure = error })
        return when {
            reply.isNotBlank() -> DshOfficialTurnResult(true, reply = reply)
            failure is TurnFinished || failure == null -> DshOfficialTurnResult(false, errorCode = "official_turn_cancelled", errorMessage = "官方回合等待已取消；消息是否进入队列请以桌面会话状态为准。")
            else -> DshOfficialTurnResult(false, errorCode = "official_turn_unavailable", errorMessage = "官方会话通道未完成：${failure?.message?.take(180) ?: "连接中断"}。未回退到旧代理，也未创建新会话。")
        }
    }
}
