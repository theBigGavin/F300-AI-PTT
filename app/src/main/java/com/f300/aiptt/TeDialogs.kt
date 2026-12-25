package com.f300.aiptt

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.os.Handler
import android.os.Looper

/** Applies the selected font scale to a shown dialog (title, message, list rows, buttons, input). */
internal object TeDialogs {
    fun scale(dialog: AlertDialog, context: Context) {
        val decor = dialog.window?.decorView ?: return
        FontScale.apply(decor, AppPreferences.font(context).scale)
    }

    fun scale(dialog: Dialog, context: Context) {
        val decor = dialog.window?.decorView ?: return
        FontScale.apply(decor, AppPreferences.font(context).scale)
    }

    /**
     * R145: ShengTan's own confirmation dialog. Uses an app-owned card (cream paper, orange action,
     * mono overline) instead of the system AlertDialog look. F300 has no mouse: both actions are
     * large 48dp targets, and the system BACK key cancels through the normal Dialog dismiss path.
     */
    fun confirm(
        activity: Activity,
        title: String,
        message: String,
        positive: String = "确认",
        negative: String = "取消",
        destructive: Boolean = false,
        onPositive: () -> Unit,
        onDismiss: (() -> Unit)? = null,
    ): TeDialog {
        val dialog = TeDialog(activity, title, message)
        dialog.addAction(negative, primary = false) { dialog.dismiss() }
        dialog.addAction(positive, primary = !destructive, destructive = destructive) {
            dialog.dismiss()
            onPositive()
        }
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.show()
        return dialog
    }

    /** Single-action ShengTan alert (replaces AlertDialog.Builder(...).setPositiveButton("知道了")). */
    fun alert(
        activity: Activity,
        title: String,
        message: String,
        positive: String = "知道了",
        onDismiss: (() -> Unit)? = null,
    ): TeDialog {
        val dialog = TeDialog(activity, title, message)
        dialog.addAction(positive, primary = true) { dialog.dismiss() }
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.show()
        return dialog
    }

    /** ShengTan option sheet (replaces setItems): each option is a full-width paper button. */
    fun choice(
        activity: Activity,
        title: String,
        options: List<Pair<String, () -> Unit>>,
        negative: String = "取消",
    ): TeDialog {
        val dialog = TeDialog(activity, title, "")
        for ((label, action) in options) {
            dialog.addOption(label) {
                dialog.dismiss()
                action()
            }
        }
        dialog.addAction(negative, primary = false) { dialog.dismiss() }
        dialog.show()
        return dialog
    }

    /** ShengTan single-line input dialog with app-styled field and inline error (no system AlertDialog). */
    fun input(
        activity: Activity,
        title: String,
        message: String,
        initial: String = "",
        hint: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        positive: String = "保存",
        negative: String = "取消",
        password: Boolean = false,
        validate: ((String) -> String?)? = null,
        onPositive: (String) -> Unit,
    ): TeDialog {
        val dialog = TeDialog(activity, title, message)
        val input = dialog.ui.input(initial, hint, inputType, password).apply {
            setSelection(text.length)
            contentDescription = title
        }
        dialog.setBody(input)
        dialog.addAction(negative, primary = false) { dialog.dismiss() }
        dialog.addAction(positive, primary = true) {
            val value = input.text.toString()
            val error = validate?.invoke(value)
            if (error != null) {
                dialog.setError(error)
                input.announceForAccessibility(error)
            } else {
                dialog.dismiss()
                onPositive(value)
            }
        }
        dialog.show()
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        return dialog
    }
}

/**
 * R145: fully app-drawn ShengTan dialog (paper card, mono overline, 48dp pill buttons, inline
 * error). Only the window container is Android's; every visible control is drawn by ShengTan.
 */
