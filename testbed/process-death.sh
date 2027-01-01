#!/usr/bin/env bash
# ./testbed/process-death.sh <serial> <apk>: the system kills the process in the background; an unfinished identity must come back, and its password must not be readable in the saved state.
# Works on the signed build. Needs an emulator with adb root. Removes the app and its data!
set -uo pipefail
S=$1; APK=$2; P=com.symo.tap2shell; A="${ANDROID_HOME:-/srv/android/sdk}/platform-tools/adb -s $S"; X=$(mktemp); trap 'rm -f "$X"' EXIT
dump() { $A shell 'rm -f /sdcard/t2s.xml; uiautomator dump /sdcard/t2s.xml >/dev/null 2>&1; cat /sdcard/t2s.xml 2>/dev/null' > "$X"; }
# at <text>: center of the last element with this text or description
at() { python3 -I - "$X" "$1" <<'Q'
import re,sys
s=open(sys.argv[1],errors='replace').read(); r=None
for m in re.finditer(r'<node [^>]*>',s):
    n=m[0]; b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
    if b and (f'text="{sys.argv[2]}"' in n or f'content-desc="{sys.argv[2]}"' in n): x=list(map(int,b.groups())); r=((x[0]+x[2])//2,(x[1]+x[3])//2)
if r: print(*r)
Q
}
tap() { local c; for _ in $(seq 15); do dump; c=$(at "$1"); [ -n "$c" ] && { $A shell input tap $c; sleep 1; return 0; }; sleep 0.5; done; echo "not on screen: $1"; exit 1; }
$A root >/dev/null; sleep 2; $A wait-for-device; $A uninstall $P >/dev/null 2>&1; $A install -g "$APK" >/dev/null || exit 1
$A shell cmd locale set-app-locales $P --locales en >/dev/null 2>&1; D=/data/data/$P
$A shell "mkdir -p $D/shared_prefs; echo '<map><boolean name=\"noA11y\" value=\"false\" /></map>' > $D/shared_prefs/settings.xml; chown -R \$(stat -c %u:%g $D) $D/shared_prefs; chmod 771 $D/shared_prefs; chmod 660 $D/shared_prefs/settings.xml; restorecon -R $D/shared_prefs"
$A shell am start -n $P/.MainActivity >/dev/null; sleep 6
tap Identities; tap Add; tap Name; $A shell input text drafted; tap "User name"; $A shell input text someone; tap Password; $A shell input text w0rd-w0rd; sleep 1
old=$($A shell pidof $P | tr -d '\r'); $A shell input keyevent HOME; sleep 3; $A shell am kill $P; sleep 2; [ -n "$($A shell pidof $P)" ] && $A shell kill -9 $old; sleep 2; now=$($A shell pidof $P | tr -d '\r')
[ -z "$now" ] || { echo "process death: the process $old is still alive ($now)"; exit 1; }
$A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $P/.MainActivity >/dev/null; sleep 6; dump
for t in drafted someone; do grep -q "text=\"$t\"" "$X" || { echo "process death: FAILED, $t is lost"; grep -o 'text="[^"]\+"' "$X" | head; exit 1; }; done
grep -q 'text="•••••••••"' "$X" || { echo "process death: FAILED, the password is lost"; exit 1; }
echo "process death: OK (process $old is gone, the form is back)"
