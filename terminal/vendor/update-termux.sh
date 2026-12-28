#!/usr/bin/env bash
# Update the Termux terminal emulator (Apache-2.0): ./update-termux.sh [commit]
# Files are copied unmodified, except TerminalSession.java and JNI.java, replaced by src/main/java/com/termux/terminal/TerminalSession.java.
set -euo pipefail
cd "$(dirname "$0")"; REV=${1:-$(cat REVISION)}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
git -C "$T" init -q; git -C "$T" fetch -q --depth 1 https://github.com/termux/termux-app.git "$REV"; git -C "$T" checkout -q FETCH_HEAD
rm -rf termux; mkdir -p termux/java termux/res
cp -r "$T"/terminal-emulator/src/main/java/. "$T"/terminal-view/src/main/java/. termux/java/
cp -r "$T"/terminal-view/src/main/res/. termux/res/
rm termux/java/com/termux/terminal/{TerminalSession,JNI}.java
git -C "$T" rev-parse HEAD > REVISION; echo "Termux: $(cat REVISION)"
