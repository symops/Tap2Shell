# Tap2Shell

An SSH client for Android. Written from scratch, with a feature set modelled on JuiceSSH 3.2.2. The code, icons and name are original; no third-party app code or resources were reused.
Author: Symo.

## Features

- Protocols: SSH (password, RSA and ED25519 keys, OpenSSH certificates, jump hosts), Mosh, Telnet, local shell.
- IPv6 and IPv4: IPv6 is tried first, with a quick fallback to the other addresses of the host. A connection can be limited to one of them.
- Custom DNS servers (plain DNS, unencrypted), if the system ones are not suitable.
- Port forwarding: local, remote, SOCKS. File transfer over SCP and SFTP. A transfer broken by a lost connection goes on from the same place. Files and copied pictures can be attached right in the terminal: the app uploads them and types the path, which suits programs such as Claude Code. SCP also works on servers without the SFTP program.
- Local shell with the permissions of the app or, through [Shizuku](https://shizuku.rikka.app/), with those of `adb shell`.
- Connections and groups, identities with keys, snippets, a home screen widget, `ssh://` links.
- SSH sessions and port forwards reconnect automatically after a dropped connection or a network change (can be turned off). The screen and history are kept, but the server starts a new shell. To keep programs running, use Mosh or turn on "Keep the session on the server" for the connection: the app then runs the shell in `tmux` (1.6 or later, must be installed on the server) and returns to it after a drop, a network change or a restart of the app. The tmux status line is hidden in these sessions; `tmux set status on` brings it back.
- Connection log: addresses, server version, host key, algorithms, login methods and errors, without passwords and keys. Open it from the ⋮ menu of a connection or of the terminal.
- Notifications when a program in a background session rings the bell or sends a message (OSC 9, OSC 777), and, on request, when it finishes or waits for an answer. They do not show the text or the host on the lock screen.
- Web links in the terminal: tap one to see the whole address, then open or copy it. This also works for addresses that a program has split over several lines.
- Search in the terminal history.
- 14 colour schemes and your own monospaced font from a TTF or OTF file.
- On tablets and unfolded phones the list of connections stays next to the open session.
- Import of hosts from `~/.ssh/config`: addresses, users, ports, jump hosts and port forwards. `Match` and `Include` are skipped.
- Customizable key panel: choose the keys and their order, add your own characters and commands.
- Export and import through a password-encrypted file.
- Keys that cannot be copied: in the Android Keystore of the phone (ECDSA P-256, in the security chip if there is one), with a fingerprint or the screen lock for each login if you wish, or on a FIDO2 security key over USB or NFC (`sk-ssh-ed25519`, `sk-ecdsa`; the server needs OpenSSH 8.2 or later). Such a key is not in a backup, so keep another way to log in.
- A message about new versions (off by default): once a day the app asks github.com for the number of the latest release.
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
| `terminal` | terminal; `vendor/termux` holds Termux sources, unmodified except for one line (see `update-termux.sh`) |
| `transport/api` | common protocol interface |
| `transport/fido` | FIDO2 security keys: CTAP2 over USB HID and NFC |
| `transport/{ssh,telnet,mosh,local,pty}` | one module per protocol, plus the shared PTY |
| `native` | builds OpenSSL, protobuf, ncurses and Mosh |
| `testbed` | test servers and test runners |

To add a protocol, create a module with a `TransportProvider` and add a line to the registry in `App.kt`.

See [BUILDING.md](BUILDING.md) for building, updating libraries and testing.

## License

© 2026 Symo. Released under the [GPL-3.0](LICENSE). Third-party licenses are listed in [NOTICE.md](NOTICE.md).
