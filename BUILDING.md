# Сборка

Нужны JDK 21 и Android SDK (platform 37.2, build-tools 37.0.0). Для нативной части — ещё NDK 29.0.14206865. Путь к SDK задаётся в `local.properties`.

```sh
./gradlew :app:assembleDebug      # отладочная
./gradlew :app:assembleRelease    # подписывается, если есть keystore.properties
```

`keystore.properties`: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Файл и `keys/release.jks` в git не попадают.
**Сохраните их копию:** без этого ключа нельзя выпустить обновление поверх установленного приложения.

# Обновление библиотек

**Java и Kotlin** — версии в `gradle/libs.versions.toml`.

**OpenSSL, protobuf, ncurses, Mosh** — версии и SHA-256 в `native/versions.env`:

```sh
native/update.sh OPENSSL 3.5.11   # скачать, записать версию и контрольную сумму
native/build.sh                   # пересобрать только то, что изменилось
```

OpenSSL использует только Mosh. SSH работает на JSch и Bouncy Castle.

**Терминал Termux** — `terminal/vendor/update-termux.sh`. Наши изменения лежат отдельно, в `terminal/src`.

# Тесты

```sh
./gradlew :transport:api:test :transport:ssh:test :transport:telnet:test :app:testDebugUnitTest   # без Android
testbed/matrix.sh up                                   # серверы от Debian 5 до 13
testbed/run.sh <serial> ProtocolMatrixTest             # протоколы и их версии
testbed/run.sh <serial> UiTest                         # интерфейс
testbed/run.sh <serial> BackupTest                     # резервная копия
testbed/run.sh <serial> SpyTest                        # защита против настоящей службы спец. возможностей
testbed/matrix.sh down
```

При сбое `UiTest` снимок и дерево экрана остаются в `/sdcard/Android/data/com.symo.tap2shell.debug/files`.

Эмулятор Android 8 на новых версиях эмулятора падает с Kernel panic. Помогает `-feature -GLDMA … -qemu -m 3072`.

## Переводы

Строки лежат в `app/src/main/res/values*/strings.xml`, английский — основной (`values`), индонезийский — в `values-in` (так его называет Android). Новую строку нужно добавить во все языки: полноту, подстановки и формы числа проверяет `./gradlew :app:testDebugUnitTest`. Новый язык — это каталог `values-<код>` и строка в `Languages.kt`.
