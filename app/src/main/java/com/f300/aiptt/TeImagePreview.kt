package com.f300.aiptt

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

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
 * R162: ShengTan-owned in-app attachment preview. A dark dock-style dialog with mono overline,
 * title/caption and a fit-to-window ImageView. No external viewer, no file:// intent and no
 * system chooser is launched. BACK, outside tap or Close dismisses; the caller owns the bitmap.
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
        val imageHeight = (metrics.heightPixels * 0.62f).toInt().coerceAtLeast(ui.dp(220))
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
            addView(ImageView(activity).apply {
                adjustViewBounds = false
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bitmap)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = ui.dp(10).toFloat()
                    setColor(palette.inset)
                    setStroke(ui.dp(1), palette.insetStroke)
                }
                contentDescription = "附件图片预览：$heading"
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, imageHeight))
            addView(ui.txt("原图已按屏幕等比适配显示", 10.5f, palette.onDockSoft).apply {
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(7), 0, 0)
            })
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
