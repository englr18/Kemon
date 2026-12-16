# Wayland injection spike (issue #16)

Throwaway proof for SPEC.md section 7 / ADR-0003: a Rust client obtains an EIS
file descriptor from `org.freedesktop.portal.RemoteDesktop` v2 via
`ConnectToEIS()` and injects **relative cursor motion + a left click** with the
pure-Rust [`reis`](https://crates.io/crates/reis) client. **No C `libei`, no
`uinput`.** This is not FR-12 feature code.

## Build (inside the Fedora VM)

The crate is Linux-only at runtime. On the VM:

```sh
cd Kemon/spike/wayland-eis
cargo build --release
```

Cargo.lock is committed; `cargo build --locked --release` works offline once
the crates are cached. Verified toolchain in the lab: `rustc`/`cargo` 1.100.1.

## Run in a GNOME Wayland session

Log into GNOME on Wayland, open a terminal, then:

```sh
# First run: exercise the consent dialog and ask for a restore token.
./target/release/kemon-wayland-spike --persist --hold 5
```

1. A **RemoteDesktop consent dialog** appears. Approve it.
2. Watch the cursor move right, then down, then a left click.
3. Note the printed `RemoteDesktop portal interface version=`, `EI negotiated
   interface ...`, `RESTORE_TOKEN=...`, and final `RESULT:` line.

To test persistence across a reconnect, run again with the token from the
first run; the dialog should not reappear:

```sh
./target/release/kemon-wayland-spike \
  --persist --restore-token '<RESTORE_TOKEN from run 1>' --hold 5
```

To test denial, repeat the first command and press **Cancel** in the dialog;
the process must print the visible `ERROR: ... consent was denied` line and
`RESULT: FAIL (Denied)`. It must never inject and must never mention falling
back to `uinput`.

To test revocation, start a persisted session, then revoke the portal
permission from the shell/Settings while the process is held open. The spike
keeps reading EIS events and the `Session.Closed` signal during the hold window;
either one prints `RESULT: FAIL (Revoked)` instead of `RESULT: OK`.

## Run in a KDE Plasma Wayland session

Log out, log into **Plasma (Wayland)**, rebuild nothing, and repeat the exact
same commands. Record the compositor/portal versions printed at startup.

## What the spike prints

- `XDG_CURRENT_DESKTOP`, `XDG_SESSION_TYPE`, `DESKTOP_SESSION`,
  `WAYLAND_DISPLAY`, `XDG_RUNTIME_DIR` — identifies the session under test.
- `Compositor version:` — from `gnome-shell --version` or
  `plasmashell --version` / `kwin_wayland --version`.
- `RemoteDesktop portal interface version=N` — from the D-Bus proxy;
  `ConnectToEIS`, `persist_mode` and `restore_token` all need N≥2.
- `AvailableDeviceTypes`, EIS seats/capabilities/devices and negotiated
  interface versions.
- `RESTORE_TOKEN=` — copy this for the reconnect run.
- `RESULT: OK` or `RESULT: FAIL (<kind>)` — the line to quote on the issue.

## Known gaps for the wider P0 input set (not required for this proof)

- Only `ei_pointer.motion_relative` and `ei_button` are exercised. Keys
  (`ei_keyboard`), smooth/discrete scroll (`ei_scroll`) and absolute motion
  (`ei_pointer_absolute`) are not wired up.
- `persist_mode`, `restore_token` and `ConnectToEIS` were all added in
  RemoteDesktop **v2**, so the v2 gate covers the full persistence round-trip.
- Revocation is reported from either EIS EOF or the portal's `Session.Closed`
  signal; EOF can also mean a compositor restart or an unrelated session end,
  so the raw cause is printed alongside the classification.
- Each EI frame gets its own `CLOCK_MONOTONIC` timestamp (via `rustix`), spaced
  1 ms apart, so motion and the click are not seen as simultaneous.
- The spike binds every capability the seat advertises, but only injects on a
  device that offers both `ei_pointer` and `ei_button`.

## Testing on the Windows PC

`cargo test` runs unit tests that work on any PC (consent classification and
the injection plan). `cargo check --target x86_64-unknown-linux-gnu` type-checks
the Linux code; linking and running happen on the VM.
