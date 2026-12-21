package com.f300.aiptt

import android.app.AlertDialog
import android.content.Context

/** Applies the selected font scale to a shown AlertDialog (title, message, list rows, buttons, input). */
internal object TeDialogs {
    fun scale(dialog: AlertDialog, context: Context) {
        val decor = dialog.window?.decorView ?: return
        FontScale.apply(decor, AppPreferences.font(context).scale)
    }
}
