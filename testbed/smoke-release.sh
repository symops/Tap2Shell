#!/usr/bin/env bash
# ./testbed/smoke-release.sh <serial> <apk> [port]: SSH login in the signed build (R8 can break JSch).
set -uo pipefail
S=$1; APK=$2; PORT=${3:-42070}; P=com.symo.tap2shell; A="${ANDROID_HOME:-/srv/android/sdk}/platform-tools/adb -s $S"; X=$(mktemp); trap 'rm -f "$X"' EXIT
dump() { $A shell 'uiautomator dump /sdcard/t2s.xml >/dev/null 2>&1; cat /sdcard/t2s.xml' > "$X"; }
# tap <text>: waits for an element and taps its center
tap() { local i c; for i in $(seq 20); do dump; c=$(python3 -I - "$X" "$1" <<'P'
import re,sys
s=open(sys.argv[1],errors='replace').read(); w=sys.argv[2]
for m in re.finditer(r'<node [^>]*>',s):
    n=m[0]; b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
    if b and (f'text="{w}"' in n or f'content-desc="{w}"' in n or (w=='EDIT' and 'EditText' in n)):
        x=list(map(int,b.groups())); print((x[0]+x[2])//2,(x[1]+x[3])//2); break
P
); [ -n "$c" ] && { $A shell input tap $c; return 0; }; sleep 0.5; done; echo "not on screen: $1"; grep -o 'text="[^"]\+"' "$X" | head; return 1; }
$A uninstall $P >/dev/null 2>&1; $A install -g "$APK" >/dev/null || exit 1; $A logcat -c
$A shell cmd locale set-app-locales $P --locales en >/dev/null 2>&1 # the labels below are English; the choice outlives an uninstall
$A shell settings put global hide_error_dialogs 1
# By default the app is hidden from accessibility services, and so from uiautomator. Check that first,
# then turn the protection off in the settings (needs an emulator with adb root).
$A root >/dev/null; sleep 2; $A wait-for-device
$A shell am start -n $P/.MainActivity >/dev/null; for i in $(seq 40); do $A shell dumpsys window | grep -q "mCurrentFocus=.*$P/" && break; sleep 1; done; sleep 5
$A shell rm -f /sdcard/t2s.xml; dump; grep -q "text=\"Tap2Shell\"" "$X" && { echo "release: FAILED, the screen is visible to services by default"; exit 1; }; echo "hidden by default: OK"
$A shell "am force-stop $P; D=/data/data/$P; mkdir -p \$D/shared_prefs; echo '<map><boolean name=\"noA11y\" value=\"false\" /></map>' > \$D/shared_prefs/settings.xml; chown -R \$(stat -c %u:%g \$D) \$D/shared_prefs; chmod 771 \$D/shared_prefs; chmod 660 \$D/shared_prefs/settings.xml; restorecon -R \$D/shared_prefs"
$A shell am start -a android.intent.action.VIEW -d "ssh://tester@10.0.2.2:$PORT" $P/.MainActivity >/dev/null
# Look for the result on the server: uiautomator reads a screen with a blinking cursor unreliably.
C=$(docker ps --filter "publish=$PORT" --filter name=t2s- --format '{{.Names}}'); M=/tmp/t2s-smoke-$$
ok=1; tap Connect && tap Trust && tap EDIT && $A shell input text t2s-pass && tap OK && sleep 6 && $A shell input text "touch%s$M" && $A shell input keyevent ENTER &&
  for i in $(seq 20); do docker exec "$C" test -e "$M" && { ok=0; docker exec "$C" rm -f "$M"; break; }; sleep 1; done
$A logcat -d -s AndroidRuntime:E | grep -E 'FATAL|Exception' | head -5
[ $ok = 0 ] && echo "release: login and command: OK" || { echo "release: FAILED"; $A exec-out screencap -p > /srv/android/smoke-$S.png; }
exit $ok
