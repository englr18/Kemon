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
permission from the shell/Settings while the process is held open. The EIS
stream ends and the process prints `RESULT: FAIL (Revoked)`.

## Run in a KDE Plasma Wayland session

Log out, log into **Plasma (Wayland)**, rebuild nothing, and repeat the exact
same commands. Record the compositor/portal versions printed at startup.

## What the spike prints

- `XDG_CURRENT_DESKTOP`, `XDG_SESSION_TYPE`, `DESKTOP_SESSION`,
  `WAYLAND_DISPLAY`, `XDG_RUNTIME_DIR` — identifies the session under test.
- `RemoteDesktop portal interface version=N` — from the D-Bus proxy; `ConnectToEIS`
  needs N≥2, `persist_mode`/`restore_token` need N≥3.
- `AvailableDeviceTypes`, EIS seats/capabilities/devices and negotiated
  interface versions.
- `RESTORE_TOKEN=` — copy this for the reconnect run.
- `RESULT: OK` or `RESULT: FAIL (<kind>)` — the line to quote on the issue.

## Known gaps for the wider P0 input set (not required for this proof)

- Only `ei_pointer.motion_relative` and `ei_button` are exercised. Keys
  (`ei_keyboard`), smooth/discrete scroll (`ei_scroll`) and absolute motion
  (`ei_pointer_absolute`) are not wired up.
- `persist_mode` and `restore_token` are RemoteDesktop **v3** options; a v2-only
  backend will ignore them even though `ConnectToEIS` works. The spike warns
  when it sees v2.
- Revocation is inferred from EIS EOF; the portal also emits a `Session.Closed`
  D-Bus signal, which FR-12 should watch explicitly.
- The EIS timestamp uses `CLOCK_MONOTONIC` microseconds (via `rustix`).
- The spike binds every capability the seat advertises, but only injects on a
  device that offers both `ei_pointer` and `ei_button`.

## Testing on the authoring host

`cargo test` runs the host-safe unit tests (consent classification and the
injection plan). `cargo check --target x86_64-unknown-linux-gnu` type-checks the
real Linux code; linking and running happen on the VM.
