build() {
  export PROTOC=$HOST/bin/protoc CPPFLAGS="-I$PREFIX/include -I$PREFIX/include/ncursesw"
  export LDFLAGS="-L$PREFIX/lib -static-libstdc++ -Wl,-z,max-page-size=16384" LIBS="-llog"
  ./configure --host=$TRIPLE --build=x86_64-pc-linux-gnu --prefix="$PREFIX" --disable-server --enable-client \
    --with-crypto-library=openssl &&
  make -j"$JOBS" && make install
}
