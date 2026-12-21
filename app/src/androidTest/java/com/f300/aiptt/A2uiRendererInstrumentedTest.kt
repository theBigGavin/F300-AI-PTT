package com.f300.aiptt

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Native renderer checks that do not launch MainActivity or touch prefs/Kiosk: a Button inside a
 * Column must have non-zero width and a 48 dp touch height, and a multi-select ChoicePicker must
 * toggle selections from the live data model.
 */
@RunWith(AndroidJUnit4::class)
class A2uiRendererInstrumentedTest {
    @Test
    fun columnButtonIsVisibleAndMultiChoicePickerTogglesLiveSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Activity's constructor creates a Handler, so it must be constructed on a Looper thread.
        instrumentation.runOnMainSync {
            val target = instrumentation.targetContext
            val intent = Intent(target, MainActivity::class.java)
            val app = target.applicationContext as Application
            val info = target.packageManager.getActivityInfo(ComponentName(target, MainActivity::class.java), 0)
            val activity = instrumentation.newActivity(
                MainActivity::class.java, target, null, app, intent, info, "A2uiRendererTest", null, null, null,
            )
            try {
                val store = A2uiStore()
                val surface = JSONObject(
                """{"version":"1.0","createSurface":{"surfaceId":"form-1","catalogId":"${A2uiProtocol.VOICE_CATALOG_ID}","components":[""" +
                    """{"id":"root","component":"Column","children":["pick","btn"]},""" +
                    """{"id":"pick","component":"ChoicePicker","multipleSelection":true,"value":{"@path":"/picked"},"options":[{"value":"a","label":"选项A"},{"value":"b","label":"选项B"}]},""" +
                    """{"id":"btn","component":"Button","child":"btn-label","variant":"primary","action":{"event":{"name":"insert_draft","context":{"mode":"append"}}}},""" +
                    """{"id":"btn-label","component":"Text","text":"写入草稿"}]}}""",
                )
                assertTrue(A2uiReplyParser.apply(store, A2uiReplyParser.parse(A2uiReplyParser.encode("请选择。", listOf(surface)))))
                var action = ""
                val renderer = TeA2uiRenderer(activity, store, TePalettes.putty, onAction = { _, event -> action = event.name }, onStateChanged = {})
                val view = renderer.render("form-1") ?: throw AssertionError("root Column should render")
                val widthPx = (400 * activity.resources.displayMetrics.density).toInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)

                val texts = allTextViews(view)
                val chipA = texts.first { it.text.toString() == "选项A" }
                val chipB = texts.first { it.text.toString() == "选项B" }
                val button = texts.first { it.text.toString() == "写入草稿" }
                val density: Float = activity.resources.displayMetrics.density
                val minTouch: Int = (48f * density).toInt()
                val minTouchMinusOne: Int = minTouch - 1
                assertTrue("Button inside Column must not have zero width (was ${button.width})", button.width > 0)
                val buttonHeight: Int = button.height
                assertTrue("Button inside Column must be at least 48dp high (was $buttonHeight)", buttonHeight >= minTouchMinusOne)
                val buttonMinHeight: Int = button.getMinHeight()
                assertTrue("Button minHeight should be 48dp (was $buttonMinHeight minTouch=$minTouch)", buttonMinHeight - minTouch >= 0)
                val chipHeight: Int = chipA.height
                assertTrue("ChoicePicker chip should be at least 48dp high (was $chipHeight)", chipHeight >= minTouchMinusOne)

                button.performClick()
                assertEquals("insert_draft", action)
                chipA.performClick()
                assertEquals(setOf("a"), A2uiSelection.read(store.resolve("form-1", JSONObject("""{"@path":"/picked"}"""))))
                chipB.performClick()
                assertEquals(setOf("a", "b"), A2uiSelection.read(store.resolve("form-1", JSONObject("""{"@path":"/picked"}"""))))
                chipA.performClick()
                assertEquals("clicking a selected chip in multi-select must remove only that value", setOf("b"), A2uiSelection.read(store.resolve("form-1", JSONObject("""{"@path":"/picked"}"""))))
            } finally {
                activity.finish()
            }
        }
    }

    private fun allTextViews(view: View): List<TextView> {
        val result = ArrayList<TextView>()
        fun walk(v: View) {
            if (v is TextView) result.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return result
    }
}
