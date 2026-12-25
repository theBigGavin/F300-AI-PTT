package com.f300.aiptt

import android.content.Context

/** Immutable snapshot of a silent install that was started and has not reported a result yet. */
internal data class SilentInstallMarker(
    val startedAtWallMs: Long,
    val versionName: String,
    val versionCode: Int,
)

/**
 * Persists the in-flight silent-install marker in private SharedPreferences (no secrets: only the
 * wall-clock start time and the target version shown in the waiting copy). Survives Settings being
 * destroyed or the process being restarted while PackageInstaller works; cleared when any result
 * is consumed or the timeout fires.
 */
internal object UpdateInstallInFlightStore {
    const val PREFS = "update_install_inflight"
    private const val KEY_STARTED_AT_WALL = "started_at_wall"
    private const val KEY_VERSION_NAME = "version_name"
    private const val KEY_VERSION_CODE = "version_code"

    fun save(context: Context, startedAtWallMs: Long, versionName: String, versionCode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_STARTED_AT_WALL, startedAtWallMs)
            .putString(KEY_VERSION_NAME, versionName.take(64))
            .putInt(KEY_VERSION_CODE, versionCode)
            .commit()
    }

    fun read(context: Context): SilentInstallMarker? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val startedAt = prefs.getLong(KEY_STARTED_AT_WALL, 0L)
        if (startedAt <= 0L) return null
        return SilentInstallMarker(
            startedAtWallMs = startedAt,
            versionName = prefs.getString(KEY_VERSION_NAME, "").orEmpty(),
            versionCode = prefs.getInt(KEY_VERSION_CODE, -1),
        )
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
