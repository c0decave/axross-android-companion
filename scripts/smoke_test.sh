#!/usr/bin/env bash
# The emulator's smoke test (CI; any emulator `adb` sees will do):
#   scripts/smoke_test.sh path/to/app-debug.apk [output-dir]
#
# What axross does, the same way: install the APK, grant the permissions
# with `pm grant`, start the service with `am start-foreground-service
# --es token <a fresh token>`, `adb forward` a TCP port to
# localabstract:axross-companion - then the reference client
# (scripts/ci/companion_client.py) on this side: the handshake with that
# token (hello with the companion's proof, auth), status, SIMs, contacts and
# threads (empty is fine), the refusals (too many recipients, a bad number,
# before hello, a version-1 hello, an unknown token, a wrong proof, a
# request before auth, a broken frame, delete without being the default SMS
# app), and an SMS to the emulator's own number, asked for twice with one
# client_ref: one send, the sms.sent event must arrive, sms.status by
# client_ref; the SMS coming back (message.received), it being found in a
# thread and by search, are checked and reported; an export, and one paced
# by backup.ack (window 1) that answers a ping while it waits. Then eight
# more tokens push the first one out (unknown_token) and the newest works.
#
# Revision 2: hello's and status's sends name next_id and dropped_through,
# the send's id is at least hello's next_id, and a client_ref never sent is
# not_found with the store and a dropped_through below next_id ("never
# accepted").
#
# Then the restart (revision 1): the service is stopped and its process
# killed, the service started again with a new token - the send store must
# be the same (hello's sends.store), its dropped_through the same and its
# next_id past the first run's send, sms.status must still know the send,
# and the same client_ref again must be a duplicate (not sent again). The
# fallback start (`am start ... ShellStartActivity --es token`) must hand
# its token to the service; MainActivity, the launcher's, must not take one.
# ShellStartActivity --es show_optin control opens the app at that switch
# and leaves it off.
#
# The ADB helpers from the installed APK: each one's entry class started
# with app_process the way axross-android-buddy does (the APK's digest
# checked in the same command), and not started when the digest is wrong;
# the screen-off helper's own check of the APK, refusing a wrong digest and
# taking the right one.
#
# A real screen stream with the encoder's settings (scripts/ci/companion_client.py
# smoke-screen): frames, the config first, the 100 ms repeat, no B slices.
#
# Afterwards: the app's process (the second one) is still alive, its log
# has no crash, and its own log lines carry neither the text sent, nor the
# number, nor a token (privacy).
#
# Leaves logcat.txt, app-log.txt and smoke-client.json in the output directory.
set -u

APK=${1:?the APK to test}
OUT=${2:-smoke-output}
PACKAGE=${COMPANION_PACKAGE:-io.github.c0decave.axross.companion.debug}
CLASSES=io.github.c0decave.axross.companion
PORT=${COMPANION_PORT:-38999}
HERE=$(cd "$(dirname "$0")" && pwd)

