# Kemon 1.0 Specification

This document is the in-repo source of truth for Kemon 1.0. It is derived from the original product requirement document, which is kept outside this repository, plus the decisions settled during grilling. Those decisions are recorded normatively in [GLOSSARY.md](./GLOSSARY.md) (domain terms) and in [ADR-0001](./docs/adr/0001-tls-13-with-sas-verified-per-device-certificates.md), [ADR-0002](./docs/adr/0002-user-level-tray-agent-with-documented-uac-limitation.md) and [ADR-0003](./docs/adr/0003-linux-input-injection-xtest-on-x11-portal-eis-on-wayland.md).

Where this spec and an external document disagree, this spec wins. The glossary is authoritative for vocabulary; the ADRs are authoritative for the reasoning behind the architectural choices. Tracking issues exist in the repository but are to be reconciled against this spec at ticket-writing time; they are not normative.

## 1. Product definition

Kemon turns an Android phone into a wireless keyboard and mouse for a Windows or Linux PC over the local Wi-Fi network. There is no cable, no Bluetooth, no cloud server, no account and no telemetry. The desktop agent is open source under MIT; the release is free with no paid tier in 1.0. Package name: `id.kemon`.

The product is for occasional or emergency input, not a daily replacement for a physical keyboard and mouse:

- A laptop keyboard is broken or a touchpad has failed.
- A PC is attached to a TV or projector and needs input from a distance.
- A headless mini PC or home server needs temporary keyboard and screen control.
- A presentation needs slide control and cursor movement from anywhere in the room.

Success in 1.0 means a user can connect a phone to a PC in under 30 seconds and use it as input that feels equivalent to a physical device for light tasks.

## 2. Scope

### 2.1 In scope for 1.0

Android 8.0 (API 26) and above; Windows 10/11 (64-bit); Linux X11 and Wayland (Ubuntu 22.04+, Fedora 38+, Debian 12+, GNOME and KDE). Device discovery, pairing, touchpad, keyboard, special keys, paired-device management, and a tray-based desktop agent.

All twelve P0 requirements (FR-01 to FR-12) in section 9 are mandatory for 1.0.

### 2.2 Out of scope for 1.0

Remote desktop and screen sharing; connections over the internet or relay/NAT traversal; USB tethering; macOS and iOS; file transfer and clipboard sync; gamepad or competitive-game input.

Also out of scope, by settled decision: every P1 requirement (FR-13 to FR-17, FR-22, FR-23), any telemetry or crash-reporting implementation, any app-lock or biometric gate on the phone, and a privileged desktop service. These are listed in section 13.

### 2.3 Schedule

16 weeks is a target, not a hard date. P0 completeness wins over the calendar: if Gate 1 is missed at week 10, the release slips. No P0 requirement is cut or rushed to meet the date.

## 3. Users

| User | Context | Need |
| --- | --- | --- |
| HTPC user | Linux mini PC attached to the living-room TV | Type searches, adjust volume, control media from the sofa |
| Presenter | Laptop on a projector in a meeting room | Move slides and the cursor from a seat, without a dedicated presenter |
| Student | Partially broken laptop keyboard or touchpad | Temporary replacement until hardware is repaired |
| Sysadmin / homelab | Headless mini PC or server | Full shortcuts (Ctrl, Alt, F-keys, Esc) and a secure connection |

Priority for 1.0 is the HTPC and presentation cases. The sysadmin case is the source of the shortcut requirements.

## 4. Domain model

The canonical vocabulary lives in [GLOSSARY.md](./GLOSSARY.md). The relationships that drive this spec are:

- A **Phone** and a **PC** create a **Paired Device** through **Pairing**, which is always opened and confirmed by the user on the PC.
- A Paired Device is a durable authorization bound to the Phone's **Device Identity**. It survives app restarts, IP changes and network switches. It is not a connection.
- A **Session** is one live connection carrying input on behalf of a Paired Device. Ending a Session never removes the Paired Device.
- **Revocation** removes a Paired Device and ends its Sessions immediately, but does not permanently bar that Phone from pairing again.
- A **Display Name** is a cosmetic label, supplied by the Phone and independently renameable on each side. It is never used for identity or for deciding which entry a re-pair replaces.
- A **Verification Value** is the short authentication string shown on the PC during Pairing, entered as a six-digit code or encoded in the QR code displayed beside it.

