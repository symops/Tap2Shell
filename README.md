# Tap2Shell

An SSH client for Android. Written from scratch, with a feature set modelled on JuiceSSH 3.2.2. The code, icons and name are original; no third-party app code or resources were reused.
Author: Symo.

## Features

- Protocols: SSH (password, RSA and ED25519 keys, jump hosts), Mosh, Telnet, local shell.
- IPv6 and IPv4: IPv6 is tried first, with a quick fallback to the other addresses of the host. A connection can be limited to one of them.
- Custom DNS servers (plain DNS, unencrypted), if the system ones are not suitable.
- Port forwarding: local, remote, SOCKS. File transfer over SCP and SFTP. Files and copied pictures can be attached right in the terminal: the app uploads them and types the path, which suits programs such as Claude Code. SCP also works on servers without the SFTP program.
- Local shell with the permissions of the app or, through [Shizuku](https://shizuku.rikka.app/), with those of `adb shell`.
- Connections and groups, identities with keys, snippets, a home screen widget, `ssh://` links.
- SSH sessions and port forwards reconnect automatically after a dropped connection or a network change (can be turned off). The screen and history are kept, but the server starts a new shell: use Mosh or `tmux` to keep programs running.
- Connection log: addresses, server version, host key, algorithms, login methods and errors, without passwords and keys. Open it from the ⋮ menu of a connection or of the terminal.
- Search in the terminal history.
- Customizable key panel: choose the keys and their order, add your own characters and commands.
- Export and import through a password-encrypted file.
- Secrets are encrypted with a key from the Android Keystore. The app can be locked with a PIN or the device lock.
- Screenshots and screen recording are blocked (on by default).
- The preview in the list of recent apps is hidden (on by default), even if screenshots are allowed.
- All content is hidden from accessibility services (on by default). Turn this off to use TalkBack.
- Terminal text is not exposed to accessibility services by default. The "Read terminal aloud" switch enables it for TalkBack.
- A warning about enabled services that can read the screen (on by default). With full hiding on it is only a short note at the bottom of the screen; with hiding off it is a dialog with a choice. Trusted services are remembered.

## Using the terminal

Tapping the terminal does not open the keyboard. Only the ⌨ icon does:

- on the key panel, if the panel is visible and contains ⌨;
- otherwise on the top bar, if it is enabled;
- if ⌨ is not visible anywhere, tap the terminal: ⌨ and ⋮ appear in the top right corner for 3 seconds.

The top bar is hidden by default and can be enabled in the settings. Without it, search, paste, snippets, other sessions and disconnect are in the ⋮ menu. You can also paste with a long press, or with the Paste key if you add it to the key panel.

After a normal exit (`exit`, Ctrl+D) the app returns to the main menu; the finished session stays in the list, so its output can still be read (one per connection, the latest). After a dropped connection or an error the terminal stays open, so that the message can be read.

## Backup

Settings → export or import. The `.t2s` file contains connections, identities with passwords and keys, groups, snippets, port forwards, host keys and general settings. The PIN and security settings are not included. The file is encrypted with AES-256-GCM using a key derived from the password (PBKDF2-SHA256, 600,000 iterations). A forgotten password cannot be recovered.

## Languages

English, Русский, Українська, Беларуская, Deutsch, Français, Español, Italiano, Português (Brasil), Polski, Nederlands, Türkçe, Bahasa Indonesia, Tiếng Việt, 中文(简体), 日本語, 한국어. The system language is used by default, with English as the fallback. Another language can be selected in the interface section of the settings and, on Android 13 and later, in the system app language settings.

## Compatibility

Android 8.0 and later. Legacy SSH algorithms are off by default and are enabled per connection. SSH-1 is not supported.

## Modules

| Directory | Purpose |
|---|---|
| `app` | user interface, sessions, protection |
| `data` | database, encryption, settings |
| `terminal` | terminal; `vendor/termux` holds unmodified Termux sources |
| `transport/api` | common protocol interface |
| `transport/{ssh,telnet,mosh,local,pty}` | one module per protocol, plus the shared PTY |
| `native` | builds OpenSSL, protobuf, ncurses and Mosh |
| `testbed` | test servers and test runners |

To add a protocol, create a module with a `TransportProvider` and add a line to the registry in `App.kt`.

See [BUILDING.md](BUILDING.md) for building, updating libraries and testing.

## License

© 2026 Symo. Released under the [GPL-3.0](LICENSE). Third-party licenses are listed in [NOTICE.md](NOTICE.md).
