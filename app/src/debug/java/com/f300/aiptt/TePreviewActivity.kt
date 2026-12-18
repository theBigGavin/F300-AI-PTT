package com.f300.aiptt

import android.app.Activity
import android.os.Bundle
import org.json.JSONObject

/** Debug-only native preview of the TE shell + native A2UI renderer. */
class TePreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = A2uiStore()
        val surface = JSONObject("""{"version":"1.0","createSurface":{"surfaceId":"reply-preview","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[{"id":"root","component":"VoiceReply","label":"声谈","meta":"本机测试 · LOCAL-01","tone":"calm","text":"本机测试回复，不是 AI 内容。离线识别和播报流程已走到这里。你刚才说的是：你好，你好，测试一下。","duration":"0:08","playing":false,"playLabel":"重播","playAction":{"event":{"name":"replay_reply"}}}]}}""")
        store.apply(surface)
        val screen = TeMainScreen(this, object : TeMainScreen.Listener {
            override fun onAgentClick() {}
            override fun onKeysClick() {}
            override fun onSettingsClick() {}
            override fun onPttDown() {}
            override fun onPttUp() {}
            override fun onDelete() {}
            override fun onSend() {}
            override fun onReplay() {}
            override fun onNewChat() {}
            override fun onSurfaceAction(surfaceId: String, event: A2uiEvent) {}
        }, store)
        screen.setCurrentAgent("本机测试", "LOCAL-01")
        screen.setDraft("")
        screen.addUserMessage("你好，你好，测试一下。")
        screen.renderSurfaces()
        setContentView(screen.root)
    }
}
