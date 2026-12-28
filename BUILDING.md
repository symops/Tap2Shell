# Building

Requires JDK 21 and the Android SDK (platform 37.2, build-tools 37.0.0). The native part also needs NDK 29.0.14206865. Set the SDK path in `local.properties`.

```sh
./gradlew :app:assembleDebug      # debug build
./gradlew :app:assembleRelease    # signed if keystore.properties exists
./gradlew :app:assembleRelease -PperAbi   # a separate APK for each architecture
```

`keystore.properties` contains `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. This file and `keys/release.jks` are ignored by git.
**Keep a backup of both:** without this key you cannot release an update that installs over the existing app.

# Updating libraries

**Java and Kotlin:** versions are in `gradle/libs.versions.toml`.

**OpenSSL, protobuf, ncurses, Mosh:** versions and SHA-256 sums are in `native/versions.env`:

```sh
native/update.sh OPENSSL 3.5.11   # download, record the version and checksum
native/build.sh                   # rebuild only what changed
```

Only Mosh uses OpenSSL. SSH runs on JSch and Bouncy Castle.

**Termux terminal:** `terminal/vendor/update-termux.sh`. Our changes are kept separately in `terminal/src`.

# Tests

```sh
./gradlew :transport:api:test :transport:ssh:test :transport:telnet:test :app:testDebugUnitTest   # no Android device needed
testbed/matrix.sh up                                   # servers from Debian 5 to 13
testbed/run.sh <serial> ProtocolMatrixTest             # protocols and their versions
testbed/run.sh <serial> UiTest                         # user interface
testbed/run.sh <serial> BackupTest                     # backup
testbed/run.sh <serial> SpyTest                        # protection against a real accessibility service
testbed/matrix.sh down
```

When a `UiTest` fails, a screenshot and the view hierarchy are saved to `/sdcard/Android/data/com.symo.tap2shell.debug/files`.

The Android 8 image crashes with a kernel panic on recent emulator versions. Adding `-feature -GLDMA … -qemu -m 3072` helps.

# Translations

Strings are in `app/src/main/res/values*/strings.xml`. English is the base (`values`); Indonesian is in `values-in`, the name Android uses for it. Add every new string to all languages: `./gradlew :app:testDebugUnitTest` checks completeness, placeholders and plural forms. To add a language, create a `values-<code>` directory and add a line to `Languages.kt`.