internal class TeDialog(context: Context, private val heading: String, private val body: String = "") : Dialog(context) {
    val activity: Activity = context as Activity
    val ui: TeUiKit = TeUiKit(activity, TePalettes.of(activity))
    val palette: TePalette = ui.palette
    private val bodyColumn = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val errorView: TextView = ui.txt("", 12.5f, palette.danger, true).apply { visibility = View.GONE }
    private val buttonRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(16), 0, 0)
    }
    private val buttons = mutableListOf<TextView>()

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setDimAmount(0.64f)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(palette.card, 18, palette.cardStroke, 2)
            setPadding(ui.dp(22), ui.dp(18), ui.dp(22), ui.dp(16))
            elevation = ui.dp(10).toFloat()
        }
        card.addView(ui.mono("声谈 // DSH", 10, palette.orangeInk, true).apply { letterSpacing = 0.08f })
        card.addView(ui.txt(heading, 20f, palette.onCard, true).apply {
            setPadding(0, ui.dp(7), 0, 0)
            contentDescription = heading
        })
        if (body.isNotBlank()) {
            card.addView(ui.txt(body, 14f, palette.onCardSoft).apply {
                setPadding(0, ui.dp(10), 0, 0)
                setLineSpacing(0f, 1.22f)
            })
        }
        card.addView(bodyColumn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(errorView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        card.addView(buttonRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val root = FrameLayout(activity).apply {
            setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20))
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        setContentView(root)
    }

    /** Adds custom app-styled content (e.g. a TeUiKit input or form) under the message. */
    fun setBody(view: View) {
        bodyColumn.removeAllViews()
        bodyColumn.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        (view.layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(14)
        bodyColumn.setPadding(0, ui.dp(4), 0, 0)
    }

    /** Adds an action button to the bottom row; returns it so callers can update enabled/text. */
    fun addAction(label: String, primary: Boolean = false, destructive: Boolean = false, onClick: () -> Unit): TextView {
        val color = when {
            primary -> palette.inkOnSignal
            destructive -> palette.danger
            else -> palette.onCard
        }
        val button = ui.txt(label, 15f, color, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(8), 0, ui.dp(8), 0)
            background = when {
                primary -> ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
                destructive -> ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.danger)
                else -> ui.pressed(palette.card, palette.inset, TeTokens.R_KEY, palette.cardStroke)
            }
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
        buttonRow.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (buttons.isNotEmpty()) marginStart = ui.dp(8)
        })
        buttons.add(button)
        return button
    }

    /** Adds a full-width option row (for agent menus / action sheets); returns the button. */
    fun addOption(label: String, destructive: Boolean = false, onClick: () -> Unit): TextView {
        val button = ui.txt(label, 16f, if (destructive) palette.danger else palette.onCard, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = ui.dp(52)
            setPadding(ui.dp(16), 0, ui.dp(16), 0)
            background = ui.pressed(palette.inset, palette.cardStroke, TeTokens.R_KEY, palette.cardStroke)
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
        bodyColumn.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ui.dp(8)
        })
        return button
    }

    fun setError(message: String?) {
        if (message.isNullOrBlank()) {
            errorView.visibility = View.GONE
            errorView.text = ""
        } else {
            errorView.text = "! $message"
            errorView.visibility = View.VISIBLE
        }
    }

    override fun show() {
        super.show()
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        window?.setGravity(Gravity.CENTER)
        window?.setDimAmount(0.64f)
        TeDialogs.scale(this, context)
    }
}

/**
 * R145: app-styled transient message (replaces system Toast). Appears as a ShengTan pill above the
 * bottom edge inside the current activity and auto-dismisses; no system toast window is used.
 */
internal object TeToast {
    private val handler = Handler(Looper.getMainLooper())
    private var current: View? = null
    private var currentActivity: Activity? = null
    private var hideTask: Runnable? = null

    fun show(activity: Activity, text: String, durationMs: Long = 2600L) {
        if (activity.isFinishing || activity.isDestroyed) return
        hideTask?.let { handler.removeCallbacks(it) }
        dismissCurrent()
        val ui = TeUiKit(activity, TePalettes.of(activity))
        val palette = ui.palette
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ui.rounded(palette.dock, TeTokens.R_KEY, palette.dockStroke, 1)
            setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
            elevation = ui.dp(8).toFloat()
            addView(ui.mono("声谈 //", 10, palette.orangeHi, true).apply { setPadding(0, 0, ui.dp(8), 0) })
            addView(ui.txt(text, 13.5f, palette.onDock, true).apply { maxLines = 3 })
        }
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = ui.dp(18); rightMargin = ui.dp(18); bottomMargin = ui.dp(104)
        }
        root.addView(content, params)
        current = content
        currentActivity = activity
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(160L).start()
        val task = Runnable {
            if (current === content) {
                content.animate().alpha(0f).setDuration(180L).withEndAction {
                    (content.parent as? ViewGroup)?.removeView(content)
                    if (current === content) { current = null; currentActivity = null }
                }.start()
            }
        }
        hideTask = task
        handler.postDelayed(task, durationMs)
    }

    private fun dismissCurrent() {
        current?.let { (it.parent as? ViewGroup)?.removeView(it) }
        current = null
        currentActivity = null
    }
}

