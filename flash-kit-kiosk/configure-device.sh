#!/system/bin/sh
set -e

mount -o rw,remount /system
restore_read_only() {
    mount -o ro,remount /system
}
trap restore_read_only EXIT

if [ ! -f /system/build.prop.f300-flash-backup ]; then
    cp /system/build.prop /system/build.prop.f300-flash-backup
fi
cat /data/local/tmp/shengtan-build.prop > /system/build.prop
chown 0:0 /system/build.prop
chmod 0644 /system/build.prop
if command -v restorecon >/dev/null 2>&1; then
    restorecon /system/build.prop
fi

# The T2 image carries an obsolete setuid su that conflicts with Magisk.
# Keep it as a backup instead of deleting it.
if [ -f /system/xbin/su ] && [ ! -e /system/xbin/su.f300-backup ]; then
    mv /system/xbin/su /system/xbin/su.f300-backup
fi

# Keep transient status/navigation bars off-screen on Android 7 lock task.
# This is a reversible Magisk module; SystemUI remains enabled and functional.
KIOSK_MODULE="/data/adb/modules/f300_shengtan_kiosk"
if [ "$1" = "development" ]; then
    if [ -d "$KIOSK_MODULE" ]; then
        touch "$KIOSK_MODULE/disable"
    fi
    wm overscan 0,0,0,0
else
    mkdir -p "$KIOSK_MODULE"
    cp /data/local/tmp/shengtan-kiosk-service.sh "$KIOSK_MODULE/service.sh"
    printf '%s\n' 'id=f300_shengtan_kiosk' 'name=F300 ShengTan Kiosk Display' 'version=1.0' 'versionCode=1' 'author=ShengTan' 'description=Keeps transient system bars off-screen; disable to restore normal overscan.' > "$KIOSK_MODULE/module.prop"
    chmod 0755 "$KIOSK_MODULE/service.sh"
    chmod 0644 "$KIOSK_MODULE/module.prop"
    rm -f "$KIOSK_MODULE/disable"
fi

# This vendor image can re-enable Launcher3 or replace the preferred Home during boot.
# Rename only the APK, preserving all files and data. Development mode reverses it.
if [ "$1" = "development" ]; then
    if [ -f /system/priv-app/Launcher3/Launcher3.apk.f300-backup ] && [ ! -e /system/priv-app/Launcher3/Launcher3.apk ]; then
        mv /system/priv-app/Launcher3/Launcher3.apk.f300-backup /system/priv-app/Launcher3/Launcher3.apk
    fi
else
    if [ -f /system/priv-app/Launcher3/Launcher3.apk ]; then
        mv /system/priv-app/Launcher3/Launcher3.apk /system/priv-app/Launcher3/Launcher3.apk.f300-backup
    fi
fi

sync