## 5. Architecture and channels

```mermaid
flowchart LR
    subgraph PhoneApp["Phone (Android)"]
        Discovery["Device discovery<br/>mDNS/DNS-SD"]
        Control["Control client<br/>pairing, keys, text, clicks"]
        Movement["Movement sender<br/>cursor and scroll"]
        UI["Touchpad and keyboard UI"]
        UI --> Control
        UI --> Movement
    end
    subgraph Agent["PC (Windows or Linux)"]
        Advertise["mDNS advertisement<br/>name, port, version"]
        Server["Control server<br/>paired devices + open pairing attempt"]
        Receiver["Movement receiver"]
        Injector["Input injector<br/>SendInput / XTest / portal EIS"]
        Server --> Injector
        Receiver --> Injector
    end
    Advertise -. "local Wi-Fi<br/>mDNS/DNS-SD" .-> Discovery
    Control -- "TCP + TLS 1.3" --> Server
    Movement -- "encrypted UDP" --> Receiver
```

| Channel | Transport | Carries | Properties |
| --- | --- | --- | --- |
| Discovery | mDNS/DNS-SD multicast | PC name, port, protocol version | No sensitive data; does not replace Pairing |
| Control | TCP with TLS 1.3 | Pairing, special keys, text, clicks, settings | Reliable and ordered |
| Movement | Encrypted UDP | Cursor deltas and scroll deltas | Unordered; stale packets discarded; keys derived from the pairing |

The agent rejects every channel from a device without a Paired Device, except during an open Pairing Attempt, which is the only state in which pairing traffic is accepted. After Pairing, control and movement events are forwarded to the platform input injector.

The client is Kotlin with Jetpack Compose; the desktop agent is a single Rust binary. Text is sent as Unicode characters over the control channel; special keys and modifiers are sent as key codes, so the PC keyboard layout does not alter the result.

## 6. Pairing and trust model

1. Pairing is opened only by an explicit user action on the PC. The agent displays a confirmation dialog with the Phone's Display Name and the Verification Value. There is no ambient "pair anything" mode.
2. A fresh Pairing Attempt generates a fresh code and Verification Value. The value expires after two minutes. Both the six-digit code and the QR code represent the same Verification Value: QR is the primary method, the numeric code is the fallback.
3. Both flows require exactly one explicit confirmation action on the PC. The QR flow also displays the Verification Value beside the QR code so the user can optionally compare it with what the Phone scanned.
4. The Verification Value is the short authentication string bound to the fingerprints of both certificates, so the check is mutual: the PC authenticates the Phone and the Phone authenticates the PC. The Phone verifies the value it received — typed as the six-digit code or scanned from the QR code — against the value it derives from the certificate fingerprints, and a mismatch fails Pairing immediately without creating a Paired Device. TLS 1.3 on the control channel uses a per-device self-signed certificate confirmed this way. Movement-channel keys are derived from the same pairing, so the UDP channel requires no second handshake and no second trust establishment (ADR-0001).
5. A Pairing Attempt accepts at most five wrong codes. After five failures that attempt ends and a new one may be started immediately, with a fresh code. There is deliberately no global per-PC lockout: a party on the same Wi-Fi must not be able to block the owner's pairing by exhausting the attempts.
6. On success, the PC stores a Paired Device bound to the Phone's Device Identity. The Phone stores the corresponding trust material. A Session may then start; the Paired Device itself persists.
7. Revocation from either side deletes the Paired Device and drops any active Session immediately. The same Phone may pair again later with a fresh code; revocation is not a permanent ban.
8. A factory reset or reinstall gives the Phone a new Device Identity. This creates a second Paired Device entry even when the Display Name is identical. The PC never silently replaces an entry by name; it offers a one-click revoke for the stale same-named entry.

In 1.0 there is no lock-screen or biometric gate on the Phone. An unlocked stolen Phone can control paired PCs until the user revokes it from the PC tray menu. This is an accepted 1.0 limitation, mitigated by revocation, and must be documented for users.

## 7. Input injection by platform

Input injection is the platform-specific final step after a control or movement event has been accepted from a paired device.

