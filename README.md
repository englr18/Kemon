# Kemon developer setup

This repository contains the Kemon 1.0 Phone app and desktop agent. FR-01 (mDNS device
discovery), FR-02 (manual connection by IP address and port) and FR-03 (Pairing) are
implemented, along with input injection on Windows (`SendInput`) and Linux (XTest on X11,
portal EIS on Wayland; FR-12). Settings beyond paired-device management, account, cloud and
telemetry are not.

- `app/` — Android Phone app: Kotlin + Jetpack Compose, package/application id `id.kemon`,
  minSdk 26 (Android 8.0). The device list discovers running agents via DNS-SD and a Phone can
  pair by scanning the PC's QR code or entering its six-digit code.
- `agent/` — desktop agent: one Rust binary for Windows and Linux. It advertises itself over
  mDNS, runs a TLS 1.3 control server for Pairing, and has a tray icon for the pairing actions.

The product spec is [SPEC.md](./SPEC.md); the cross-platform pairing wire format and
Verification Value algorithm are in [docs/protocol/pairing.md](./docs/protocol/pairing.md).
Discovery is issue #2; manual connection is issue #3; Pairing is issue #4; the scaffold is issue #15.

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
device's app drawer; the Devices screen lists PCs running the agent on the same network (usually
within five seconds) with their online/offline status. Unit tests run with
`./gradlew :app:testDebugUnitTest`. To check a connected device:

```sh
adb devices
```

The application id is `id.kemon` (verifiable with `aapt2 dump badging app-debug.apk`).

### Manual connection (FR-02)

Manual connection is the **documented fallback**, not the happy path: use it when a router blocks
mDNS/multicast and the PC does not appear in the device list. It changes *only* how the Phone finds
the PC — pairing is unchanged.

On the Phone: tap **Connect manually** under "Available on Wi-Fi", enter the PC's local IPv4 address
and the agent port (prefilled with `47840`), then tap **Connect**. The typed PC is validated purely
(numeric IPv4 literals and ports 1–65535 only — no hostname or DNS lookup), appears once in the
device list, and opens the same pairing flow as a discovered PC: pairing is opened on the PC from
the tray (`Show pairing code`), confirmed once, and completed with the six-digit code or QR.

On the PC, the address and port to type are found with `ipconfig` (Windows) or `ip a` (Linux); the
agent's port is `47840` by default and can be changed with `KEMON_PORT=<1-65535>` (invalid values
fall back to the default). The Phone and the PC must be on the same subnet: the agent binds the
machine's local network interfaces (`0.0.0.0` — every local interface; see
[docs/protocol/pairing.md](./docs/protocol/pairing.md)), and there is no internet relay, NAT
traversal or account. Routers with true AP isolation block all client-to-client traffic; only the
blocked-multicast case is workable, and it is exactly what this fallback covers.

## Desktop agent

From the repository root:

```sh
cd agent
cargo build --release             # or `cargo run` for a debug build
```

The single binary is `agent/target/release/kemon-agent.exe` on Windows and
`agent/target/release/kemon-agent` on Linux. `Cargo.lock` is checked in for reproducibility.

On startup the agent registers an mDNS/DNS-SD service `_kemon._tcp.local.` and withdraws it on
exit. The TXT record carries only the PC name, the control port and the protocol version — no
identity or pairing data, and discovery grants the Phone no input rights.

The PC name comes from `COMPUTERNAME` (Windows) or `HOSTNAME` (Linux). The advertised port is
`47840` by default and can be changed with `KEMON_PORT=<1-65535>`; the Phone reads it from the
advertisement, so FR-02 manual entry will use the same value.

Running the binary adds a tray icon. The first line is the connection status
(`Status: …`; icon colours `#454745` waiting, `#FFD11A` while a Pairing
Attempt is open, `#2EAD4B` while a Phone is connected, `#6E706D` while
paused, `#D03238` when input is unavailable — the state is always also in
the text); hovering shows the PC name and port. The agent is a user-level
background app per
[ADR-0002](./docs/adr/0002-user-level-tray-agent-with-documented-uac-limitation.md), so it
cannot inject input into elevated windows or UAC prompts — that limitation is
deliberate and documented, not a bug.

| Entry | Behaviour |
| --- | --- |
| Show pairing code | Opens a Pairing Attempt (two minutes, five wrong codes) and the live pairing page (D3) on the loopback admin server: the Phone's Display Name, the Verification Value, the QR and the countdown once the Phone connects. Disabled while Paused. |
| Confirm pairing | The one explicit PC confirmation both pairing flows require; enabled only while a verified Phone submission awaits it. |
| Paired devices | Opens the localhost admin page (127.0.0.1 only, never LAN-reachable; per-run CSRF token on every form plus `Host`/`Origin` checks against its own authority, so another web page cannot POST here) listing every Paired Device with its Device Identity, marking the connected one; rename here (max 64 characters) or revoke one entry at a time — a reinstalled Phone with the same name gets its own entry and its own one-click revoke. There is no revoke-all. |
| Setup help | Opens the localhost Setup help page (D1): the first-run checklist (Windows firewall prompt, Wayland portal consent and recovery, the `uinput` opt-in with its udev rule) and the current injector status. Available while Paused. |
| Request input permission again | Shown only in the input-unavailable state: re-requests Wayland portal consent in-process, without restarting the agent. |
| Pause / Resume | Pause withdraws the advertisement, stops both servers, ends the live Session (releasing held keys/buttons) and rejects input, keeping Paired Devices; Resume re-listens on the same port and the Phone opens a fresh Session. This single toggle replaces the old separate Start item. |
| Quit | Withdraws the advertisement, removes the tray icon and exits the process. |

