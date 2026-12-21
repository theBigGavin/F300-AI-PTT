package com.f300.aiptt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.sin

/**
 * Full-screen TE recording surface. It replaces the legacy dialog-like recording overlay while
 * preserving the same live partial ASR text, elapsed timer and confirm-before-send promise.
 */
internal class TeRecordingOverlay(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    // The overlay always uses the dark graphite surface, so it must use the graphite palette in
    // both themes (PUTTY's dark text/muted tones were unreadable on this background).
    private val rec = TePalettes.graphite
    private val handler = Handler(Looper.getMainLooper())
    private val wave = TeWaveView(context)
    private val livePill = TextView(context)
    private val timer = TextView(context)
    private val eyebrow = TextView(context)
    private val title = TextView(context)
    private val subtitle = TextView(context)
    private val transcript = TextView(context)
    private val releaseLabel = TextView(context)
    private var startedAt = 0L
    private var finalizing = false
    private var partial = ""
    private var level = 0.04f

    private val ticker = object : Runnable {
        override fun run() {
            if (visibility != View.VISIBLE) return
            val elapsed = if (finalizing) 0L else (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            timer.text = String.format(Locale.US, "%02d:%02d", elapsed / 1000 / 60, elapsed / 1000 % 60)
            // Real microphone RMS is pushed from updateLevel(); when finalizing, let the meter decay
            // instead of showing a synthetic looping animation.
            if (finalizing) wave.pushLevel(0f)
            handler.postDelayed(this, 55L)
        }
    }

    init {
        orientation = VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF1D211C.toInt(), 0xFF101310.toInt()))
        setPadding(dp(20), dp(5), dp(20), dp(12))
        visibility = View.GONE
        isClickable = true
        contentDescription = "正在录音"
        setOnClickListener { }

        addView(topStrip())
        addView(recordTop(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        eyebrow.text = "VOICE CAPTURE / F300 // REALTIME TRANSCRIBE"
        eyebrow.setTextColor(rec.teal)
        eyebrow.textSize = 9f
        eyebrow.typeface = Typeface.MONOSPACE
        eyebrow.letterSpacing = 0.06f
        addView(eyebrow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        title.textSize = 35f
        title.includeFontPadding = false
        title.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        title.setLineSpacing(0f, 1.06f)
        addView(title, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        subtitle.setTextColor(rec.onDockSoft)
        subtitle.textSize = 14.5f
        subtitle.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        addView(subtitle, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(wave, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(74)).apply { topMargin = dp(16) })
        addView(transcriptCard(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })
        addView(releaseButton(), LayoutParams(dp(204), dp(46)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(14)
        })
        addView(TextView(context).apply {
            text = "不会直接发送 · 松开后仍可修改、删除或撤销"
            textSize = 12f; setTextColor(rec.onDockSoft); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9) })
        addView(TextView(context).apply {
            text = "● PTT · LOCAL ASR ONLY · NO NETWORK UPLOAD"
            textSize = 8f; setTextColor(rec.muted); gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        applyMode()
        renderTranscript()
        // Dense full-screen capture surface: follow the user's font size but cap at 1.16 so the
        // transcript card (weight 1) and bottom actions keep enough vertical room on 480x800.
        FontScale.apply(this, minOf(AppPreferences.font(context).scale, OVERLAY_MAX_SCALE))
    }

    fun showRecording() {
        finalizing = false
        partial = ""
        level = 0f
        wave.reset()
        startedAt = SystemClock.elapsedRealtime()
        applyMode()
        renderTranscript()
        visibility = View.VISIBLE
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun hideRecording() {
        handler.removeCallbacks(ticker)
        visibility = View.GONE
    }

    fun updateLevel(value: Float) {
        level = value.coerceIn(0f, 1f)
        if (!finalizing) wave.pushLevel(level)
    }

    fun updatePartialText(value: String) {
        partial = value.trim()
        renderTranscript()
    }

    fun showFinalizing() {
        finalizing = true
        applyMode()
        renderTranscript()
    }

    fun isShowing(): Boolean = visibility == View.VISIBLE

    private fun applyMode() {
        if (finalizing) {
            livePill.text = "● 正在本机识别"
            eyebrow.text = "VOICE CAPTURE / F300 // LOCAL DECODE"
            title.text = styledTitle("正在识别，", "马上就好。")
            subtitle.text = "离线引擎正在整理文字，完成后只写入草稿"
            releaseLabel.text = "识别中 · 不会自动发送"
            releaseLabel.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE; setColor(rec.orangeHi); cornerRadius = dp(6).toFloat()
            }
        } else {
            livePill.text = "● 正在聆听"
            eyebrow.text = "VOICE CAPTURE / F300 // REALTIME TRANSCRIBE"
            title.text = styledTitle("慢慢说，", "我在听。")
            subtitle.text = "松开左侧 PTT，文字先写入草稿"
            releaseLabel.text = "PTT  松开 · 写入草稿"
            releaseLabel.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE; setColor(rec.orange); cornerRadius = dp(6).toFloat()
            }
        }
    }

    private fun styledTitle(first: String, second: String): CharSequence {
        val raw = "$first\n$second"
        return SpannableString(raw).apply {
            setSpan(ForegroundColorSpan(rec.onDock), 0, first.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(rec.orangeHi), first.length + 1, raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun renderTranscript() {
        if (partial.isBlank()) {
            transcript.text = if (finalizing) "正在整理刚才听到的内容…" else "正在听，请慢慢说…"
            transcript.setTextColor(rec.muted)
            return
        }
        transcript.setTextColor(rec.onCard)
        transcript.text = if (finalizing) partial else "$partial▏"
    }

    private fun topStrip(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(tv("F300 // 声谈", 9f, rec.muted, mono = true, bold = true), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tv("ASR ● ACTIVE", 9f, rec.inkOnSignal, mono = true, bold = true).apply {
            background = rounded(rec.orangeHi, 4); setPadding(dp(7), dp(3), dp(7), dp(3))
        })
        addView(tv("TTS ● IDLE", 9f, rec.muted, mono = true, bold = true).apply { setPadding(dp(7), 0, 0, 0) })
    }

    private fun recordTop(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        livePill.apply {
            textSize = 15f; setTextColor(rec.inkOnSignal); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER; setPadding(dp(13), dp(7), dp(13), dp(7))
            background = rounded(rec.orangeHi, 8)
        }
        addView(livePill)
        addView(View(context), LayoutParams(0, 1, 1f))
        timer.apply {
            text = "00:00"; textSize = 30f; setTextColor(rec.onDock); typeface = Typeface.MONOSPACE
            letterSpacing = 0.03f
        }
        addView(timer)
    }

    private fun transcriptCard(): View = LinearLayout(context).apply {
        orientation = VERTICAL; background = rounded(rec.card, 8)
        setPadding(dp(15), dp(12), dp(15), dp(12))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(View(context).apply { background = rounded(rec.orange, 2) }, LayoutParams(dp(7), dp(7)))
            addView(tv("LIVE TEXT // 实时文字", 10f, rec.onCard, mono = true, bold = true).apply { setPadding(dp(7), 0, 0, 0) }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(tv("完整预览 · AUTO FOLLOW", 8.5f, rec.onCardSoft, mono = true))
        })
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
        }
        transcript.apply {
            textSize = 27f; setTextColor(rec.onCard); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(5).toFloat(), 1f); includeFontPadding = false
        }
        scroll.addView(transcript, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })
        transcript.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
            if (bottom > oldBottom) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun releaseButton(): View = releaseLabel.apply {
        gravity = Gravity.CENTER; textSize = 15f; setTextColor(rec.inkOnSignal)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); includeFontPadding = false
    }

    private fun tv(value: String, sp: Float, color: Int, mono: Boolean = false, bold: Boolean = false): TextView = TextView(context).apply {
        text = value; textSize = sp; setTextColor(color); includeFontPadding = false
        typeface = Typeface.create(if (mono) "monospace" else "sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val OVERLAY_MAX_SCALE = 1.16f
    }
}

/** Rounded hardware-style level meter driven by real microphone RMS, not a looping video. */
private class TeWaveView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val rec = TePalettes.graphite
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 4.5f * density
    }
    private val base = intArrayOf(10, 24, 38, 18, 48, 28, 64, 42, 20, 54, 32, 14, 40, 58, 26, 12, 34, 48, 22, 14, 30, 44, 20, 10)
    private val levels = FloatArray(base.size)
    private val colors = intArrayOf(rec.onDock, rec.orangeHi, rec.teal, rec.yellow)

    fun reset() {
        levels.fill(0f)
        invalidate()
    }

    /** Scroll one real RMS sample (0..1) through the history; no synthetic phase or wobble. */
    fun pushLevel(value: Float) {
        System.arraycopy(levels, 1, levels, 0, levels.size - 1)
        levels[levels.size - 1] = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = base.size
        val step = width.toFloat() / n
        val cy = height / 2f
        val maxHalf = height * 0.46f
        for (i in 0 until n) {
            val rms = levels[i].coerceIn(0f, 1f)
            // Perceptual map: silence stays a short tick; speech RMS ~0.02..0.25 drives tall bars.
            val energy = (0.16f + kotlin.math.sqrt(rms) * 2.7f).coerceIn(0.16f, 1.55f)
            val target = base[i] * density * energy
            val half = (target / 2f).coerceIn(1.5f * density, maxHalf)
            paint.color = colors[when {
                i % 7 == 1 || i % 7 == 4 -> 1
                i % 7 == 3 || i % 7 == 5 -> 2
                i % 9 == 4 -> 3
                else -> 0
            }]
            val cx = step * i + step / 2f
            canvas.drawLine(cx, cy - half, cx, cy + half, paint)
        }
    }
}
