#!/usr/bin/env bash
# ./testbed/run.sh <serial> [Class[#method]] [servers=…] installs the app and runs the automated tests.
set -uo pipefail
cd "$(dirname "$0")/.."; S=$1; C=${2:-}; V=${3:-}
A="${ANDROID_HOME:-/srv/android/sdk}/platform-tools/adb -s $S"
for f in app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk; do $A install -r -t "$f" >/dev/null || exit 1; done
$A shell "settings put global hide_error_dialogs 1; settings put global window_animation_scale 1; settings put system screen_off_timeout 1800000"
$A shell rm -rf /sdcard/Android/data/com.symo.tap2shell.debug/files
$A logcat -c
$A shell am instrument -w ${C:+-e class com.symo.tap2shell.$C} ${V:+-e ${V/=/ }} -e rsa "$(base64 -w0 testbed/key)" -e ed "$(base64 -w0 testbed/key_ed)" com.symo.tap2shell.debug.test/androidx.test.runner.AndroidJUnitRunner | tee /srv/android/t2s-$S.out
$A logcat -d -s T2S:I AndroidRuntime:E ActivityManager:E | grep -E 'T2S|FATAL|ANR|Exception' | cut -c1-700
$A shell 'ls /sdcard/Android/data/com.symo.tap2shell.debug/files/ 2>/dev/null'
grep -q '^OK (' /srv/android/t2s-$S.out
