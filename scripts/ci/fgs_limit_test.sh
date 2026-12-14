#!/usr/bin/env bash
# The listening service and Android 15+'s time limit for foreground services
# of the type dataSync (six hours in any 24, counted while the app is not in
# front), in an emulator of Android 15 or later:
#   scripts/ci/fgs_limit_test.sh path/to/app-debug.apk [output-dir]
#
# A computer attached for a working day reaches that limit. What must hold:
# the service - started by the shell as axross-android-buddy starts it -
# is still there, in the foreground, long after the limit (shortened here
# with Android's own test knob, device_config activity_manager
# data_sync_fgs_timeout_duration), it was not ended for its time, a second
# start (a client that connects again) is answered, and the app's process
# never crashed ("did not then call Service.startForeground()").
#
# Leaves steps.log, logcat.txt and dumpsys.txt in the output directory; what
# it found is also an annotation of the job (logs may be out of reach).
set -u

APK=${1:?the APK to test}
OUT=${2:-fgs-output}
PACKAGE=${COMPANION_PACKAGE:-io.github.c0decave.axross.companion.debug}
CLASSES=io.github.c0decave.axross.companion
# the limit, shortened (ms), and how long the service is watched past it
LIMIT_MS=${FGS_LIMIT_MS:-15000}
WATCH_S=${FGS_WATCH_S:-50}

mkdir -p "$OUT"
: > "$OUT/steps.log"
FAILS=0
say() {
    printf '%s\n' "fgs: $*"
    printf '%s\n' "$*" >> "$OUT/steps.log"
    case "$*" in FAIL*) FAILS=$((FAILS + 1)) ;; esac
}
annotate() { # level title file
    local msg
    msg=$(tail -c 3900 "$3")
    msg=${msg//'%'/'%25'}
    msg=${msg//$'\r'/}
    msg=${msg//$'\n'/'%0A'}
    echo "::$1 title=$2::$msg"
}
sh_() { adb shell "$@" </dev/null 2>&1 | tr -d '\r'; }
app_log() { adb logcat -d -s axross-companion:V </dev/null 2>/dev/null; }
app_pid() { sh_ pidof "$PACKAGE" | awk '{print $1}'; }
token() { head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
# the service's record: there, and in the foreground
service_state() {
    sh_ dumpsys activity services "$PACKAGE/$CLASSES.CompanionService" > "$OUT/dumpsys.txt"
    if ! grep -q "ServiceRecord" "$OUT/dumpsys.txt"; then
        echo gone
    elif grep -q "isForeground=true" "$OUT/dumpsys.txt"; then
        echo "foreground ($(grep -o 'foregroundServiceType=[0-9a-zA-Z|_]*' "$OUT/dumpsys.txt" | head -1), $(grep -o 'types=0x[0-9a-f]*' "$OUT/dumpsys.txt" | head -1))"
    else
        echo background
    fi
}
start_service() {
    sh_ am start-foreground-service -n "$PACKAGE/$CLASSES.CompanionService" --es token "$(token)" \
        | grep -v -i token >> "$OUT/steps.log"
}
crashed() {
    adb logcat -b crash -d </dev/null 2>/dev/null | grep -F "$PACKAGE" | head -5
    adb logcat -d </dev/null 2>/dev/null \
        | grep -E "did not then call (Service\.)?startForeground|ForegroundServiceDidNotStartInTime|FATAL EXCEPTION" | head -5
}

adb wait-for-device
SDK=$(sh_ getprop ro.build.version.sdk)
say "Android API $SDK"
if [ "${SDK:-0}" -lt 35 ]; then
    say "FAIL: the dataSync time limit is Android 15's (API 35): this emulator is API $SDK"
    annotate error "FGS time limit" "$OUT/steps.log"
    exit 1
fi
adb install -r -g "$APK" > "$OUT/install.log" 2>&1 || { say "FAIL: the APK did not install"; cat "$OUT/install.log"; }
# (Android's own knobs for this test; values a sync would not take back)
sh_ device_config set_sync_disabled_for_tests persistent >/dev/null
sh_ device_config put activity_manager data_sync_fgs_timeout_duration "$LIMIT_MS" >/dev/null
say "the dataSync limit: $(sh_ device_config get activity_manager data_sync_fgs_timeout_duration) ms"
sh_ am compat enable FGS_INTRODUCE_TIME_LIMITS "$PACKAGE" >> "$OUT/steps.log"
sh_ am force-stop "$PACKAGE"
adb logcat -c </dev/null
adb logcat -b crash -c </dev/null

start_service
sleep 3
PID1=$(app_pid)
say "started: pid ${PID1:-none}, the service $(service_state)"
[ -n "$PID1" ] || say "FAIL: no process after the start"
app_log | grep -q "listening on localabstract" || say "FAIL: the service does not listen"

say "watching for $WATCH_S s (the limit is $((LIMIT_MS / 1000)) s)"
sleep "$WATCH_S"
STATE=$(service_state)
say "after the limit: pid $(app_pid), the service $STATE"
if app_log | grep -q "ended the service's time"; then
    say "FAIL: Android ended the service for its time (the dataSync limit applies to it)"
fi
case "$STATE" in
    foreground*) say "PASS: the service is still in the foreground past the limit" ;;
    *) say "FAIL: the service is $STATE past the limit" ;;
esac

# a client that connects again: the buddy's start, once more
start_service
sleep 12
PID2=$(app_pid)
STATE=$(service_state)
say "after a second start: pid ${PID2:-none}, the service $STATE"
case "$STATE" in
    foreground*) say "PASS: a second start is answered" ;;
    *) say "FAIL: after a second start the service is $STATE" ;;
esac
[ -n "$PID1" ] && [ "$PID1" = "$PID2" ] && say "PASS: the same process throughout" \
    || say "FAIL: the process changed or died (pid $PID1 -> ${PID2:-none})"
CRASH=$(crashed)
if [ -n "$CRASH" ]; then
    say "FAIL: a crash in the log:"
    printf '%s\n' "$CRASH" | cut -c1-300 >> "$OUT/steps.log"
    printf '%s\n' "$CRASH" | cut -c1-300
else
    say "PASS: no crash"
fi

adb logcat -d </dev/null > "$OUT/logcat.txt" 2>/dev/null
{
    echo "--- the app's own lines"
    app_log | tail -25
    echo "--- ActivityManager on the service"
    grep -E "ActivityManager.*(CompanionService|Foreground|FGS|time limit|timed out)" "$OUT/logcat.txt" | tail -15 | cut -c1-260
} >> "$OUT/steps.log"
sh_ device_config delete activity_manager data_sync_fgs_timeout_duration >/dev/null
if [ "$FAILS" -gt 0 ]; then
    annotate error "FGS time limit on API $SDK: $FAILS failed" "$OUT/steps.log"
    exit 1
fi
annotate notice "FGS time limit on API $SDK: passed" "$OUT/steps.log"
