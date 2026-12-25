package com.f300.aiptt

/**
 * Pure timing/copy policy for a Device Owner silent install that Settings started (Round 131).
 *
 * The PackageInstaller result arrives asynchronously (often after the app HOME restarts for a
 * Device Owner install). Settings persists an in-flight marker when the session starts, so if the
 * Settings activity is destroyed (BACK/HOME/process death/theme recreation) while the install is
 * still pending, reopening Settings can resume the waiting UI and still enforce the 90-second
 * timeout instead of silently losing track of the session. The marker is cleared as soon as any
 * PackageInstaller result is consumed or the timeout is reached.
 */
internal object UpdateInstallInFlight {
    /** Keep the existing user-visible timeout contract: more than 90 s with no result. */
    const val TIMEOUT_MS = 90_000L

    const val TITLE_INSTALLING = "正在后台安装更新…"
    const val TITLE_TIMEOUT = "后台安装未完成"
    const val DETAIL_TIMEOUT = "后台安装等待超时（90 秒）；更新包仍保存在本机，可点右侧按钮重新尝试。"
    const val BUTTON_INSTALLING = "正在安装…"
    const val BUTTON_TIMEOUT = "再次尝试"

    /** True once the wall-clock window has been exceeded (strictly greater, matching the old loop). */
    fun isTimedOut(startedAtWallMs: Long, nowWallMs: Long): Boolean =
        startedAtWallMs > 0L && nowWallMs - startedAtWallMs > TIMEOUT_MS

    /** Remaining wait in milliseconds, never negative. */
    fun remainingMs(startedAtWallMs: Long, nowWallMs: Long): Long =
        if (startedAtWallMs <= 0L) 0L else (TIMEOUT_MS - (nowWallMs - startedAtWallMs)).coerceAtLeast(0L)

    /**
     * A successful Device Owner install replaces the app process before any result/marker cleanup
     * runs, so the persisted marker can still be present when the new build first opens Settings
     * (R139 real 38->39 update exposed this as a false "后台安装未完成/等待超时" notice). If the
     * current build is at least the marker's target version, the install already happened: the
     * marker is stale and must be cleared silently, never resumed or timed out.
     */
    fun isAlreadyInstalled(markerVersionCode: Int, currentVersionCode: Int): Boolean =
        markerVersionCode > 0 && currentVersionCode >= markerVersionCode

    /** Detail copy shared by a fresh silent install and one resumed from a persisted marker. */
    fun installingDetail(versionName: String, versionCode: Int): String {
        val name = versionName.trim().ifBlank { "更新包" }
        return "更新包已校验；正在通过设备所有者通道静默安装 v$name（BUILD $versionCode）。" +
            "安装完成后声谈会重启并保留本机数据，请保持电量充足、不要断电。"
    }
}
