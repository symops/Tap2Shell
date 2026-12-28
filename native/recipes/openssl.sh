# Для Mosh нужна только libcrypto (AES-128-OCB).
build() {
  unset CC CXX AR RANLIB CFLAGS CXXFLAGS   # Configure сам находит компилятор NDK по ANDROID_NDK_ROOT
  ./Configure $SSL -D__ANDROID_API__=$ANDROID_API no-shared no-tests no-apps no-docs no-engine no-module \
    no-legacy no-ssl3 no-comp no-dso --prefix="$PREFIX" --libdir=lib &&
  make -j"$JOBS" build_libs && make install_dev
}
