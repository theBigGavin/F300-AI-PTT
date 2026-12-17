#!/system/bin/sh
# Magisk late-start service: Android 7 can reveal transient bars even with
# qemu.hw.mainkeys=1. Move only those transient decorations off-screen; keep
# SystemUI itself running for volume, USB and other system functions.
(
    while [ "$(getprop sys.boot_completed)" != "1" ]; do
        sleep 2
    done
    # F300 verified window sizes at its shipping density: status=31 px, nav=61 px.
    wm overscan 0,-31,0,-61
) &
