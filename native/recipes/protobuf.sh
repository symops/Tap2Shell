build() {
  local args=(-G Ninja -S cmake -B out -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib
    -Dprotobuf_BUILD_TESTS=OFF -Dprotobuf_WITH_ZLIB=OFF -DBUILD_SHARED_LIBS=OFF -DCMAKE_POLICY_VERSION_MINIMUM=3.5)
  [ "$ABI" = host ] || args+=(-Dprotobuf_BUILD_PROTOC_BINARIES=OFF -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="$ANDROID_API"
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake")
  cmake "${args[@]}" && ninja -C out -j"$JOBS" install
}
