<div align="center">

<img src="app/src/main/ic_launcher-playstore.png" width="128" alt="Kemon app icon">

# Kemon

<p>Turn your Android phone into a wireless keyboard and touchpad for Windows and Linux — over your local Wi-Fi, with no account and no cloud.</p>

<p>
<img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0 or newer">
<img src="https://img.shields.io/badge/Windows-10%2F11-0078D6?logo=windows&logoColor=white" alt="Windows 10 or 11">
<img src="https://img.shields.io/badge/Linux-X11%20%2F%20Wayland-FCC624?logo=linux&logoColor=black" alt="Linux X11 or Wayland">
<a href="https://github.com/englr18/Kemon/releases/latest"><img src="https://img.shields.io/github/v/release/englr18/Kemon?logo=github" alt="Latest release"></a>
<a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="MIT license"></a>
</p>

</div>

## Contents

- [About](#about)
- [Features](#features)
- [Install](#install)
  - [System requirements](#system-requirements)
  - [Android](#android)
  - [Windows](#windows)
  - [Linux](#linux)
  - [First pairing](#first-pairing)
- [Verify your download](#verify-your-download)
  - [Checksums](#checksums)
  - [Android signing certificate](#android-signing-certificate)
  - [Antivirus false positives](#antivirus-false-positives)
  - [Updates](#updates)
- [How it works](#how-it-works)
- [Build from source](#build-from-source)
- [Contributing](#contributing)
- [License](#license)

## About

Kemon turns an Android phone into a keyboard and touchpad for a Windows
or Linux PC over local Wi-Fi. You can move the pointer, click, scroll,
drag, and type from the phone — no account, no cloud, no telemetry.

Kemon is free and MIT-licensed, and distributed through GitHub Releases
(see the latest-release badge above).

## Features

- **Touchpad** — pointer movement, left/right click, two-finger scroll
  and drag from the phone.
- **Keyboard** — Unicode text from the phone IME, special keys, and
  Ctrl/Alt/Shift/Win modifiers.
- **Pairing** — by QR code or six-digit code, confirmed on the PC, so
  only a device you approve can control it.
- **Automatic discovery** — PCs running the agent are found on your
  Wi-Fi automatically, with manual connection (IP address and port) as a
  fallback when discovery is blocked.
- **Automatic reconnect** — the Phone reconnects to a paired PC when it
  comes back.
- **Paired-device management** — list, rename and revoke paired devices
  from both the Phone and the PC.
- **Desktop agent in the system tray** — the Windows/Linux agent runs in
  the background with a tray icon for pairing and status.

## Install

### System requirements

- **Windows**: Windows 10 or 11, x86_64. No Visual C++ Redistributable is
  needed (the exe is built with a static CRT). The agent runs unelevated —
  no UAC prompt is expected, and it cannot inject input into elevated
  windows (see the limitation under [How it works](#how-it-works) below).
- **Linux**: x86_64 with glibc ≥ 2.35 (Ubuntu 22.04+, Debian 12+, Fedora 36+,
  Arch, openSUSE; RHEL/Rocky/AlmaLinux 9 ship glibc 2.34 and are not
  supported). Needs `libxkbcommon.so.0` and a D-Bus session bus for the
  tray icon.
- **Android**: Android 8.0 (API 26) or newer.

Downloads are published as GitHub Releases (see the latest-release badge
above). Each Release carries exactly these assets (described by pattern;
the Release notes link the files for that version):

- `kemon-agent-<version>-windows-x86_64.exe` — Windows desktop agent
- `kemon-agent-<version>-linux-x86_64.tar.gz` — Linux desktop agent tarball
- `kemon-phone-<version>-android.apk` — Android Phone app
- `kemon-<version>-sha256sums.txt` — SHA-256 checksums for the three files above

### Android

Download `kemon-phone-<version>-android.apk` to your phone and open it to
sideload. Android will ask you to allow installs from the browser or file
manager you downloaded it with (Settings → *Install unknown apps*) — allow
it for that source, then install. Google Play Protect will likely warn
about installing an app from outside the Play Store; that warning is
expected for a sideloaded app — choose **Install anyway** if you trust the
download.

### Windows

Download `kemon-agent-<version>-windows-x86_64.exe`, verify it (below), and
double-click it. The exe is unsigned and has no console window: it runs in
the system tray with no terminal output, so look for the tray icon, not a
window. On first run, allow the Windows Firewall prompt on **private**
networks — if you block it, the Phone cannot reach the agent and it will
appear silently unreachable.

Because the exe is unsigned, Windows SmartScreen is expected behavior (the
exact wording varies by Windows version): choose **More info**, then
**Run anyway**. Your browser may likewise flag the download as uncommon;
download only from the official Releases page above.

Verify the download with PowerShell:

```powershell
Get-FileHash .\kemon-agent-<version>-windows-x86_64.exe -Algorithm SHA256
```

Compare the result with the matching line in `kemon-<version>-sha256sums.txt`.

To upgrade, quit the agent, replace the old exe with the new one, and start
it again — do not keep two versions side by side.

### Linux

Download `kemon-agent-<version>-linux-x86_64.tar.gz`, verify it (below),
and extract it — the tarball extracts into a
`kemon-agent-<version>-linux-x86_64/` directory. Install from inside that
directory (the same steps as the `README.txt` inside the tarball):

```sh
mkdir -p ~/.local/bin ~/.local/share/applications \
         ~/.local/share/icons/hicolor/512x512/apps
cp kemon-agent kemon-launch ~/.local/bin/
chmod +x ~/.local/bin/kemon-agent ~/.local/bin/kemon-launch
cp kemon.desktop ~/.local/share/applications/
cp kemon.png ~/.local/share/icons/hicolor/512x512/apps/kemon.png
```

That puts a Kemon entry in your app grid; start it from there (on GNOME the
tray icon additionally needs the "AppIndicator and KStatusNotifierItem
Support" shell extension — without it, the app-grid entry opens the same
status page). If `libxkbcommon.so.0` is missing, install it with your
package manager: Debian/Ubuntu `sudo apt install libxkbcommon0`, Fedora
`sudo dnf install libxkbcommon`, Arch `sudo pacman -S libxkbcommon`,
openSUSE `sudo zypper install libxkbcommon0`. On Wayland, approve the
one-time RemoteDesktop portal consent dialog when the agent asks; denying
or revoking it stops input injection until you re-approve it (the tray's
**Request input permission again** or the Setup help page). The `uinput`
fallback is opt-in only — see the tarball `README.txt`.

Verify the download in the directory containing the tarball and the
checksums file:

```sh
sha256sum -c kemon-<version>-sha256sums.txt
```

To upgrade, quit the agent, copy the new `kemon-agent` over the old one
(redo the other `cp` steps if the launcher, desktop entry, or icon
changed), remove any other copies you may have left, and start it again.
To uninstall, quit the agent and remove the files copied above:

```sh
rm ~/.local/bin/kemon-agent ~/.local/bin/kemon-launch \
   ~/.local/share/applications/kemon.desktop \
   ~/.local/share/icons/hicolor/512x512/apps/kemon.png
```

### First pairing

Install both sides, put the Phone and the PC on the same Wi-Fi, and follow
the pairing flow in the app to pair them.

## Verify your download

### Checksums

`kemon-<version>-sha256sums.txt` is an integrity check against corruption
in transit: it proves the file you downloaded is byte-for-byte the file
the build produced. It is not a signature and proves nothing about who
built it — the public CI workflow run attached to each Release is the
provenance record.

Use the Windows or Linux verification commands in the install steps above
to compare your download with that file.

### Android signing certificate

Every release APK is signed with the same permanent key, for the life of
the app. Its SHA-256 certificate fingerprint is:

```
FD:77:57:06:FD:A6:85:D8:E4:F8:6D:9B:A2:FC:D7:81:6C:BA:CD:9C:58:94:C7:B9:B9:E1:A2:74:35:24:80:44
```

Power users can check a downloaded APK against it with
`apksigner verify --print-certs`. Installing a new release over the old one keeps your
pairings; when updating an existing install, Android refuses an APK signed
with any other key — which is how you know it does not come from us.

### Antivirus false positives

The Windows exe is unsigned, and an unsigned tray app that injects
keyboard/mouse input can look suspicious to antivirus scanners. If a
scanner blocks a download whose hash verifies (above), report it to the
scanner vendor as a false positive. Never disable your antivirus or add
exclusions as a normal install step.

### Updates

There is no auto-update in 1.0. Update manually: on the desktop, download
the new Release and replace the old files (above); on the Phone, install the new APK over the old one.

## How it works

The Phone and the PC must be on the same Wi-Fi/subnet. Pairing binds the
Phone's device identity to the PC, the connection between a paired Phone
and the PC is encrypted, and there is no internet relay — nothing goes
through a cloud server. If a router blocks automatic discovery, you can
connect manually by the PC's local IP address and port instead (the agent
port is `47840` by default; find the PC's address with `ipconfig` on
Windows or `ip a` on Linux); pairing works the same way. See [docs/protocol/pairing.md](./docs/protocol/pairing.md)
for the pairing protocol.

The desktop agent runs in the system tray and shows its status there
(waiting, pairing, connected, paused, or input unavailable — the state is
always also in the text; hovering shows the PC name and port). From the
tray you can show a pairing code, confirm a pairing (the one explicit PC
confirmation both pairing flows require), open the localhost-only
paired-devices page (list, rename and revoke devices; it is served on
127.0.0.1 only, never LAN-reachable), open Setup help, pause/resume, and
quit. On GNOME without a visible tray icon, the app-grid entry starts the
agent if needed and opens the same status page.

Limitations, plainly:

- Router AP isolation blocks client-to-client traffic, so the Phone and
  PC cannot reach each other on such a network.
- The agent is a user-level background app, so it cannot inject input
  into elevated Windows windows or UAC prompts.
- The Windows exe is unsigned, so SmartScreen warnings are expected
  behavior (see [Windows](#windows) above).

On Linux, input goes through XTest on X11 and the XDG RemoteDesktop
portal on Wayland; the `uinput` fallback is opt-in only (see the tarball
`README.txt`).

## Build from source

Both builds need a JDK 17+ (the Android build uses JDK 17 language level) and the Android SDK:

- Android SDK Platform 36 and Build Tools 36.0.0 (install through Android Studio's SDK Manager).
- Set `ANDROID_HOME` to the SDK directory, or create `local.properties` in the repository root containing
  `sdk.dir=/path/to/Android/Sdk` (`sdk.dir=C:\\...` on Windows). `local.properties` is gitignored.
- An emulator or device running API 26 or newer to actually launch the app.

The agent additionally needs a stable Rust toolchain (edition 2021; `rustup` is the usual way).
On Linux, a D-Bus session bus is required for the tray icon.

Android app, from the repository root:

```sh
./gradlew :app:assembleDebug      # Windows: gradlew.bat :app:assembleDebug
./gradlew :app:installDebug       # builds and installs on a connected device/emulator
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Launch **Kemon** from the
device's app drawer; the Devices screen lists PCs running the agent on the same network (usually
within five seconds) with their online/offline status. Unit tests run with
`./gradlew :app:testDebugUnitTest`. To check a connected device:

```sh
adb devices
```

The application id is `id.kemon` (verifiable with `aapt2 dump badging app-debug.apk`).

Rust agent, from the repository root:

```sh
cd agent
cargo build --release             # or `cargo run` for a debug build
```

The single binary is `agent/target/release/kemon-agent.exe` on Windows and
`agent/target/release/kemon-agent` on Linux. `Cargo.lock` is checked in for reproducibility.
Unit tests run with `cargo test` in `agent/`.

The agent advertises itself on the local network, runs a TLS control
server for pairing, and has a tray icon for the pairing actions. For
design detail, see [DESIGN.md](./DESIGN.md).

## Contributing

Bug reports and feature requests: please use the GitHub issue templates
([bug report](./.github/ISSUE_TEMPLATE/bug_report.yml),
[feature request](./.github/ISSUE_TEMPLATE/feature_request.yml)).

For security vulnerabilities, please do not open a public issue — see
[SECURITY.md](./SECURITY.md) for how to report privately.

## License

MIT — see [LICENSE](./LICENSE). Third-party license notices for the
shipped binaries are in [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md).