mkdir -p "$OUT"
: > "$OUT/steps.log"
: > "$OUT/fails.txt"
# every step said is kept (steps.log); a FAIL also in fails.txt - for the
# annotation when the test fails (buddy review 7: a failure once came
# without a reason)
say() {
    printf '%s\n' "smoke: $*"
    printf '%s\n' "$*" >> "$OUT/steps.log"
    case "$*" in FAIL*) printf '%s\n' "$*" >> "$OUT/fails.txt" ;; esac
}
app_log() { adb logcat -d -s axross-companion:V 2>/dev/null; }
# (the first run's log is kept before the restart clears logcat)
all_logcat() { cat "$OUT/logcat-run1.txt" 2>/dev/null; adb logcat -d 2>/dev/null; }
all_app_log() { cat "$OUT/app-log-run1.txt" 2>/dev/null; app_log; }
app_pid() { adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r' | awk '{print $1}'; }

# An annotation (readable through the API when logs and artifacts are not).
annotate() { # level title file-or-text
    local msg
    if [ -f "$3" ]; then msg=$(tail -c 3900 "$3"); else msg=$3; fi
    msg=${msg//'%'/'%25'}
    msg=${msg//$'\r'/}
    msg=${msg//$'\n'/'%0A'}
    echo "::$1 title=$2::$msg"
}

# On a failing exit: one error annotation - the failed checks (or the step
# it stopped at), the last steps, the reference client's last lines and the
# app's last log lines.
on_exit() {
    local rc=$?
    [ "$rc" -eq 0 ] && return
    local body="$OUT/failure.txt" first
    first=$(head -1 "$OUT/fails.txt" 2>/dev/null)
    [ -n "$first" ] || first="stopped at: $(tail -1 "$OUT/steps.log" 2>/dev/null)"
    {
        echo "exit $rc - $first"
        if [ -s "$OUT/fails.txt" ]; then
            echo "--- failed checks"
            cat "$OUT/fails.txt"
        fi
        echo "--- last steps"
        tail -15 "$OUT/steps.log" 2>/dev/null
        if [ -s "$OUT/client.log" ]; then
            echo "--- the reference client's last lines"
            tail -15 "$OUT/client.log"
        fi
        echo "--- the app's last log lines"
        if [ -s "$OUT/app-log.txt" ]; then tail -20 "$OUT/app-log.txt"; else app_log | tail -20; fi
    } > "$body" 2>/dev/null
    annotate error "smoke test failed on API ${SDK:-unknown}" "$body"
}
trap on_exit EXIT

finish() {
    adb logcat -d > "$OUT/logcat.txt" 2>/dev/null
    all_app_log > "$OUT/app-log.txt"
    adb forward --remove "tcp:$PORT" >/dev/null 2>&1
    say "the app's own lines:"
    cat "$OUT/app-log.txt"
    # what the phone side did with the SMS (incoming handler, the SMS role)
    {
        echo "API $SDK"
        if [ "$SDK" -ge 29 ]; then
            echo "SMS role: $(adb shell cmd role get-role-holders android.app.role.SMS 2>&1 | tr -d '\r')"
        fi
        echo "default sms (settings): $(adb shell settings get secure sms_default_application 2>&1 | tr -d '\r')"
        echo "inbound SMS handler lines: $(grep -c -i 'InboundSmsHandler' "$OUT/logcat.txt")"
        grep -i -E 'InboundSmsHandler|SmsDispatcher|MmsSmsProvider|SmsProvider' "$OUT/logcat.txt" | grep -v -i 'pdu' | tail -15 | cut -c1-200
    } > "$OUT/diagnostics.txt" 2>&1
    annotate notice "app log (API $SDK)" "$OUT/app-log.txt"
    annotate notice "telephony (API $SDK)" "$OUT/diagnostics.txt"
    [ -f "$OUT/smoke-client.json" ] && annotate notice "smoke client (API $SDK)" "$OUT/smoke-client.json"
    return 0
}

adb wait-for-device
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
SERIAL=$(adb get-serialno | tr -d '\r')
# (an emulator's number: 1 555 521 and its console port, e.g. 15555215554)
NUMBER=${COMPANION_SMS_TO:-1555521${SERIAL#emulator-}}
say "Android API $SDK, device $SERIAL, own number $NUMBER"

say "installing $APK"
adb install -r "$APK" || { say "the APK could not be installed"; exit 1; }

PERMISSIONS="READ_SMS SEND_SMS RECEIVE_SMS READ_CONTACTS READ_PHONE_STATE READ_CALL_LOG"
[ "$SDK" -ge 33 ] && PERMISSIONS="$PERMISSIONS POST_NOTIFICATIONS"
for p in $PERMISSIONS; do
    if ! adb shell pm grant "$PACKAGE" "android.permission.$p"; then
        say "pm grant $p failed"; finish; exit 1
    fi
done
say "granted: $PERMISSIONS"

new_token() { python3 -I -c 'import secrets; print(secrets.token_hex(32))'; }
# The service is given a token on every start (docs/PROTOCOL.md, section 4).
start_service() { # token
    local started
    started=$(timeout 60 adb shell am start-foreground-service -n "$PACKAGE/$CLASSES.CompanionService" --es token "$1" 2>&1 | tr -d '\r')
    echo "$started" | grep -v -e "$1"
    if echo "$started" | grep -qi "error"; then
        echo "::warning title=smoke test::am start-foreground-service was refused; starting through ShellStartActivity"
        shell_start "$1"
    fi
}
# The fallback: the activity only the shell may start hands the token on.
# (no -W: the activity never draws - it finishes in onCreate - and Android
# 8.0's `am start -W` may wait for ever for one that never draws; every adb
# call of the new steps has a time limit for that reason)
shell_start() { # token
    timeout 60 adb shell am start -n "$PACKAGE/$CLASSES.ShellStartActivity" --es token "$1" 2>&1 | tr -d '\r' | grep -v -e "$1"
}
wait_listening() { # seconds
    local waited=0
    until app_log | grep -q "listening on localabstract"; do
        if [ "$waited" -ge "$1" ]; then
            return 1
        fi
        sleep 1; waited=$((waited + 1))
    done
}
ping_with() { # token -> the reference client's output
    timeout 60 python3 -I "$HERE/ci/companion_client.py" --port "$PORT" --token "$1" call ping 2>&1
}
# ping with a token until it works (the service got it) or 15 s are over
ping_until() { # token -> the last output
    local got i
    for i in $(seq 1 8); do
        got=$(ping_with "$1")
        echo "$got" | grep -q '"time"' && break
        sleep 2
    done
    echo "$got"
}
TOKEN=$(new_token)
TOKENS="$TOKEN"

adb logcat -c
say "starting the service (am start-foreground-service --es token)"
start_service "$TOKEN"

if ! wait_listening 30; then
    say "the service does not listen within 30 s"; finish; exit 1
fi
PID=$(app_pid)
say "listening (pid $PID)"

adb forward "tcp:$PORT" localabstract:axross-companion || { say "adb forward failed"; finish; exit 1; }
# (--inject: an incoming SMS from the emulator's console while the client is
# subscribed - the message.received check that does not depend on the
# modem looping our own send back)
python3 -I "$HERE/ci/companion_client.py" --port "$PORT" --token "$TOKEN" smoke --sms-to "$NUMBER" --out "$OUT" \
    --inject "adb emu sms send 15550001234 {text}" 2>&1 | tee "$OUT/client.log"
result=${PIPESTATUS[0]}
[ "$result" -eq 0 ] || say "FAIL the reference client's smoke run (exit $result)"

# eight more tokens: the first is pushed out, the newest works
for i in 1 2 3 4 5 6 7 8; do
    LAST=$(new_token)
    TOKENS="$TOKENS $LAST"
    start_service "$LAST" > /dev/null
done
sleep 2
GOT=$(ping_with "$TOKEN")
if echo "$GOT" | grep -q '"unknown_token"'; then
    say "ok   the first token, after eight more: unknown_token"
else
    say "FAIL the first token, after eight more: expected unknown_token, got: $(echo "$GOT" | head -c 300)"
    result=1
fi
GOT=$(ping_with "$LAST")
if echo "$GOT" | grep -q '"time"'; then
    say "ok   the newest token works"
else
    say "FAIL the newest token: $(echo "$GOT" | head -c 300)"
    result=1
fi

if [ "$(app_pid)" != "$PID" ]; then
    say "FAIL the app's process died or was started again during the test"
    result=1
fi

# The restart: the service stops, its process goes, the service starts again.
say "restart: stopping the service and its process"
timeout 60 adb shell am stopservice -n "$PACKAGE/$CLASSES.CompanionService" >/dev/null 2>&1 || true
sleep 3
timeout 60 adb shell am kill "$PACKAGE" >/dev/null 2>&1 || true
sleep 2
if [ -n "$(app_pid)" ]; then
    # (still there: a stop that leaves no process at all)
    timeout 60 adb shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
    sleep 2
fi
if [ -n "$(app_pid)" ]; then
    say "FAIL the app's process does not end (pid $(app_pid))"
    result=1
fi
adb logcat -d > "$OUT/logcat-run1.txt" 2>/dev/null
app_log > "$OUT/app-log-run1.txt"
adb logcat -c
TOKEN2=$(new_token)
TOKENS="$TOKENS $TOKEN2"
start_service "$TOKEN2"
if ! wait_listening 30; then
    say "FAIL the service does not listen again within 30 s"; finish; exit 1
fi
PID2=$(app_pid)
say "listening again (pid $PID2, was $PID)"
if [ "$PID2" = "$PID" ]; then
    say "FAIL the restart kept the process (pid $PID)"
    result=1
fi
timeout 300 python3 -I "$HERE/ci/companion_client.py" --port "$PORT" --token "$TOKEN2" smoke-restart --out "$OUT" 2>&1 \
    | tee -a "$OUT/client.log"
rc=${PIPESTATUS[0]}
if [ "$rc" -ne 0 ]; then
    say "FAIL the reference client's restart run (exit $rc)"
    result=1
fi

# The fallback start, and the launcher's screen that takes no token.
TOKEN3=$(new_token)
TOKEN4=$(new_token)
TOKENS="$TOKENS $TOKEN3 $TOKEN4"
shell_start "$TOKEN3" > /dev/null
GOT=$(ping_until "$TOKEN3")
if echo "$GOT" | grep -q '"time"'; then
    say "ok   ShellStartActivity --es token: the token works"
else
    say "FAIL ShellStartActivity --es token: $(echo "$GOT" | head -c 300)"
    result=1
fi
timeout 60 adb shell am start -n "$PACKAGE/$CLASSES.MainActivity" --ez listen true --es token "$TOKEN4" 2>&1 | tr -d '\r' | grep -v -e "$TOKEN4"
sleep 5
GOT=$(ping_with "$TOKEN4")
if echo "$GOT" | grep -q '"unknown_token"'; then
    say "ok   MainActivity takes no token (unknown_token)"
else
    say "FAIL MainActivity took a token: $(echo "$GOT" | head -c 300)"
    result=1
fi

# One tap for a switch (capability optins.show): the shell opens the app at
# a switch, marked - and nothing is changed (the user taps it, or not).
timeout 60 adb shell am start -n "$PACKAGE/$CLASSES.ShellStartActivity" --es show_optin control > /dev/null 2>&1
sleep 3
GOT=$(ping_with "$TOKEN3")
if echo "$GOT" | grep -q '"control": *false'; then
    say "ok   ShellStartActivity --es show_optin control: shown, the switch still off"
else
    say "FAIL show_optin changed the switch or broke the session: $(echo "$GOT" | head -c 300)"
    result=1
fi
if app_log | grep -q "opened the switch control for the user"; then
    say "ok   show_optin: the app opened at the switch"
else
    say "FAIL show_optin: the app did not open at the switch"
    result=1
fi
timeout 30 adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true

# The ADB helpers from the installed APK (docs/HELPERS-IN-APK.md): the very
# command axross-android-buddy runs over `exec:` - the APK's SHA-256 checked
# in the same shell command, then app_process with the APK as CLASSPATH.
# Each helper's entry class is given a wrong version: only the helper's own
# code answers "ERROR version <its version>" (its classes loaded from the
# APK, CLASSPATH reached it). A wrong digest must not run it at all.
HELPER_VERSION=$(sed -n 's/^companion\.version=//p' "$HERE/../android/gradle.properties" | head -1)
APK_PATH=$(timeout 60 adb shell pm path "$PACKAGE" | tr -d '\r' | sed -n 's/^package://p' | grep '/base\.apk$' | head -1)
APK_SUM=$(timeout 60 adb shell sha256sum -- "$APK_PATH" 2>/dev/null | tr -d '\r' | cut -d' ' -f1)
helper_cmd() { # class digest [arguments]
    printf '[ "$(sha256sum -- '"'"'%s'"'"' 2>/dev/null || toybox sha256sum -- '"'"'%s'"'"' 2>/dev/null)" = '"'"'%s  %s'"'"' ] && CLASSPATH='"'"'%s'"'"' exec app_process / %s %s || echo ERROR companion-apk' \
        "$APK_PATH" "$APK_PATH" "$2" "$APK_PATH" "$APK_PATH" "$1" "${3:-version=0.0.0}"
}
if [ -z "$APK_PATH" ] || [ ${#APK_SUM} -ne 64 ]; then
    say "FAIL helpers from the APK: no APK path ($APK_PATH) or digest ($APK_SUM)"
    result=1
else
    want="ERROR version $HELPER_VERSION"
    for entry in audio.Main mirror.Main display.Main; do
        class="io.github.c0decave.axross.$entry"
        got=$(timeout 60 adb exec-out "$(helper_cmd "$class" "$APK_SUM")" < /dev/null 2>&1 | tr -d '\r')
        if printf '%s\n' "$got" | grep -qx "$want"; then
            say "ok   $entry runs from the installed APK ($want)"
        else
            say "FAIL $entry from the installed APK: $(printf '%s' "$got" | head -c 400)"
            result=1
        fi
    done
    got=$(timeout 60 adb exec-out "$(helper_cmd io.github.c0decave.axross.mirror.Main 0000000000000000000000000000000000000000000000000000000000000000)" < /dev/null 2>&1 | tr -d '\r')
    if [ "$got" = "ERROR companion-apk" ]; then
        say "ok   a wrong APK digest: the helper is not run"
    else
        say "FAIL a wrong APK digest: $(printf '%s' "$got" | head -c 400)"
        result=1
    fi
    # the screen-off helper checks the APK's digest again itself before it
    # starts its guard from the APK: a digest that is not the APK's (passed
    # as apk_sha256=) - it says so and starts nothing
    WRONG=1111111111111111111111111111111111111111111111111111111111111111
    got=$(timeout 60 adb exec-out "$(helper_cmd io.github.c0decave.axross.display.Main "$APK_SUM" "version=$HELPER_VERSION apk_sha256=$WRONG")" < /dev/null 2>&1 | tr -d '\r')
    if printf '%s\n' "$got" | grep -qx "ERROR companion-apk"; then
        say "ok   display's own check of the APK before its guard"
    else
        say "FAIL display's own check of the APK: $(printf '%s' "$got" | head -c 400)"
        result=1
    fi
    # and the APK's right digest is taken: the helper hashes the APK itself
    # (as the shell), starts its guard from it and says READY; `quit` ends
    # it (the display was never turned off)
    got=$(printf 'quit\n' | timeout 30 adb exec-out "$(helper_cmd io.github.c0decave.axross.display.Main "$APK_SUM" "version=$HELPER_VERSION apk_sha256=$APK_SUM")" 2>&1 | tr -d '\r')
    if printf '%s\n' "$got" | grep -q "^READY 1 "; then
        say "ok   display takes the APK's right digest: $(printf '%s\n' "$got" | grep "^READY" | head -1)"
    else
        say "FAIL display with the APK's right digest: $(printf '%s' "$got" | head -c 400)"
        result=1
    fi
fi

# A real screen stream (the 0.4.1 encoder settings' review): the screen
# switch turned on through the app's own screen (show_optin screen, then a
# tap on it), the capture consent (PROJECT_MEDIA allowed for the app,
# ScreenCaptureActivity, Android's dialog tapped through where one shows),
# screen.start on a connection of its own (H.264, 640 px, 30 fps): the
# config and a key frame first, the picture repeated every 100 ms (at
# least 8 repeats in 1.2 s, no gap over 350 ms; Android repeats a picture
# about ten times, then a still screen sends nothing), no B slices, a key
# frame within 1.5 s of screen.keyframe and a change of the screen,
# screen.stop said "client".
# (the display awake: a screen that went off gives the capture nothing -
# run 48435705273 on API 34 saw no picture at all)
say "display before the stream: $(adb shell dumpsys power 2>/dev/null | tr -d '\r' | grep -m1 -o 'mWakefulness=[A-Za-z]*')"
timeout 30 adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
timeout 30 adb shell svc power stayon true >/dev/null 2>&1 || true
timeout 30 adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
timeout 30 adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
timeout 240 python3 -I "$HERE/ci/companion_client.py" --port "$PORT" --token "$TOKEN3" smoke-screen \
    --package "$PACKAGE" --out "$OUT" 2>&1 | tee -a "$OUT/client.log"
rc=${PIPESTATUS[0]}
if [ "$rc" -eq 0 ]; then
    say "ok   the screen stream: H.264 frames with the new encoder settings"
else
    say "FAIL the screen stream (exit $rc): $(grep '^FAIL' "$OUT/client.log" | tail -3 | tr '\n' ' ')"
    result=1
fi
[ -f "$OUT/screen-client.json" ] && annotate notice "screen stream (API $SDK)" "$OUT/screen-client.json"
# what the encoder took (its output format's latency): said, never failed on
ENC=$(app_log | grep -e "screen encoder" -e "low-latency encoder settings refused" | tail -3)
say "the encoder: ${ENC:-said nothing}"
annotate notice "screen encoder (API $SDK)" "${ENC:-the encoder said nothing}"
timeout 30 adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true

if [ "$(app_pid)" != "$PID2" ]; then
    say "FAIL the app's process died or was started again after the restart"
    result=1
fi
if all_logcat | grep -A5 "FATAL EXCEPTION" | grep -q "$PACKAGE"; then
    say "FAIL the app crashed"
    result=1
fi
# privacy: no message text and no number in the app's own lines
if all_app_log | grep -q -e "axross companion smoke" -e "$NUMBER" -e "${NUMBER#1}" -e 15550001234; then
    say "FAIL the app's log carries the text or the number"
    result=1
fi
for t in $TOKENS; do
    if all_app_log | grep -q -e "$t" -e "${t:0:16}"; then
        say "FAIL the app's log carries a token"
        result=1
    fi
done

# the idle stop is five minutes: not waited for; a clean stop is
adb shell am stopservice -n "$PACKAGE/$CLASSES.CompanionService" >/dev/null 2>&1 || true
finish
[ "$result" -eq 0 ] && say "PASS" || say "FAIL"
exit "$result"
