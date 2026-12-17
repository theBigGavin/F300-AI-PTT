#!/system/bin/sh
set -e

PACKAGE="com.f300.aiptt"
COMPONENT="com.f300.aiptt/.KioskDeviceAdminReceiver"
OWNER_FILE="/data/system/device_owner.xml"

if dumpsys device_policy | grep -q "package=$PACKAGE"; then
    echo "ShengTan is already the Device Owner."
    exit 0
fi

# Prefer Android's supported provisioning command. It creates both the active
# admin and the owner record when the device has no conflicting accounts.
if OWNER_OUTPUT="$(dpm set-device-owner "$COMPONENT" 2>&1)"; then
    printf '%s\n' "$OWNER_OUTPUT"
    exit 0
fi
printf '%s\n' "$OWNER_OUTPUT"
if ! printf '%s\n' "$OWNER_OUTPUT" | grep -q "already some accounts"; then
    echo "Unsupported Device Owner provisioning error; nothing else was changed."
    exit 1
fi

# This F300 firmware rejects the official command when its phone account exists.
# Keep every account: register the admin through DPM, then add only the owner
# marker using the already verified Magisk root. Android loads both at boot.
dpm set-active-admin "$COMPONENT"
if [ -f "$OWNER_FILE" ] && [ ! -f "$OWNER_FILE.f300-backup" ]; then
    su -c 'cp /data/system/device_owner.xml /data/system/device_owner.xml.f300-backup'
fi
su -c 'printf "%s\n" "<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\" ?>" "<device-owner package=\"com.f300.aiptt\" name=\"ShengTan\" />" > /data/system/device_owner.xml; chown system:system /data/system/device_owner.xml; chmod 0600 /data/system/device_owner.xml; sync'

echo "Device Owner provisioned without deleting accounts. Reboot required."
