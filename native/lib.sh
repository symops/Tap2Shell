# Общие функции; подключается из build.sh и update.sh.
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
source "$HERE/versions.env"
SDK=${ANDROID_HOME:-/srv/android/sdk}
WORK=${TAP2SHELL_NATIVE_WORK:-$HERE/build}
OUT=$HERE/../transport/mosh/src/main/jniLibs
JOBS=${JOBS:-$(( $(nproc) / 3 + 1 ))}
mkdir -p "$WORK/dl"

expand() { # expand OPENSSL URL -> значение с подставленной версией
  local v="$1_VERSION" t="$1_$2"; echo "${!t//'${VERSION}'/${!v}}"
}
fetch() { # скачать архив и проверить SHA-256; печатает путь
  local url file sha="$1_SHA256"; url=$(expand "$1" URL); file="$WORK/dl/${url##*/}"
  [ -f "$file" ] || curl -sSfL -o "$file" "$url"
  echo "${!sha}  $file" | sha256sum -c --quiet >&2 || { echo "SHA-256 не совпала: $file" >&2; return 1; }
  echo "$file"
}
