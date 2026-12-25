package com.f300.aiptt

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/** R162: bounded decode for previews; never allocate a full-size bitmap for a large host object. */
internal object AttachmentImageDecoder {
    fun decode(bytes: ByteArray, maxDimension: Int = 1600): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val cap = maxDimension.coerceAtLeast(256)
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > cap) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * R164: in-app zoom/pan/rotate surface. ImageView is drawn through an explicit MATRIX so zoom is
 * relative to the current rotated fit-to-window size. Pinch and double-tap come from Android
 * gesture detectors, single-finger drag pans only when there is overflow, and all offsets are
 * bounded so the picture cannot be lost outside the viewport. The four visible buttons drive the
 * same pure TeImageTransformState as the gestures, which keeps controls accessible without pinch.
 */
internal class TeZoomImageView(context: Context, private val source: Bitmap) : ImageView(context) {
    private val drawMatrix = Matrix()
    private var fitScale = 1f
    private var fittedWidth = 1f
    private var fittedHeight = 1f
    var state: TeImageTransformState = TeImageTransformState()
        private set
    var onTransformChanged: ((TeImageTransformState) -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (detector.scaleFactor.isFinite() && detector.scaleFactor > 0f) update(state.zoomBy(detector.scaleFactor))
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onDoubleTap(e: MotionEvent): Boolean {
            update(state.toggleDoubleTap())
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!scaleDetector.isInProgress && state.canPan) update(state.panBy(-distanceX, -distanceY))
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        setImageBitmap(source)
        isClickable = true
        isFocusable = true
        setOnClickListener { /* gestures and buttons perform actions; click keeps accessibility focus */ }
    }

    fun zoomIn() { update(state.zoomIn()) }
    fun zoomOut() { update(state.zoomOut()) }
    fun rotateClockwise() { update(state.rotateClockwise()) }
    fun resetTransform() { update(state.reset()) }

    private fun update(next: TeImageTransformState) {
        state = constrain(next)
        refreshMatrix()
        onTransformChanged?.invoke(state)
    }

    private fun constrain(candidate: TeImageTransformState): TeImageTransformState {
        if (width <= 0 || height <= 0 || source.width <= 0 || source.height <= 0) return candidate
        val rotation = ((candidate.rotationDegrees % 360) + 360) % 360
        val rotatedWidth = if (rotation % 180 == 0) source.width.toFloat() else source.height.toFloat()
        val rotatedHeight = if (rotation % 180 == 0) source.height.toFloat() else source.width.toFloat()
        fitScale = min(width / rotatedWidth, height / rotatedHeight)
        fittedWidth = rotatedWidth * fitScale * candidate.zoom
        fittedHeight = rotatedHeight * fitScale * candidate.zoom
        val maxX = max(0f, (fittedWidth - width) / 2f)
        val maxY = max(0f, (fittedHeight - height) / 2f)
        return candidate.copy(
            offsetX = candidate.offsetX.coerceIn(-maxX, maxX),
            offsetY = candidate.offsetY.coerceIn(-maxY, maxY),
        )
    }

    private fun refreshMatrix() {
        if (width <= 0 || height <= 0 || source.width <= 0 || source.height <= 0) return
        val scale = fitScale * state.zoom
        drawMatrix.reset()
        drawMatrix.postTranslate(-source.width / 2f, -source.height / 2f)
        drawMatrix.postRotate(state.rotationDegrees.toFloat())
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(width / 2f + state.offsetX, height / 2f + state.offsetY)
        imageMatrix = drawMatrix
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        update(state)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * R162/R164: ShengTan-owned in-app attachment preview. Dark dock-style dialog with bounded
 * bitmap decode, fit-to-window matrix rendering, pinch/double-tap/drag plus explicit 缩小/放大/旋转/还原
 * controls. Still app-private: no external viewer, share chooser or file:// intent; BACK, outside
 * tap or Close dismisses and the caller owns the bitmap.
 */
internal class TeImagePreview(
    private val activity: Activity,
    private val heading: String,
    private val caption: String,
    private val bitmap: Bitmap,
) : Dialog(activity) {
    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = TeUiKit(activity, TePalettes.of(activity))
        val palette = ui.palette
        val metrics = activity.resources.displayMetrics
        val imageHeight = (metrics.heightPixels * 0.55f).toInt().coerceAtLeast(ui.dp(200))
        val zoomView = TeZoomImageView(activity, bitmap).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ui.dp(10).toFloat()
                setColor(palette.inset)
                setStroke(ui.dp(1), palette.insetStroke)
            }
            contentDescription = "附件图片预览：$heading。可双指缩放、双击放大或还原、单指拖动，或使用下方按钮。"
        }
        val statusView = ui.txt("缩放 100% · 旋转 0°", 11.5f, palette.onDockSoft, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(7), 0, 0)
            maxLines = 1
        }
        fun control(label: String, description: String, onClick: () -> Unit): TextView = ui.txt(label, 14f, palette.onDock, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(48)
            background = ui.rounded(palette.dockField, TeTokens.R_KEY, palette.dockStroke)
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { if (isEnabled) onClick() }
            setPadding(0, 0, 0, 0)
        }
        val zoomOut = control("缩小", "缩小预览图片") { zoomView.zoomOut() }
        val zoomIn = control("放大", "放大预览图片") { zoomView.zoomIn() }
        val rotate = control("旋转", "顺时针旋转预览图片九十度") { zoomView.rotateClockwise() }
        val reset = control("还原", "还原预览缩放与旋转") { zoomView.resetTransform() }
        fun updateUi(state: TeImageTransformState) {
            statusView.text = "缩放 ${state.zoomPercent}% · 旋转 ${state.rotationDegrees}°"
            fun sync(button: TextView, enabled: Boolean) {
                button.isEnabled = enabled
                button.alpha = if (enabled) 1f else 0.38f
                button.isClickable = enabled
                button.isFocusable = enabled
            }
            sync(zoomOut, state.canZoomOut)
            sync(zoomIn, state.canZoomIn)
            sync(rotate, true)
            sync(reset, !state.isDefaultTransform)
        }
        zoomView.onTransformChanged = { updateUi(it) }
        updateUi(zoomView.state)
        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val buttons = listOf(zoomOut, zoomIn, rotate, reset)
            buttons.forEachIndexed { index, button ->
                addView(button, LinearLayout.LayoutParams(0, ui.dp(48), 1f).apply {
                    if (index > 0) marginStart = ui.dp(6)
                })
            }
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ui.dp(16).toFloat()
                setColor(palette.dock)
                setStroke(ui.dp(1), palette.dockStroke)
            }
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
            addView(ui.mono("声谈 // 附件预览", 10, palette.orangeHi, true))
            addView(ui.txt(heading, 18f, palette.onDock, true).apply {
                setPadding(0, ui.dp(5), 0, 0)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(ui.txt(caption, 11.5f, palette.onDockSoft, true).apply {
                setPadding(0, ui.dp(3), 0, ui.dp(8))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(zoomView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, imageHeight))
            addView(statusView)
            addView(ui.txt("双指缩放 · 双击放大或还原 · 单指拖动查看", 10.5f, palette.onDockSoft).apply {
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(3), 0, 0)
            })
            addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(8) })
            addView(ui.txt("关闭", 15f, palette.inkOnSignal, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(48)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = ui.dp(12).toFloat()
                    setColor(palette.orange)
                }
                isClickable = true
                isFocusable = true
                contentDescription = "关闭附件预览"
                setOnClickListener { dismiss() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(8) })
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
            addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
            setDimAmount(0.86f)
        }
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        TeDialogs.scale(this, activity)
    }
}
