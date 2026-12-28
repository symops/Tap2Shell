#!/usr/bin/env bash
# Test servers: ./matrix.sh up|down|list. Ports on 127.0.0.1 only; touches only the t2s-* containers.
# name image base-port (ssh=+0 dropbear=+1 telnet=+2 ssh1=+3, mosh UDP=+4)
set -uo pipefail
cd "$(dirname "$0")"
M="lenny debian/eol:lenny 42000
wheezy debian/eol:wheezy 42010
jessie debian/eol:jessie 42020
stretch debian/eol:stretch 42030
buster debian/eol:buster 42040
bullseye debian:bullseye 42050
bookworm debian:bookworm 42060
trixie debian:trixie 42070"
case ${1:-} in
  up) [ -f key ] || { ssh-keygen -q -t rsa -b 2048 -m PEM -N '' -C t2s-test -f key; cp key.pub keys.pub; ssh-keygen -q -t ed25519 -N '' -C t2s-test -f key_ed; cat key_ed.pub >> keys.pub; }
    while read -r n img p; do ( docker build -q --build-arg BASE="$img" -t "t2s-$n" . >"/srv/android/t2s-$n.log" 2>&1 || { echo "$n: image build failed"; exit; }
      docker rm -f "t2s-$n" >/dev/null 2>&1
      docker run -d --name "t2s-$n" --ulimit nofile=1024:4096 -p "127.0.0.1:$p:22" -p "127.0.0.1:$((p+1)):2222" -p "127.0.0.1:$((p+2)):23" -p "127.0.0.1:$((p+3)):2201" -p "127.0.0.1:$((p+4)):$((p+4))/udp" "t2s-$n" >/dev/null && echo "$n: started" ) & done <<<"$M"; wait;;
  down) while read -r n _; do docker rm -f "t2s-$n" >/dev/null 2>&1; done <<<"$M";;
  list) while read -r n _ p; do echo "== $n $p"; docker logs "t2s-$n" 2>&1 | grep -vE '^$|usage' | head -6; done <<<"$M";;
  *) echo "$0 up|down|list"; exit 2;;
esac
