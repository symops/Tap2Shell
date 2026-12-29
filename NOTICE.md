# Third-party components

| Component | License | Used in |
|---|---|---|
| Mosh | GPL-3.0 (with an OpenSSL exception) | `libmosh-client.so`, a separate program inside the APK |
| OpenSSL | Apache-2.0 | inside `libmosh-client.so` |
| protobuf | BSD-3-Clause | inside `libmosh-client.so` |
| ncurses | MIT-style (X11) | inside `libmosh-client.so` |
| Termux terminal-emulator, terminal-view | Apache-2.0 | `terminal/vendor` |
| JSch (mwiede) | BSD-3-Clause | SSH and SFTP |
| Shizuku API | MIT | local shell with ADB permissions |
| Bouncy Castle | MIT-style | SSH algorithms |
| AndroidX, Jetpack Compose, Kotlin | Apache-2.0 | the app |

Anyone distributing the APK must comply with the GPL-3.0 for Mosh: include the license text and provide access to the source code. The build recipe is in `native/`.
