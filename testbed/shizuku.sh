#!/usr/bin/env bash
# ./testbed/shizuku.sh <serial> start <shizuku.apk> | stop: Shizuku with adb permissions on an emulator, for the ADB shell tests.
set -uo pipefail
A="${ANDROID_HOME:-/srv/android/sdk}/platform-tools/adb -s $1"; P=moe.shizuku.privileged.api
case $2 in
  start) [ -z "$($A shell pidof shizuku_server | tr -d "\r")" ] || { echo "already running"; exit 0; }
    $A shell pm path $P >/dev/null || $A install "$3" >/dev/null
    D=$($A shell pm path $P | head -1 | tr -d '\r' | sed 's/^package://; s/base.apk$//'); L=$($A shell "ls $D/lib/*/libshizuku.so" 2>/dev/null | tr -d '\r'); [ -n "$L" ] || L=$($A shell "find $D/lib -name libshizuku.so" | tr -d '\r' | head -1)
    $A shell "if [ \$(id -u) = 0 ]; then su 2000 $L; else $L; fi" | tail -1;;
  stop) $A shell "kill \$(pidof shizuku_server)";;
esac