On GNOME without a visible tray icon, the app-grid entry
(`agent/linux/kemon.desktop` + `kemon-launch`) starts the agent if needed
and opens the status page (`/status`) served by the same loopback admin
server, mirroring the tray controls including Confirm pairing. If the
agent cannot start, the launcher opens nothing and logs the failure.

The Linux tray uses the StatusNotifierItem (D-Bus) backend, so it works on both X11 and Wayland
without GTK development packages at build time. KDE shows the icon natively; GNOME needs the
"AppIndicator and KStatusNotifierItem Support" shell extension for the icon to be visible.

### Linux input injection (FR-12, SPEC section 7)

Per [ADR-0003](./docs/adr/0003-linux-input-injection-xtest-on-x11-portal-eis-on-wayland.md):

- **X11** — XTest is the primary path. Unicode text is typed through the X
  keyboard mapping: existing keysyms are used directly, and characters with
  no key are temporarily bound to a spare keycode (the classic Xdotool
  approach), restored immediately afterwards.
- **Wayland** — the XDG RemoteDesktop portal v2 via `ConnectToEIS`, with the
  pure-Rust `reis` client (the agent does not link C libei). You approve a
  one-time consent dialog; the permission is persisted
  (`persist_mode`/`restore_token`) so reconnects do not re-prompt. Denying
  or revoking that consent shows a clear tray error ("Status: Input
  unavailable — …") and stops injection — it never silently falls back.
  Text goes through `ei_text.utf8` where the compositor offers it
  (libei 1.6+), otherwise through the compositor-provided keymap.
- **`uinput` fallback (opt-in only)** — set `KEMON_UINPUT=1` to allow a
  virtual evdev device as the fallback: on X11 for apps that ignore
  synthetic XTest events, and on Wayland only for compositors without
  portal v2. `uinput` needs write access to `/dev/uinput` — run the agent
  as root or add a udev rule (e.g.
  `KERNEL=="uinput", GROUP="input", MODE="0660"` plus membership in the
  `input` group). Without the opt-in, `uinput` is never used.

Session detection honours `KEMON_SESSION=x11|wayland` for testing; otherwise
Wayland wins when `WAYLAND_DISPLAY` is set (GNOME/KDE Wayland sessions also
export `DISPLAY` for XWayland).

## Where feature work goes

FR-01 is covered by pure unit tests at two seams: the Rust advertisement payload / DNS labels
(`cargo test` in `agent/`) and the Phone's TXT parser / device-list state
(`./gradlew :app:testDebugUnitTest`). The `NsdManager` and `mdns-sd` adapters are verified by
build plus a real-network check: an agent must appear in the Phone's device list within five
seconds on the same subnet. `cargo test -- --ignored` in `agent/` runs a timed mDNS browse
against the real advertiser (needs a multicast-capable interface). Routers with AP isolation or
blocked multicast require the FR-02 manual IP connection; there is no internet relay.

The list model already carries paired/last-used fields, but FR-01 has no source for them: until
FR-03/FR-04 populate them, discovered PCs are ordered by online status and name.

FR-03 is covered by pure unit tests at the seams in `docs/protocol/pairing.md`: the
Verification Value derivation (with a fixed cross-language vector), the Pairing Attempt state
machine (two-minute expiry, five wrong codes, fresh value per attempt, no global lockout),
the Paired Device store (identity-bound, cosmetic Display Name, revocation allows re-pairing)
and the control handshake (mutual verification, no Paired Device on mismatch, pairing traffic
gated away from the input injector). Both the Rust and Kotlin suites assert the same test
vector and the same camelCase wire field names, so the two platforms cannot silently drift
apart on the SAS or the handshake messages.

FR-02 is covered at three seams: the Phone's manual-entry parser (`parse` of the typed
IP:port — IPv4 literal validation, canonicalisation, port range, no DNS), the device-list
model (a typed PC appears once, merges with an advertisement for the same address, and
repeats do not duplicate it) and the agent's `KEMON_PORT` parsing (`1..=65535`, invalid
values fall back to `47840`). The Compose screen and navigation are covered by build and
manual flow; `./gradlew :app:testDebugUnitTest` and `cargo test` in `agent/` run all of it.

FR-11 (manage paired devices: list, rename, revoke from both sides) is covered at the
seams in `docs/protocol/pairing.md` ("Paired-device management (FR-11)"): the PC's
identity-keyed revoke (ends that Phone's Session and releases held input at once, leaves
another device's Session running, is not a ban) and cosmetic rename, the localhost-only
admin page (per-entry revoke/rename forms behind a per-run CSRF token and a `Host` check,
a reinstalled Phone kept as a second same-named entry), the Phone-initiated `revoke` wire message (TLS peer certificate authenticated,
fingerprint-gated like `resume`), and the Phone's store rename / manager list ordering.
The Settings screen itself is covered by build and manual flow, like the other Compose
screens.
