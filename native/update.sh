#!/usr/bin/env bash
# ./update.sh OPENSSL 3.5.11 — сменить версию библиотеки в versions.env.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
[ $# = 2 ] || { echo "использование: $0 OPENSSL|PROTOBUF|NCURSES|MOSH <версия>" >&2; exit 2; }
L=${1^^}; o="${L}_VERSION"; [ -n "${!o:-}" ] || { echo "нет такой библиотеки: $L" >&2; exit 2; }
declare "$o=$2"; url=$(expand "$L" URL); f="$WORK/dl/${url##*/}"
curl -sSfL -o "$f.part" "$url"; mv "$f.part" "$f"; sha=$(sha256sum "$f" | cut -d' ' -f1)
sed -i -e "s|^${L}_VERSION=.*|${L}_VERSION=$2|" -e "s|^${L}_SHA256=.*|${L}_SHA256=$sha|" "$HERE/versions.env"
echo "$L -> $2"; echo "SHA-256 $sha — сверьте с опубликованной автором, затем запустите ./build.sh"
