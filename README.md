# Kemon developer setup

This repository currently contains two buildable skeletons for Kemon 1.0. Neither has product
features yet: there is no discovery, pairing, input injection, settings, account, cloud or
telemetry. The phone screen is intentionally empty and the desktop tray menu is a placeholder.

- `app/` — Android phone client: Kotlin + Jetpack Compose, package/application id `id.kemon`,
  minSdk 26 (Android 8.0).
- `agent/` — desktop agent: one Rust binary for Windows and Linux, with a tray icon whose menu
  has only **Start**, **Stop** and **Quit**.

The product spec is [SPEC.md](./SPEC.md). The scaffold ticket is issue #15.

## Prerequisites

Both builds need a JDK 17+ (the Android build uses JDK 17 language level) and the Android SDK:

- Android SDK Platform 36 and Build Tools 36.0.0 (install through Android Studio's SDK Manager).
- Set `ANDROID_HOME` to the SDK directory, or create `local.properties` in the repository root containing
  `sdk.dir=/path/to/Android/Sdk` (`sdk.dir=C:\\...` on Windows). `local.properties` is gitignored.
- An emulator or device running API 26 or newer to actually launch the app.

The agent additionally needs a stable Rust toolchain (edition 2021; `rustup` is the usual way).
On Linux, a D-Bus session bus is required for the tray icon.

No CI is configured for this ticket.

## Android app

From the repository root:

```sh
./gradlew :app:assembleDebug      # Windows: gradlew.bat :app:assembleDebug
./gradlew :app:installDebug       # builds and installs on a connected device/emulator
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Launch **Kemon** from the
device's app drawer; it opens to an empty Compose screen. To check a connected device:

```sh
adb devices
```

The application id is `id.kemon` (verifiable with `aapt2 dump badging app-debug.apk`).

## Desktop agent

From the repository root:

```sh
cd agent
cargo build --release             # or `cargo run` for a debug build
```

The single binary is `agent/target/release/kemon-agent.exe` on Windows and
`agent/target/release/kemon-agent` on Linux. `Cargo.lock` is checked in for reproducibility.

Running the binary adds a tray icon with three entries:

| Entry | Behaviour in this skeleton |
| --- | --- |
| Start | No-op (the placeholder is already running); reserved for FR-10. |
| Stop | Removes the tray icon and exits the process. |
| Quit | Removes the tray icon and exits the process. |

The Linux tray uses the StatusNotifierItem (D-Bus) backend, so it works on both X11 and Wayland
without GTK development packages at build time. KDE shows the icon natively; GNOME needs the
"AppIndicator and KStatusNotifierItem Support" shell extension for the icon to be visible.

The agent is a user-level application per [ADR-0002](./docs/adr/0002-user-level-tray-agent-with-documented-uac-limitation.md),
so it cannot inject input into elevated windows or UAC prompts.

## Where feature work goes

The first P0 feature, FR-01 (mDNS discovery), replaces the empty Compose screen and adds the
agent's discovery advertisement. Tests are deliberately absent in this scaffold: the tray menu
and empty screen are placeholders that FR-01/FR-10 will replace, so the first real TDD seams
arrive with the first behaviour.
