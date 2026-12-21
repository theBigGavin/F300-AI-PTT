package com.f300.aiptt

/**
 * Pure guidance shown after the system installer returns without updating the app. Kept separate
 * from the Activity so vendor-specific advice can be unit-tested on the JVM.
 */
internal object OtaInstallGuidance {
    const val TITLE = "系统安装未完成"

    fun isDosmono(manufacturer: String, model: String, brand: String): Boolean {
        val identity = "$manufacturer $model $brand".uppercase()
        return identity.contains("DOSMONO") || identity.contains("HYST")
    }

    fun incompleteMessage(
        versionName: String,
        versionCode: Int,
        manufacturer: String,
        model: String,
        brand: String,
    ): String {
        val base = "系统安装界面已返回，但声谈仍是当前版本（v$versionName / BUILD $versionCode）。" +
            "可能取消了安装，或设备厂商白名单/系统策略阻止了侧载安装。已校验的更新包仍保存在本机，" +
            "可点「再次打开安装」重试；仍失败时请联系管理员，或通过电脑 adb 安装同一更新包。"
        if (!isDosmono(manufacturer, model, brand)) return base
        return base + "\n检测到 DOSMONO 设备：系统 PackageInstaller 启用了 hyst 安装白名单" +
            "（hyst_install_app_white_list_enable=true，默认仅允许 com.dosmono.moui、com.dosmono.upgrade、com.ucloudlink.uservice）。" +
            "需由 OEM 将 com.f300.aiptt 加入 hyst_allow_install_apps，或关闭该白名单/提供受支持的升级通道；" +
            "也可由运维通过 adb 或设备管理通道安装已校验的更新包。"
    }
}
