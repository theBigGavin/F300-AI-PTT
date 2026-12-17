package com.f300.aiptt

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Applies one stable scale to original SP sizes, including dynamically inserted messages. */
internal object FontScale {
    fun apply(view: View, scale: Float) {
        if (view is TextView) {
            if (view.getTag(R.id.icon_glyph) == true) return
            val base = view.getTag(R.id.base_text_size) as? Float ?: view.textSize.also {
                view.setTag(R.id.base_text_size, it)
            }
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * scale)
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) apply(view.getChildAt(index), scale)
        }
    }
}