| Platform | Primary path | Fallback | Notes |
| --- | --- | --- | --- |
| Windows 10/11 | `SendInput` | None in 1.0 | Agent runs at user level, not as a service |
| Linux X11 | XTest | `uinput`, opt-in | `uinput` requires write access to `/dev/uinput` (root or udev rule); the requirement is documented for the user |
| Linux Wayland | XDG RemoteDesktop portal v2 via `ConnectToEIS`, with the pure-Rust `reis` client | `uinput`, opt-in, only for compositors without portal v2 | Consent is persisted with `persist_mode`/`restore_token`; denial or revocation is shown as a clear tray error |

Wayland does not allow ordinary applications to inject input directly, so the portal is the sanctioned route (ADR-0003). The agent does not link C `libei`; `reis` supplies the EIS sender in Rust. Once the EIS connection is established, input events go exclusively through EIS. A denied or revoked permission never silently falls back to `uinput`, because that would bypass the user's consent. GNOME and KDE are tested from week 1, not as a late-phase task.

The Windows agent is a user-level tray application (ADR-0002). It cannot send input to elevated windows or UAC prompts. This limitation is documented prominently; a privileged service is deferred to 1.1.

## 8. Session lifecycle: disconnect and reconnect

- A **Session** ends when the connection drops. The Paired Device remains available for future Sessions.
- Held keys and mouse buttons are released on connection loss or heartbeat timeout, not only on an explicit goodbye. A new Session starts with no held modifiers or buttons; held state is never restored across a reconnect.
- Reconnect targets the cached last-known address of the Paired Device first. If that fails, the Phone re-resolves the PC through mDNS. Neither path opens a new Pairing Attempt; both reuse the existing Paired Device.
- Reconnect completes within five seconds of the app opening when the PC is active.
- Movement is sent as relative deltas on the unordered channel at 60–120 updates per second, batched per frame. Lost movement packets are discarded rather than replayed, so the cursor never jumps. Buttons, special keys and text always use the reliable control channel.
- The Phone runs a foreground service with a notification, and the app guides the user through battery-optimization exceptions. A Wi-Fi drop or screen-off that breaks the connection is handled by the reconnect path above.
- Multiple Paired Devices on one PC: 1.0 allows **one live Session at a time**. A Session opened by a Paired Device replaces (preempts) the running Session, if any; the preempted Session ends, its held keys and mouse buttons are released, and its connection's further input is rejected. A Phone reconnecting after a Wi-Fi drop can therefore never be blocked by the PC's own half-open Session, and input is never interleaved from two devices (ADR-0004).

## 9. Functional requirements (P0)

| ID | Requirement | Acceptance criteria |
| --- | --- | --- |
| FR-01 | Automatic device discovery via mDNS/DNS-SD | A PC running the agent appears in the Phone's device list within five seconds on the same network |
| FR-02 | Manual connection by IP address and port | The user can connect when the router blocks mDNS |
| FR-03 | Pairing with a six-digit code or QR shown on the PC | PC-initiated; one explicit PC confirmation in both flows; code expires in two minutes; five attempts per Pairing Attempt, no global lockout; both methods derive from the same Verification Value |
| FR-04 | Automatic reconnect to a paired PC | Connected within five seconds of opening the app when the PC is active; cached address first, mDNS fallback; no new Pairing Attempt |
| FR-05 | Touchpad gestures: cursor movement, tap for left click, two-finger tap for right click, two-finger scroll | All gestures work without visible delay; scroll direction can be inverted |
| FR-06 | Click and drag by tap-hold or a dedicated left button | Text selection and window dragging work |
| FR-07 | Keyboard text input from the Android keyboard, including Unicode and emoji | Text appears correctly on the PC, including accented characters and emoji |
| FR-08 | Special keys: Esc, Tab, Enter, Backspace, Delete, Home, End, PgUp, PgDn and arrows | Every key is recognised by applications on Windows and Linux |
| FR-09 | Held modifiers (Ctrl, Alt, Shift, Win/Super) and combinations | Ctrl+C, Alt+Tab, Win+D and Ctrl+Alt+T work; held state is cleared on disconnect |
| FR-10 | Background desktop agent with a system-tray icon | The user can start, stop and see connection status from the icon; the agent shows pairing requests, paired devices, status, pause and quit |
| FR-11 | Manage paired devices: list, rename, revoke, from both sides | Revocation immediately drops the active connection; a reinstalled Phone creates a new entry even with the same Display Name; the PC offers one-click revoke of the stale entry |
| FR-12 | Windows 10/11 and Linux X11 and Wayland | Input injection works in both Linux graphical sessions, using the paths in section 7; Wayland is a hard 1.0 gate |

