package com.f300.aiptt

/** Pure result/status mapping for the Device Owner silent update session (JVM-testable). */
internal enum class UpdateInstallPhase { SUCCEEDED, PENDING_USER_ACTION, FAILED }

internal data class UpdateInstallRecord(
    val statusCode: Int,
    val message: String,
    val versionName: String,
    val versionCode: Int,
    val atMs: Long,
)

internal object UpdateInstallResult {
    // android.content.pm.PackageInstaller status constants, duplicated as plain ints so the
    // mapping can be unit-tested on the JVM without Android classes.
    const val STATUS_PENDING_USER_ACTION = -1
    const val STATUS_SUCCESS = 0
    const val STATUS_FAILURE = 1
    const val STATUS_FAILURE_BLOCKED = 2
    const val STATUS_FAILURE_ABORTED = 3
    const val STATUS_FAILURE_INVALID = 4
    const val STATUS_FAILURE_CONFLICT = 5
    const val STATUS_FAILURE_STORAGE = 6
    const val STATUS_FAILURE_INCOMPATIBLE = 7
    const val STATUS_FAILURE_TIMEOUT = 8

    fun phaseFor(statusCode: Int): UpdateInstallPhase = when (statusCode) {
        STATUS_SUCCESS -> UpdateInstallPhase.SUCCEEDED
        STATUS_PENDING_USER_ACTION -> UpdateInstallPhase.PENDING_USER_ACTION
        else -> UpdateInstallPhase.FAILED
    }

    /** Short, user-safe Chinese description; raw system text is truncated and never treated as markup. */
    fun describe(statusCode: Int, rawMessage: String?): String {
        val safe = rawMessage.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().take(180)
        return when (phaseFor(statusCode)) {
            UpdateInstallPhase.SUCCEEDED -> "系统已成功安装更新包"
            UpdateInstallPhase.PENDING_USER_ACTION -> "系统要求用户确认安装（未获得设备所有者静默安装授权）"
            UpdateInstallPhase.FAILED -> when (statusCode) {
                STATUS_FAILURE_BLOCKED -> "安装被系统策略阻止" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_INVALID -> "安装包无效" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_STORAGE -> "存储空间不足" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_CONFLICT -> "安装冲突（签名或版本不一致）" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_INCOMPATIBLE -> "更新包与当前系统不兼容" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_ABORTED -> "安装被中止" + if (safe.isNotEmpty()) "：$safe" else ""
                STATUS_FAILURE_TIMEOUT -> "安装超时" + if (safe.isNotEmpty()) "：$safe" else ""
                else -> "系统安装失败" + if (safe.isNotEmpty()) "：$safe" else "（状态码 $statusCode）"
            }
        }
    }
}

/**
 * User-facing copy when the Device Owner silent-install path refuses a package before a
 * PackageInstaller session is even created (for example, a signer mismatch or a missing file).
 * Kept Android-free so the wording can be unit-tested on the JVM.
 */
internal object UpdateStartFailure {
    const val TITLE = "更新包无法安装"
    const val BUTTON = "重新检查"

    fun detail(reason: String): String {
        val safe = reason.replace('\n', ' ').replace('\r', ' ').trim().take(120)
        val why = safe.ifEmpty { "设备所有者静默安装未能启动" }
        return "已拒绝安装：$why。\n请从官方更新源重新检查更新，或联系管理员确认更新包签名与来源。"
    }
}

/** What to show when a PackageInstaller result was persisted while Settings was not alive. */
internal data class PersistedInstallNotice(val title: String, val detail: String, val button: String)

/**
 * Converts a stored [UpdateInstallRecord] into the notice Settings should show on its next open.
 * The system restarts the app HOME when a Device Owner install session finishes; the failure
 * result is written by UpdateInstallReceiver in the new process, after the old Settings activity
 * (and its poll loop) is gone. Without this, a real PackageInstaller failure was stored but never
 * shown to the operator.
 */
internal object UpdateInstallNotice {
    fun forPersisted(record: UpdateInstallRecord?): PersistedInstallNotice? {
        if (record == null) return null
        return when (UpdateInstallResult.phaseFor(record.statusCode)) {
            UpdateInstallPhase.SUCCEEDED -> null
            UpdateInstallPhase.PENDING_USER_ACTION -> PersistedInstallNotice(
                title = "需要确认安装",
                detail = "系统要求手动确认本次安装（v${record.versionName.ifBlank { "更新包" }} / BUILD ${record.versionCode}）。\n请点「重新检查」重新获取更新后再次安装。",
                button = "重新检查",
            )
            UpdateInstallPhase.FAILED -> PersistedInstallNotice(
                title = "后台安装未完成",
                detail = UpdateInstallResult.describe(record.statusCode, record.message) +
                    "\n更新包仍保存在本机；可点「重新检查」重新获取更新后重试，或联系管理员。",
                button = "重新检查",
            )
        }
    }
}
