#!/system/bin/sh
# F300 ShengTan TTS-reactive full-colour RGB LED companion (root).
#
# Hardware: DOSMONO T2 / F300 uses the Spreadtrum PMIC RGB indicator exposed as
# /sys/class/leds/{red,green,blue}/brightness (0..255, system-owned). The app runs as an
# untrusted UID and cannot write sysfs, so it only writes a tiny state file in its private
# files dir:  "r,g,b,seq\n" at ~25 Hz while TTS is speaking, or "idle\n".
#
# This daemon is installed by the kiosk flash kit as Magisk module f300_shengtan_led and runs
# as root from late-start service.sh. It applies the RGB values with brightness writes only.
# IMPORTANT: the PMIC's hardware breath attributes (on_off/high_time/low_time/rising_time/
# falling_time) are deliberately never touched -- enabling on_off=1 was observed to latch a
# channel on until reboot. Animation is software-driven so every frame is fully controllable.
#
# Safety: original green indicator (0,255,0) is restored on "idle", on a missing/empty state
# file, or when the sequence stops advancing for ~2.4 s (app killed mid-speech). If the app
# never writes the file, the daemon just keeps the green indicator.

MODULE=/data/adb/modules/f300_shengtan_led
PIDFILE=/data/local/tmp/f300_led_daemon.pid

if [ "$1" != "--daemon" ]; then
    if [ -f "$PIDFILE" ]; then
        old=$(cat "$PIDFILE" 2>/dev/null)
        if [ -n "$old" ]; then kill "$old" 2>/dev/null; fi
    fi
    (
        while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 1; done
        exec sh "$MODULE/service.sh" --daemon
    ) >/dev/null 2>&1 </dev/null &
    exit 0
fi

echo $$ > "$PIDFILE"

L=/sys/class/leds
STATE=/data/data/com.f300.aiptt/files/led_state
IDLE_R=0
IDLE_G=255
IDLE_B=0
applied=""
last=""
stale=0

is_byte() {
    case "$1" in ''|*[!0-9]*) return 1;; esac
    [ "$1" -ge 0 ] && [ "$1" -le 255 ]
}

is_num() {
    case "$1" in ''|*[!0-9]*) return 1;; esac
    return 0
}

restore_idle() {
    if [ "$applied" != "idle" ]; then
        echo "$IDLE_R" > $L/red/brightness 2>/dev/null
        echo "$IDLE_G" > $L/green/brightness 2>/dev/null
        echo "$IDLE_B" > $L/blue/brightness 2>/dev/null
        applied="idle"
    fi
}

apply_rgb() {
    if [ "$applied" != "$1,$2,$3" ]; then
        echo "$1" > $L/red/brightness 2>/dev/null
        echo "$2" > $L/green/brightness 2>/dev/null
        echo "$3" > $L/blue/brightness 2>/dev/null
        applied="$1,$2,$3"
    fi
}

while true; do
    state=""
    if [ -r "$STATE" ]; then
        IFS= read -r state < "$STATE" 2>/dev/null
    fi
    case "$state" in
        idle|"")
            restore_idle
            stale=0
            last=""
            ;;
        *,*,*,*)
            if [ "$state" = "$last" ]; then
                stale=$((stale + 1))
            else
                last="$state"
                stale=0
            fi
            if [ "$stale" -gt 60 ]; then
                # App stopped publishing (crashed/force-stopped): fall back to the green indicator.
                restore_idle
            else
                r=${state%%,*}
                rest=${state#*,}
                g=${rest%%,*}
                rest=${rest#*,}
                b=${rest%%,*}
                rest=${rest#*,}
                seq=${rest%%,*}
                if is_byte "$r" && is_byte "$g" && is_byte "$b" && is_num "$seq"; then
                    apply_rgb "$r" "$g" "$b"
                fi
            fi
            ;;
        *)
            # Partial/truncated write: keep the last valid frame; next loop will read the full line.
            ;;
    esac
    sleep 0.04
done
