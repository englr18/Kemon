# Linux input injection: XTest on X11, portal EIS on Wayland

The 1.0 agent injects input with XTest as the primary path on X11 and, on Wayland, with the XDG RemoteDesktop portal v2 via `ConnectToEIS`, using the pure-Rust `reis` client so the agent does not link C `libei`. Consent is remembered across reconnects with `persist_mode`/`restore_token`. `uinput` remains a documented opt-in fallback for applications that ignore synthetic XTest events and for compositors without portal v2, with its `/dev/uinput` permission requirement spelled out.

Wayland deliberately blocks direct input injection by ordinary applications, so the portal is the sanctioned route; a denied or revoked permission is surfaced as a clear tray error rather than silently falling back to a privileged path. We rejected a `uinput`-first design because requiring root or a udev rule would undermine the lightweight, auditable agent. GNOME and KDE are tested from week 1, not as a late-phase task.

## Considered Options

- **uinput first**: rejected — requires `/dev/uinput` access (root or a udev rule) and bypasses Wayland's consent model.
- **Linking C libei directly**: rejected — a C dependency complicates the single-binary Rust distribution; `reis` provides the sender in Rust.
