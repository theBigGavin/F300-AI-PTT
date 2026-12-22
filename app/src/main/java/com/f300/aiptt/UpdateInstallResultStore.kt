package com.f300.aiptt

import android.content.Context

/** Persists the latest PackageInstaller session result for the settings UI (private prefs). */
internal object UpdateInstallResultStore {
    const val PREFS = "update_install_result"
    private const val KEY_STATUS = "status"
    private const val KEY_MESSAGE = "message"
    private const val KEY_VERSION_NAME = "version_name"
    private const val KEY_VERSION_CODE = "version_code"
    private const val KEY_AT = "at"

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    fun save(
        context: Context,
        statusCode: Int,
        message: String,
        versionName: String,
        versionCode: Int,
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_STATUS, statusCode)
            .putString(KEY_MESSAGE, message.take(400))
            .putString(KEY_VERSION_NAME, versionName.take(64))
            .putInt(KEY_VERSION_CODE, versionCode)
            .putLong(KEY_AT, System.currentTimeMillis())
            .commit()
    }

    fun read(context: Context): UpdateInstallRecord? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_STATUS)) return null
        return UpdateInstallRecord(
            statusCode = prefs.getInt(KEY_STATUS, Int.MIN_VALUE),
            message = prefs.getString(KEY_MESSAGE, "").orEmpty(),
            versionName = prefs.getString(KEY_VERSION_NAME, "").orEmpty(),
            versionCode = prefs.getInt(KEY_VERSION_CODE, -1),
            atMs = prefs.getLong(KEY_AT, 0L),
        )
    }
}
