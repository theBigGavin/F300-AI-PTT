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
LED_MODULE="/data/adb/modules/f300_shengtan_led"
LED_PID="/data/local/tmp/f300_led_daemon.pid"
if [ "$1" = "development" ]; then
    if [ -d "$KIOSK_MODULE" ]; then
        touch "$KIOSK_MODULE/disable"
    fi
    if [ -d "$LED_MODULE" ]; then
        touch "$LED_MODULE/disable"
    fi
    if [ -f "$LED_PID" ]; then
        kill "$(cat "$LED_PID" 2>/dev/null)" 2>/dev/null || true
        rm -f "$LED_PID"
    fi
    # Restore the stock green indicator when leaving kiosk mode.
    echo 0 > /sys/class/leds/red/brightness 2>/dev/null || true
    echo 255 > /sys/class/leds/green/brightness 2>/dev/null || true
    echo 0 > /sys/class/leds/blue/brightness 2>/dev/null || true
    wm overscan 0,0,0,0
else
    mkdir -p "$KIOSK_MODULE"
    cp /data/local/tmp/shengtan-kiosk-service.sh "$KIOSK_MODULE/service.sh"
    printf '%s\n' 'id=f300_shengtan_kiosk' 'name=F300 ShengTan Kiosk Display' 'version=1.0' 'versionCode=1' 'author=ShengTan' 'description=Keeps transient system bars off-screen; disable to restore normal overscan.' > "$KIOSK_MODULE/module.prop"
    chmod 0755 "$KIOSK_MODULE/service.sh"
    chmod 0644 "$KIOSK_MODULE/module.prop"
    rm -f "$KIOSK_MODULE/disable"
    # TTS-reactive full-colour RGB LED: root companion daemon; the app only writes a state file.
    mkdir -p "$LED_MODULE"
    cp /data/local/tmp/shengtan-led-service.sh "$LED_MODULE/service.sh"
    printf '%s\n' 'id=f300_shengtan_led' 'name=F300 ShengTan TTS RGB LED' 'version=1.0' 'versionCode=1' 'author=ShengTan' 'description=TTS-reactive full-colour RGB indicator daemon; brightness-only, restores green when idle.' > "$LED_MODULE/module.prop"
    chmod 0755 "$LED_MODULE/service.sh"
    chmod 0644 "$LED_MODULE/module.prop"
    rm -f "$LED_MODULE/disable"
    # Start immediately; the Magisk late-start service also starts it on every boot.
    sh "$LED_MODULE/service.sh"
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
