# Сторонние компоненты

| Компонент | Лицензия | Где используется |
|---|---|---|
| Mosh | GPL-3.0 (с исключением для OpenSSL) | `libmosh-client.so`, отдельная программа внутри APK |
| OpenSSL | Apache-2.0 | внутри `libmosh-client.so` |
| protobuf | BSD-3-Clause | внутри `libmosh-client.so` |
| ncurses | MIT-подобная (X11) | внутри `libmosh-client.so` |
| Termux terminal-emulator, terminal-view | Apache-2.0 | `terminal/vendor` |
| JSch (mwiede) | BSD-3-Clause | SSH и SFTP |
| Bouncy Castle | MIT-подобная | алгоритмы SSH |
| AndroidX, Jetpack Compose, Kotlin | Apache-2.0 | приложение |

При распространении APK нужно выполнять условия GPL-3.0 для Mosh: приложить текст лицензии и дать доступ к исходному коду. Рецепт сборки лежит в `native/`.
