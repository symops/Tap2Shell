# Shared functions, sourced by build.sh and update.sh.
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
source "$HERE/versions.env"
SDK=${ANDROID_HOME:-/srv/android/sdk}
WORK=${TAP2SHELL_NATIVE_WORK:-$HERE/build}
OUT=$HERE/../transport/mosh/src/main/jniLibs
JOBS=${JOBS:-$(( $(nproc) / 3 + 1 ))}
mkdir -p "$WORK/dl"

expand() { # expand OPENSSL URL -> the value with the version filled in
  local v="$1_VERSION" t="$1_$2"; echo "${!t//'${VERSION}'/${!v}}"
}
fetch() { # download an archive and verify its SHA-256; prints the path
  local url file sha="$1_SHA256"; url=$(expand "$1" URL); file="$WORK/dl/${url##*/}"
  [ -f "$file" ] || curl -sSfL -o "$file" "$url"
  echo "${!sha}  $file" | sha256sum -c --quiet >&2 || { echo "SHA-256 mismatch: $file" >&2; return 1; }
  echo "$file"
}
