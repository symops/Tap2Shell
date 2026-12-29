#!/usr/bin/env bash
# ./testbed/smoke-shizuku.sh <serial>: the ADB shell in the signed build (R8 can break the service that Shizuku starts by name). Run after smoke-release.sh, with Shizuku started.
set -uo pipefail
S=$1; P=com.symo.tap2shell; A="${ANDROID_HOME:-/srv/android/sdk}/platform-tools/adb -s $S"; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT; D=/data/data/$P/databases; M=/data/local/tmp/t2s-adb
$A shell am force-stop $P; sleep 1; for x in "" -wal -shm; do $A shell "test -f $D/tap2shell.db$x" && $A exec-out cat $D/tap2shell.db$x > "$W/a.db$x"; done
python3 -I - "$W/a.db" <<'P'
import sqlite3,sys
c=sqlite3.connect(sys.argv[1]); c.execute("delete from connections where name='adbsh'")
c.execute("insert into connections (name,type,host,port,moshCommand,backspaceCtrlH,agentForwarding,legacyAlgorithms,useCount,lastUsed) values ('adbsh','LOCAL','adb',0,'',0,0,0,0,0)"); c.commit(); c.execute('pragma wal_checkpoint(truncate)'); c.execute('pragma journal_mode=delete'); c.close()
P
$A push "$W/a.db" $M.db >/dev/null; $A shell "rm -f $D/*-wal $D/*-shm $M; cat $M.db > $D/tap2shell.db; rm $M.db"
tap() { local i c; for i in $(seq ${2:-15}); do $A shell 'uiautomator dump /sdcard/t2s.xml >/dev/null 2>&1; cat /sdcard/t2s.xml' > "$W/x" 2>/dev/null; c=$(python3 -I - "$W/x" "$1" <<'P'
import re,sys
s=open(sys.argv[1],errors='replace').read()
for m in re.finditer(r'<node [^>]*text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s):
    if m[1].lower()==sys.argv[2].lower(): x=list(map(int,m.groups()[1:])); print((x[0]+x[2])//2,(x[1]+x[3])//2); break
P
); [ -n "$c" ] && { $A shell input tap $c; return 0; }; sleep 0.5; done; echo "not on screen: $1"; return 1; }
$A shell am start -f 0x10800000 -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >/dev/null; sleep 3 # gives the Shizuku app the link to its server
$A shell am start -n $P/.MainActivity >/dev/null; sleep 4; tap adbsh || exit 1; tap "Allow all the time" 8; sleep 8
$A shell input text "id%s-u%s\>$M" && $A shell input keyevent ENTER; sleep 3; U=$($A shell cat $M 2>/dev/null | tr -d '\r'); $A shell rm -f $M
[ "$U" = 2000 ] && echo "release: ADB shell: OK" || { echo "release: ADB shell: FAILED ($U)"; $A exec-out screencap -p > /srv/android/smoke-shz-$S.png; exit 1; }
