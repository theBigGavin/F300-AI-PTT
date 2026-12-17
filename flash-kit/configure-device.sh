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

sync