## 10. Non-functional requirements

| Area | Target |
| --- | --- |
| Latency | Touch to action on PC, Wi-Fi 5 GHz, same room: P95 below 30 ms, P99 below 60 ms |
| Update rate | 60–120 cursor updates per second, batched per frame |
| Reliability | Movement on the unordered encrypted channel with stale packets discarded; buttons and text on the reliable control channel |
| Resilience | Reconnect within five seconds; all held keys and buttons released on disconnect |
| Phone power | Under 10% battery drop for a one-hour touchpad session with the screen on |
| Agent resources | CPU under 1% idle and 5% active; memory under 50 MB |
| Size | APK under 15 MB; desktop agent under 20 MB |
| Android | API 26 and above |
| PC | Windows 10/11 64-bit; Ubuntu 22.04+, Fedora 38+, Debian 12+; X11 and Wayland |
| Network | Phone and PC on the same subnet; agent port is configurable |
| Accessibility | TalkBack support, scalable text, adequate contrast, touch targets at least 48 dp, labeled controls |
| Localisation | Indonesian and English in 1.0 |
| Privacy | No account, no cloud, no built-in tracking; typed text is never logged or stored |

## 11. User experience

| Screen | Content |
| --- | --- |
| Orientation (once) | Three steps: install agent, connect, use; link and QR for the agent download; skippable |
| Device list | Discovered and paired PCs, online/offline status, manual-add button, last-used PC first |
| Pairing | Six-digit code entry or QR scan from the PC; clear errors for wrong or expired codes |
| Touchpad | Full movement area, left and right buttons below, edge scroll strip, switch to keyboard; landscape mode; light haptics on click |
| Keyboard | System Android keyboard plus a row of special keys (Esc, Tab, arrows, navigation) and a bottom row of modifiers (Ctrl, Alt, Shift, Win); finger-held is momentary, a single tap arms a one-shot for the next key, a double-tap latches until tapped again, and arming/latching/unlatching send no modifier press by themselves — the press goes out only with the key it modifies; while a modifier is active, one committed ASCII letter is sent as a key combination rather than text. Screen-level detail: [UX-SPEC.md](./UX-SPEC.md) |
| Media and presentation (1.1) | Media buttons (FR-14), next/previous slide and laser pointer (FR-16) are deferred to 1.1; no such controls appear in the 1.0 bottom bar |
| Settings (1.0 subset) | Only scroll-direction inversion (FR-05) on the Phone; paired-device management lives on the Devices PC-details screen and the desktop paired-devices surface (FR-11, see [UX-SPEC.md](./UX-SPEC.md)). Language follows the device locale (Indonesian and English) and light/dark follows the system setting with no in-app selector in 1.0. Sensitivity, pointer acceleration, theme selection, vibration and physical volume-key control (FR-15, FR-17) are 1.1 |

Connection status is always visible on the touchpad top bar with exactly three states: connected (green), reconnecting (yellow, a single state with indefinite background auto-retry and no terminal timeout), and disconnected (red, shown only after an explicit disconnect/stop, preemption by another device, a revoked pairing, or when no paired device exists) offering Connect — or Pair again when the pairing was revoked. A preempted Phone enters disconnected with a reason naming that another device connected and never auto-reconnects, so two Phones cannot steal the Session back and forth; Connect takes the Session back explicitly. Screen-level detail, including the exact tray menu: [UX-SPEC.md](./UX-SPEC.md). The desktop agent has one tray icon with a menu for status, paired devices, show pairing code, confirm pairing, setup help, a conditional "request input permission again" item (shown only in the input-unavailable state), pause/resume and quit.

## 12. Security and privacy

