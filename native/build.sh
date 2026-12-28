#!/usr/bin/env bash
# Builds mosh-client and its dependencies for Android. ./build.sh [abi ...]
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
ORDER="openssl protobuf ncurses mosh"
declare -A DEPS=([openssl]="" [protobuf]="" [ncurses]="" [mosh]="openssl protobuf ncurses")
TC=$SDK/ndk/$NDK_VERSION/toolchains/llvm/prebuilt/linux-x86_64
[ -d "$TC" ] || { echo "NDK $NDK_VERSION not found in $SDK" >&2; exit 1; }

for l in $ORDER; do fetch "${l^^}" >/dev/null; done

stamp() { # fingerprint: version + recipe + fingerprints of the dependencies
  local U=${1^^} s; s="${U}_SHA256"
  { echo "${!s} $NDK_VERSION $ANDROID_API"; cat "$HERE/recipes/$1.sh"
    for d in ${DEPS[$1]}; do stamp "$d"; done; } | sha256sum | cut -d' ' -f1
}
one() ( # one <lib> <abi|host>
  set -euo pipefail
  LIB=$1 ABI=$2; U=${LIB^^}; PREFIX=$WORK/$ABI/prefix; MARK=$WORK/$ABI/$LIB.stamp; S=$(stamp "$LIB")
  [ "$(cat "$MARK" 2>/dev/null)" = "$S" ] && { echo "[$ABI] $LIB: unchanged"; exit 0; }
  DIR=$WORK/$ABI/$LIB; rm -rf "$DIR"; mkdir -p "$DIR" "$PREFIX"
  tar xf "$(fetch "$U")" -C "$DIR" --strip-components=1
  if [ "$ABI" != host ]; then
    case $ABI in
      arm64-v8a) TRIPLE=aarch64-linux-android; SSL=android-arm64;;
      armeabi-v7a) TRIPLE=armv7a-linux-androideabi; SSL=android-arm;;
      x86_64) TRIPLE=x86_64-linux-android; SSL=android-x86_64;;
      *) echo "unknown ABI $ABI" >&2; exit 1;;
    esac
    export PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$SDK/ndk/$NDK_VERSION
    export CC=$TC/bin/$TRIPLE$ANDROID_API-clang CXX=$TC/bin/$TRIPLE$ANDROID_API-clang++
    export AR=$TC/bin/llvm-ar RANLIB=$TC/bin/llvm-ranlib STRIP=$TC/bin/llvm-strip
    export CFLAGS="-O2 -fPIC -fstack-protector-strong" CXXFLAGS="-O2 -fPIC -fstack-protector-strong"
    export PKG_CONFIG_LIBDIR=$PREFIX/lib/pkgconfig
  fi
  HOST=$WORK/host/prefix
  source "$HERE/recipes/$LIB.sh"; cd "$DIR"
  echo "[$ABI] $LIB: building"
  if ! build >"$WORK/$ABI/$LIB.log" 2>&1; then echo "[$ABI] $LIB: FAILED, see $WORK/$ABI/$LIB.log" >&2; tail -25 "$WORK/$ABI/$LIB.log" >&2; exit 1; fi
  echo "$S" >"$MARK"
)
all() { local abi=$1 l; for l in $ORDER; do one "$l" "$abi" || return 1; done; }

one protobuf host   # protoc is needed on the build machine
pids=(); for a in ${@:-$ABIS}; do all "$a" & pids+=($!); done
rc=0; for p in "${pids[@]}"; do wait "$p" || rc=1; done; [ $rc = 0 ] || exit 1

for a in ${@:-$ABIS}; do
  mkdir -p "$OUT/$a"; "$TC/bin/llvm-strip" -o "$OUT/$a/libmosh-client.so" "$WORK/$a/prefix/bin/mosh-client"; chmod 755 "$OUT/$a/libmosh-client.so"
  # Android 15+: LOAD segments must be aligned to 16 KB
  if [ "$a" != armeabi-v7a ] && "$TC/bin/llvm-readelf" -lW "$OUT/$a/libmosh-client.so" | awk '$1=="LOAD"&&$NF!="0x4000"{e=1}END{exit !e}'; then echo "$a: not aligned to 16 KB" >&2; exit 1; fi
done
{ for l in $ORDER; do v="${l^^}_VERSION"; echo "$l=${!v}"; done; } >"$HERE/../transport/mosh/src/main/assets/native-versions.txt"
ls -l "$OUT"/*/libmosh-client.so