/**
 * R147: ShengTan "toast menu" — a floating action menu anchored under the tapped icon button.
 * Commands (goal start/pause/resume/complete/clear, and future DSH commands) are tap-driven:
 * one compact icon opens this menu; every option is a large app-drawn row. No voice command
 * interception and no system PopupMenu/AlertDialog.
 */
internal class TeMenu(private val activity: Activity, private val heading: String, private val subtitle: String = "") : Dialog(activity) {
    private val ui: TeUiKit = TeUiKit(activity, TePalettes.of(activity))
    private val palette: TePalette = ui.palette
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    // R157: command menus can grow with the DSH model catalog (and later context/team commands).
    // Keep the card under the header region and let the option rows scroll instead of clipping
    // below the 480×800 screen. Short goal/queue menus keep their previous height.
    private val rowsScroll = object : ScrollView(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val metrics = resources.displayMetrics
            val screenDp = (metrics.heightPixels / metrics.density).toInt()
            val maxHeight = ui.dp((screenDp - 310).coerceIn(120, 360))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
        }
    }.apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setDimAmount(0.28f)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(palette.card, 16, palette.cardStroke, 2)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(10))
            elevation = ui.dp(12).toFloat()
        }
        card.addView(ui.mono("声谈 // 指令菜单", 9, palette.orangeInk, true).apply { letterSpacing = 0.08f })
        card.addView(ui.txt(heading, 15.5f, palette.onCard, true).apply { setPadding(0, ui.dp(4), 0, 0); maxLines = 2 })
        if (subtitle.isNotBlank()) {
            card.addView(ui.txt(subtitle, 12f, palette.onCardSoft).apply {
                setPadding(0, ui.dp(3), 0, ui.dp(4)); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        card.addView(rowsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        val root = FrameLayout(activity).apply {
            setPadding(ui.dp(52), ui.dp(176), ui.dp(12), ui.dp(12))
            addView(card, FrameLayout.LayoutParams(ui.dp(300), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        }
        setContentView(root)
    }

    /** Adds a full-width menu row. Returns the row so callers may tweak it. */
    fun option(label: String, hint: String = "", primary: Boolean = false, destructive: Boolean = false, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
            background = when {
                primary -> ui.pressed(palette.orangeHi, palette.orange, TeTokens.R_KEY, palette.orangeLo)
                destructive -> ui.pressed(palette.inset, palette.cardStroke, TeTokens.R_KEY, palette.cardStroke)
                else -> ui.pressed(palette.inset, palette.cardStroke, TeTokens.R_KEY, palette.cardStroke)
            }
            isClickable = true
            isFocusable = true
            contentDescription = if (hint.isBlank()) label else "$label，$hint"
            addView(ui.txt(label, 15f, when {
                primary -> palette.inkOnSignal
                destructive -> palette.danger
                else -> palette.onCard
            }, true))
            if (hint.isNotBlank()) addView(ui.txt(hint, 11.5f, if (primary) palette.inkOnSignal else palette.onCardSoft).apply {
                setPadding(0, ui.dp(2), 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; alpha = if (primary) 0.82f else 1f
            })
            setOnClickListener { onClick() }
        }
        rows.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = if (rows.childCount == 0) 0 else ui.dp(6)
        })
        return row
    }

    override fun show() {
        super.show()
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        window?.setGravity(Gravity.TOP or Gravity.END)
        window?.setDimAmount(0.28f)
        TeDialogs.scale(this, context)
    }
}
