# Terminal descriptions are compiled into the library: Android has no terminfo directory.
build() {
  ./configure --host=$TRIPLE --build=x86_64-pc-linux-gnu --prefix="$PREFIX" --without-shared --with-normal --without-debug \
    --without-ada --without-cxx --without-cxx-binding --without-manpages --without-progs --without-tests --enable-widec \
    --disable-stripping --disable-database --with-fallbacks=xterm-256color,xterm,vt100,linux,screen-256color,dumb \
    --with-tic-path=/usr/bin/tic --with-infocmp-path=/usr/bin/infocmp \
    --enable-pc-files --with-pkg-config-libdir="$PREFIX/lib/pkgconfig" ac_cv_header_locale_h=yes &&
  make -j"$JOBS" libs && make install.libs install.includes
}
