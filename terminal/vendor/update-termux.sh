#!/usr/bin/env bash
# Update the Termux terminal emulator (Apache-2.0): ./update-termux.sh [commit]
# Files are copied unmodified, except TerminalSession.java and JNI.java, replaced by src/main/java/com/termux/terminal/TerminalSession.java,
# and one line in TerminalView.java: the keyboard must not learn what is typed. The class is final, so this cannot be done from outside.
set -euo pipefail
cd "$(dirname "$0")"; REV=${1:-$(cat REVISION)}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
git -C "$T" init -q; git -C "$T" fetch -q --depth 1 https://github.com/termux/termux-app.git "$REV"; git -C "$T" checkout -q FETCH_HEAD
rm -rf termux; mkdir -p termux/java termux/res
cp -r "$T"/terminal-emulator/src/main/java/. "$T"/terminal-view/src/main/java/. termux/java/
cp -r "$T"/terminal-view/src/main/res/. termux/res/
rm termux/java/com/termux/terminal/{TerminalSession,JNI}.java
V=termux/java/com/termux/view/TerminalView.java
sed -i 's/outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN;/outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; \/\/ changed by update-termux.sh/' $V
grep -q IME_FLAG_NO_PERSONALIZED_LEARNING $V || { echo "TerminalView.java has changed: the keyboard flag was not added" >&2; exit 1; }
git -C "$T" rev-parse HEAD > REVISION; echo "Termux: $(cat REVISION)"