- Every channel from an unpaired device is rejected, except during an open Pairing Attempt. Pairing traffic is the sole exception and never reaches the input injector; input cannot reach the injector without a Paired Device.
- All traffic is encrypted. The control channel uses TLS 1.3 with a per-device self-signed certificate; the movement channel uses keys derived from that same pairing (ADR-0001).
- Man-in-the-middle during Pairing is resisted by the Verification Value: the short authentication string is bound to both certificates and verified on both sides, including the Phone's check against the value it derives from the certificate fingerprints (section 6).
- Brute force is bounded per Pairing Attempt (five tries, then a fresh attempt with a fresh code) and by the two-minute code expiry. There is no global lockout.
- Revocation from the PC is the response to a lost or stolen phone. In 1.0 there is no app-lock or biometric gate (section 6).
- The agent listens only on local network interfaces, its port is configurable, and it can be stopped entirely from the tray.
- Held keys and mouse buttons are released when a connection drops.
- No account, no cloud, no keylogging. Typed text is never recorded or stored on either device. Crash and analytics collection are not implemented in 1.0.
- Android permissions are minimal: local network access, Wi-Fi status, internet only for the future version check, and camera only when the user scans a QR code.
- The agent source is MIT-licensed for audit; the APK is signed and distributed only through GitHub Releases.

## 13. Documented 1.0 limitations

These are deliberate, not defects:

1. No remote desktop, screen sharing, file transfer, clipboard sync, gamepad support, internet relay, NAT traversal or USB tethering.
2. No macOS or iOS clients.
3. No P1 features in 1.0: F1–F12 function row and shortcut panel (FR-13), media buttons (FR-14), the expanded settings set (FR-15), presentation mode with laser pointer (FR-16), phone volume-key control (FR-17), and in-app/agent version checks (FR-22, FR-23). These are deferred to 1.1.
4. No telemetry, analytics or crash reporting implementation; nothing is collected in 1.0.
5. No lock-screen or biometric gate on the phone; revocation is the mitigation for a stolen unlocked phone.
6. The desktop agent is user-level, so elevated windows and UAC prompts cannot receive synthetic input; a service is deferred to 1.1.
7. Wayland requires the RemoteDesktop portal and user consent; compositors without portal v2 need the opt-in `uinput` fallback. GNOME and KDE are the tested targets from week 1.
8. `uinput` on X11 is opt-in and needs `/dev/uinput` access (root or a udev rule).
9. Distribution is GitHub Releases only; no Play Store listing. Agent installation and updates are manual in 1.0.
10. The latency target assumes Wi-Fi 5 GHz; congested 2.4 GHz may exceed it. Routers with AP isolation or blocked mDNS require the manual IP connection.
11. The 16-week date is a target: P0 completeness wins and the release slips rather than cutting a P0 requirement.

## 14. Release gates and verification

| Gate | Criteria |
| --- | --- |
| Gate 1 (end of Alpha) | Every P0 requirement (FR-01 to FR-12) passes test |
| Gate 2 (end of Beta) | Movement latency P95 below 30 ms; crash-free sessions above 99.5%; no open high-severity security findings |

Testing covers latency on 5 GHz and 2.4 GHz; Windows 10/11, Ubuntu 22.04, Fedora 38, Debian 12 on X11 and Wayland (GNOME and KDE); Android 8.0 through current with multiple vendors and screen sizes; routers with AP isolation, blocked mDNS, Wi-Fi drops and network changes; pairing brute-force and man-in-the-middle attempts and revocation; TalkBack, large text and 48 dp touch targets; and a closed beta via GitHub pre-releases.

Additional success metrics tracked after release: first pairing under 30 seconds median, reconnect under five seconds median, pairing success above 95%, and 30-day retention at 25% or more with opt-in measurement only in later versions.

## 15. References

- [GLOSSARY.md](./GLOSSARY.md) — canonical domain vocabulary.
- [ADR-0001](./docs/adr/0001-tls-13-with-sas-verified-per-device-certificates.md) — TLS 1.3 and SAS-verified per-device certificates.
- [ADR-0002](./docs/adr/0002-user-level-tray-agent-with-documented-uac-limitation.md) — user-level tray agent and the UAC limitation.
- [ADR-0003](./docs/adr/0003-linux-input-injection-xtest-on-x11-portal-eis-on-wayland.md) — Linux input injection strategy.
- [ADR-0004](./docs/adr/0004-one-session-per-pc-with-preemption.md) — one Session per PC, with preemption.
