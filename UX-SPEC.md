# Kemon UX Specification — Screen Flows (P0)

Settled by screen-flow grill, 24 Dec 2026 (owner-confirmed, incl. the header-overflow correction to Q23). This document is the screen-flow source of truth for P0: screens A1–A9, desktop surfaces D1–D5, flows, states, and decisions Q1–Q38.

Authority, in order:

1. **SPEC.md** — functional and protocol source of truth (FR-01…FR-12).
2. **GLOSSARY.md / docs/adr/** — vocabulary and locked architectural/environment decisions.
3. **DESIGN.md** — visual design system (locked tokens/components).
4. **This document (UX-SPEC.md)** — navigation, screen content, states, and interaction semantics.

Where UX-SPEC and SPEC.md/DESIGN.md conflicted, the grill's recorded amendments (Section 9) have been applied to SPEC.md/DESIGN.md. The external attached screen-flow document was grill input only; it is not a source of truth and is not stored in this repository.

Scope: existing P0 surfaces only. P1 scope (issue #14) is named in Section 10 as deferred and does not appear in any P0 screen or settings list.

Conventions inherited from DESIGN.md/SPEC.md: every control has a TalkBack label and a target of at least 48 dp; all copy ships in Indonesian and English (exact strings are written in each screen ticket against the label semantics below, Section 11); status is never conveyed by colour alone.

## 1. Navigation map

```mermaid
flowchart TD
  L([App launch]) --> F{Onboarding never completed/skipped AND no Paired Device?}
  F -- Yes --> A1[A1 Onboarding]
  F -- No --> R{Last-used Paired Device exists, Session not explicitly disconnected, and Phone not preempted?}
  A1 --> A2[A2 Devices]
  R -- Yes --> A7[A7 Touchpad<br/>Reconnecting until Connected]
  R -- No --> A2
  A2 -- Paired PC row --> A7
  A2 -- Paired PC menu/details --> A9[A9 PC details]
  A2 -- Add manually --> A3[A3 Add PC manually]
  A2 -- New/discovered PC --> A4[A4 Pairing]
  A3 -- Unpaired --> A4
  A3 -- Already paired --> A7
  A4 -- QR scan / code entry phases --> A4
  A4 -- Success --> A7
  A4 -- Reject / timeout / expiry / cancel --> A2 with reason
  A7 <--> A8[A8 Keyboard]
  A7 -- Back --> A2
  A8 -- Back --> A2
  A7 -- Overflow --> Settings
  A8 -- Overflow --> Settings
  Settings -- Back --> A7 or A8 (where entered from)
```

Rotation and process death restore the screen (and, for A1, the step) the user was on; they never reset to Devices (Q1, Q25).

## 2. Connection state model

Exactly three visible states on the Phone (Q3). There is no separate Waiting state and no terminal timeout.

| State | Badge | Appearance | Entry conditions | Input |
| --- | --- | --- | --- | --- |
| Connected | Green, short single-line label | Normal; PC name hosted in header | Session established | Enabled |
| Connecting / Reconnecting | Yellow, short single-line label | Dimmed/inert surface; detail text, if any, sits outside the badge and must never squeeze or wrap it | Launch with a connectable Paired Device; Wi-Fi loss; screen-off drop; while auto-retry backoff runs | Formally disabled (below) |
| Disconnected | Red, short single-line label | Dimmed/inert surface plus Connect action | Only after: explicit Disconnect/Stop with no subsequent Connect; preemption by another device (never auto-reconnects — see Preemption below); revoked pairing (shows Pairing removed + Pair again instead of plain Connect, Q21); or no Paired Device exists | Formally disabled (below) |

Auto-retry in the Reconnecting state is indefinite in the background (cached address first, then mDNS re-resolution, per SPEC §8/FR-04); no attempt may drop to Disconnected on a timer. The 5-second figure in SPEC §8/FR-04 remains a target for completing reconnect when the PC is active, not a timeout.

**Preemption (review fix 1, amends Q3 entry conditions; closes OQ3):** when a Session opened by another Paired Device preempts the running Session (ADR-0004, SPEC §8), the preempted Phone must **not** auto-reconnect — otherwise two Phones would steal the Session back and forth indefinitely. It enters **Disconnected** with a reason naming that another device connected, offers **Connect** to take the Session back explicitly, and stays out of auto-reconnect and auto-open (Q1 launch rule) until that explicit Connect. The Paired Device entry itself is unaffected; only the Session is preempted.

**Disabled input (Q5):** while Reconnecting or Disconnected, movement, text, and keys are not buffered or queued; held keys/buttons stay released; armed one-shots and latches are cleared; the surface is visibly dimmed and inert. Navigation remains available: Back, Touchpad/Keyboard switch, and the header overflow (Disconnect/Connect, Settings). A timeout or unreachable PC never produces the revoked-pairing UI (Q21) — it stays Reconnecting.

**Back vs Disconnect (Q4, Q23 as corrected):** Back (system or header) returns to Devices without ending the Session. Explicit Disconnect — in the A7/A8 header overflow, available in both modes and while Reconnecting — and the service-notification Stop have identical semantics: stop the Session, release held state, and prevent auto-reconnect and auto-open until the user explicitly connects again. While Disconnected, the same overflow offers Connect; tapping a Paired row in Devices also connects. **The overflow replaces the Settings gear in the A7/A8 header so the connection badge is not squeezed; Settings is reached from inside the overflow.**

## 3. Modifier state model (Keyboard)

Settled by Q7, Q35, Q36, Q37; SPEC §11 amended accordingly (Section 9).

| Mode | Entered by | Sent to PC | Exits by | Visual state |
| --- | --- | --- | --- | --- |
| Finger-held (momentary) | Touch-down on Ctrl/Alt/Shift/Win | Modifier press held until lift | Finger lift | Pressed |
| One-shot (armed) | Single tap | **Nothing by itself** — press is sent only together with the key it modifies, then auto-released after that key | Next committed ASCII letter or panel special key consumes it; tapping the armed modifier again after the double-tap window cancels it; leaving Keyboard clears arming | Armed (visually distinct from latched) |
| Latched | Double-tap | **Nothing by itself** — press sent only together with each following key it modifies | Tap again; Session end/reconnect | Latched (visually distinct from armed) |

Rules:

- Arming, latching, and unlatching never send a modifier press on their own (Q7). This settles Win: double-tapping Win must not open the Start menu; Win+D and Win+E work; a deliberate finger-held Win alone may open Start on lift, as a physical key would.
- **Multi-modifier chords (review fix 6):** several modifiers may be active at once — e.g. Ctrl+Alt+T by arming or latching both Ctrl and Alt, then committing `t`. All active modifiers are pressed together with the key they modify, and **all** active one-shots are consumed by that key (latched and finger-held modifiers persist).
- While a modifier is armed/latched/finger-held, each committed ASCII letter is sent as a key combination (press modifiers, press+release the letter, release one-shots), never as text; repeated letters repeat the combination while a latch or finger-hold persists (SPEC §11, FR-09).
- **Timing thresholds (review fix 6, closes OQ7):** the double-tap window is the Android platform default of **300 ms measured from first tap lift**; tap-hold drag on the Touchpad stays **500 ms** (A7). A tap on an armed modifier counts as its cancellation only after that 300 ms window.
- Digits, symbols, non-ASCII, emoji, IME deletions, and multi-character commits are never key combinations: they go out as ordinary text/edits and leave armed one-shots and latches untouched, still visibly armed/latched and still applying to the next letter or panel special key (Q35). Panel Backspace/Delete are FR-08 special keys and do combine.
- Panel special keys (Esc, Tab, Enter, Backspace, Delete, Home, End, PgUp, PgDn, arrows) consume one-shots like a letter; latches persist afterward (Q7, Q35).
- The Android keyboard's own Enter, including its editor-action form, sends the FR-08 Enter key code with armed modifiers applied and one-shots consumed; it never inserts a literal newline into the hidden editor (Q36).
- Leaving Keyboard by mode switch or Back clears one-shot arming and preserves latches; a preserved latch is inert for Touchpad input and applies again only on the Keyboard screen (Q37). Session end or reconnect clears all modifier state (Q5).

## 4. Android screens

### A1 — Onboarding (first run)

Traceability: supports FR-01 (agent must be installed before discovery can succeed), FR-10 (agent presence).

- Shown on first launch before Devices **only when onboarding was never completed or skipped AND no Paired Device exists** (review fix 3); existing paired users never see it after an update (Q25). Mid-onboarding rotation/process death restores the same step; once completed or skipped it never reshows.
- Content: three steps — install agent, connect, use (SPEC §11) — with Skip available at any step and Continue to advance. Exit is Devices from any step.
- Agent download: link and QR both point to the single GitHub Releases page for the agent (Q26). Implementation reads the URL from one named constant whose value is set in the release ticket (review fix 15 / OQ1-narrowed); no literal URL is fixed by this spec.
- Not in A1: battery-optimisation guidance (stays as the Devices banner). Notification permission is requested at first Session start (review fix 11, closes OQ6), after onboarding — not on first launch. Denial does not block the Session; in-app Disconnect (header overflow) remains the stop path, with the notification Stop action used only when permission was granted.

### A2 — Devices

Traceability: FR-01, FR-02, FR-04.

- Two sections (Q2): **Paired** always lists every Paired Device, last-used first, including offline or undiscovered ones, with details/menu actions available while offline; **Discovered** lists unpaired PCs only, with no duplicates of Paired Devices. Display Name is a per-side cosmetic label, never identity (Q18).
- **Add manually** is always visible, including in empty/error states (Q2, Q9). Tapping **any** Paired row — online or offline — opens Touchpad and connects (review fix 3; Q23: also connects from Disconnected; a preempted Phone's Connect is this same explicit action, Section 2); tapping a discovered PC starts pairing for it (Section 5); the per-PC menu opens A9.
- Discovery: PCs on the same network appear within 5 s (FR-01). Empty state explains the likely local causes (same Wi-Fi, agent running, router client isolation / blocked mDNS) and offers Retry and Add manually (FR-02 path). No-Wi-Fi errors link toward Wi-Fi settings.
- Android 17 local-network permission (Q9): `ACCESS_LOCAL_NETWORK` is requested only on API 37+ when targetSdk reaches 37, before the first discovery or local-network connection, with a denied-state explanation and Allow action on Devices. It is a no-op in builds targeting SDK 36 and not a 1.0 blocker; Add manually stays reachable while denied.
- Battery-optimisation banner appears when a Paired Device exists and the app is not exempted (HEAD behaviour retained, Q25).
- If the only Paired Device was revoked on the PC, Q21 applies instead of a plain offline row action: Pairing removed + Pair again on next refused connect (see A7/F4).

### A3 — Add PC manually

Traceability: FR-02.

- Own screen (Q12): IP address, port prefilled with the agent default, Connect.
- Validation: invalid format is an inline error; unreachable shows check-IP/port/firewall guidance.
- Android 17 local-network permission denied (review fix 10): manual connect surfaces the same denied-state explanation and **Allow** action as Devices (Q9), and stays blocked until allowed; Add manually remains reachable from Devices.
- Exit: unpaired target → the Pairing screen (A4); already-paired target → Touchpad, never Pairing (Q12, Q16).

### A4/A5/A6 — Pairing (one screen, phases)

Traceability: FR-03. There is one Pairing screen with phases; A4 (code), A5 (QR), and A6 (waiting) are phases of it, not separate navigable screens (Q12, Q13).

- **Entry (Q12, Q16):** from a discovered/unpaired PC in A2, or from A3 for an unpaired PC. Selecting an already-paired PC never enters Pairing — it goes to Touchpad/reconnect. Re-pairing happens only for unpaired targets or after Revocation. A same-name Phone with a different Device Identity creates a second Paired Device entry; never silent replace-by-name, and no duplicate entry for the same identity.
- **QR first (SPEC §6.2, Q12):** the screen defaults to QR scan (A5 phase); six-digit code entry (A4 phase) is one tap away. PC name is shown. Camera permission is requested only when the QR phase is first used (SPEC §12); denial falls back automatically to code entry with an explanation line (Q14). An unknown/invalid QR shows an inline error and scanning continues (Q14).
- **Verification (Q10, Q11):** the entered/scanned value is checked locally on the Phone against the SAS derived from both certificates (SPEC §6.4). A local mismatch fails immediately with a clear "code doesn't match this PC" message and never reaches the PC counter. Only a locally-valid submission rejected by the PC consumes one of the attempt's five tries; "attempts left" is shown only for PC-rejected submissions. After five wrong PC-side codes the Pairing Attempt ends and a fresh one may start immediately — **no lockout anywhere** (SPEC §6.5 wins; the attached document's locked/wait state does not exist in P0).
- **Waiting-for-PC (A6 phase, Q13):** after a verified submission, a distinct waiting phase shows the Verification Value for comparison with the PC, with Cancel always available; cancelling on the Phone cancels the Pairing Attempt. Success auto-advances to Touchpad. Rejection, timeout, or expiry returns to Devices with the reason.
- **Expiry (Q15, Q33; review fix 7):** two minutes from Phone hello (Section 6, D3); an attempt still waiting for a hello also expires after 2 minutes (Q10). The Pairing screen shows the **expiry countdown on the Phone as well as D3** — visible both sides (Q15). Expired on the Phone offers Request new code, which prompts on the PC — a fresh Pairing Attempt opens only when the user clicks New code there. No silent re-open (Q15).

### A7 — Touchpad

Traceability: FR-04, FR-05, FR-06; connection-state surface for the Session.

- Header: Back, connection badge (Section 2; short single-line label, detail text elsewhere, never squeezing the badge), Touchpad/Keyboard mode switch, and the **header overflow** (replaces the Settings gear, per the Q23 correction). The overflow contains Disconnect (or Connect while Disconnected) and Settings.
- Gesture area: one-finger movement; tap = left click; two-finger tap = right click; two-finger drag = scroll (direction invertible in Settings, FR-05). Tap-hold 500 ms then drag (review fix 6 threshold), and holding the dedicated Left button, are the only P0 drag gestures (FR-06, Q8); double-tap-hold-drag is deferred 1.1 scope (Section 10).
- **Edge scroll strip (SPEC §11, review fix 4):** a scroll strip on the pad's edge; one-finger drag on the strip scrolls. The Settings invert toggle applies to the strip exactly as to two-finger scroll. The strip remains present in landscape.
- Left/Right buttons below the pad; light haptics on click (SPEC §11); landscape rotates the same layout — header, buttons, and strip remain, pad takes the remaining height, no landscape-only chrome (Q24).
- Input follows Section 2: enabled only while Connected; dimmed/inert otherwise, with navigation still available.
- Back returns to Devices without ending the Session (Q4). Disconnect is in the header overflow (Q23 correction).

### A8 — Keyboard

Traceability: FR-07, FR-08, FR-09.

- Header identical to A7 (badge, mode switch, overflow with Disconnect/Connect and Settings).
- **No typed text is ever readable on the Phone (Q6):** a hidden, focusable editor exists only as the IME capture surface, TalkBack-labelled as text going to the PC. Committed text is sent to the PC as Unicode (including accented characters and emoji, FR-07) and never displayed or stored. An internal mirror may remain only where Backspace semantics need it — invisible, cleared on cursor-moving keys and on disconnect. Tapping the keyboard area reopens the IME if it was dismissed.
- Special-key rows: Esc, Tab, Enter, Backspace, Delete, Home, End, PgUp, PgDn, arrows (FR-08), hold = key down until lift. Modifier row: Ctrl, Alt, Shift, Win/Super under the Section 3 state model (FR-09).
- IME Enter behaves as the panel Enter key code (Q36). Panels remain available in Keyboard mode regardless of IME visibility; the Touchpad switch stays reachable from the header at all times.
- **Landscape (review fix 5; amended Q39):** same layout rotated as A7. In portrait the header and all panels remain visible above the IME. In landscape with the IME open, visible and reachable are the header, the mode switch, and the first special-key row, and typing reaches the PC; the remaining panels (including the modifier row) are below the IME and become reachable after dismissing it. Armed/latched modifier state survives dismissing and reopening the IME. Forcing every panel key above the landscape IME is not worth it (owner decision, Q39).
- Leaving/returning follows Q37 (one-shot cleared, latch preserved and inert on Touchpad).

### A9 — PC details

Traceability: FR-11.

- Reached from the Devices Paired row (online or offline, Q2/Q17), showing editable Display Name, address, last-connected, and **Remove this PC**.
- Rename: per-side cosmetic only, never propagated to the PC and never used as identity; blank names rejected, surrounding whitespace trimmed, **maximum 64 characters** (review fix 9; same cap on D5).
- Remove: confirmation dialog first, then immediate effect — entry and keys deleted locally, best-effort notify-PC, Session dropped (Q19). Re-pairing later is allowed; revocation is not a ban (SPEC §6.7).
- The Paired-devices section inside Phone Settings is retired (Q17); Settings now holds only the scroll-invert toggle (Section 4.1).

#### 4.1 Settings (Phone, adjunct — no A-ID)

Reached only from the A7/A8 header overflow (Q23 correction). P0 content: the scroll-direction invert toggle only (FR-05, Q22; SPEC §11 as amended). Language follows device locale (Indonesian/English, SPEC §11). There is no in-app theme selector in 1.0 (Q38, Section 9); the app follows the system light/dark setting using the locked DESIGN palettes.

## 5. Pairing flow (F1)

Traceability: FR-01, FR-02, FR-03.

1. User installs/starts the agent on the PC (no wizard; Section 6). Agent advertises over mDNS.
2. Phone: A1 only when onboarding was never completed/skipped and no Paired Device exists (review fix 3), else A2 (or straight to A7/Reconnecting per Q1 when a connectable Paired Device exists and the Phone was not preempted, Section 2).
3. PC owner opens a Pairing Attempt explicitly (tray Show pairing code; D3). No ambient pairing mode (SPEC §6.1).
4. Phone selects the PC in A2, or enters IP:port in A3 (FR-02 when mDNS is blocked).
5. Phone connects (hello). The 120-second clock starts at hello (Q10); D3 now shows Phone Display Name, Verification Value (code + QR of the same value), IP:port, and countdown, and the Phone Pairing screen shows the same countdown (review fix 7).
6. Phone scans the QR (default) or enters the six-digit code; local SAS verification first (Q11). A PC-side rejection consumes an attempt (max five per attempt, then the attempt ends; no lockout).
7. Verified submission received → the PC's single confirmation action becomes enabled (Q10). The PC owner confirms once (tray Confirm pairing; state reflected on D3). There is no second Allow/Reject dialog; closing/cancelling the attempt is the rejection (Q10, Q33).
8. Phone Waiting-for-PC phase (A6) completes → auto-advance to A7. Reject/timeout/expiry/cancel → Devices with the reason (Q13).
9. On success the PC stores a Paired Device bound to the Phone's Device Identity; the Phone stores the matching trust material (SPEC §6.6). A same-name Phone with a new Device Identity creates a second entry (Q16).

## 6. Desktop agent surfaces

### D1 — Setup help (not a first-run wizard)

Traceability: FR-10, FR-12.

- The agent starts directly to the tray; there is no blocking first-run wizard and no login autostart in 1.0 — manual start only via launcher/tray, documented as such (Q27, Q34). Autostart is deferred with the installer question (Section 10).
- Prerequisite status and per-OS fix steps live in an on-demand Setup help surface opened from the tray (localhost page, Q33), with this enumerated checklist (review fix 13, closes OQ5; no new product decisions — sourced from SPEC §7, ADR-0003, and the README):
  1. **Windows firewall:** allow Kemon through Windows Defender Firewall when prompted on first listen; no agent-side privilege automation (Q28).
  2. **Wayland portal consent:** approve the one-time RemoteDesktop portal dialog at agent start; consent persists (`persist_mode`/`restore_token`) so reconnects do not re-prompt. On denial/revocation input stops with a clear tray error and never silently falls back; recovery is the tray's **Request input permission again** (D2) or restarting the agent. Compositors without portal v2 may use the documented opt-in only (`KEMON_UINPUT=1`, ADR-0003).
  3. **Linux X11 `uinput` opt-in (never auto-requested):** set `KEMON_UINPUT=1` only for apps that ignore synthetic XTest events; grant write access to `/dev/uinput` by running as root or adding a udev rule (e.g. `KERNEL=="uinput", GROUP="input", MODE="0660"`) plus membership in the `input` group. Without the opt-in, `uinput` is never used.
  4. **Injector status line:** current backend and any input-unavailable reason, mirroring the tray status (D2).
- Failures surface immediately as tray errors regardless of Setup help (Q27): e.g. Wayland denial/revocation, PortalTooOld with the documented opt-in path (ADR-0003), X11 injector failure. No silent fallback from denied/revoked portal consent to `uinput` (ADR-0003, Q29).

### D2 — Tray menu, tray icon, and GNOME launcher entry

Traceability: FR-10, FR-12.

Exact P0 tray menu (Q30), in order:

1. Disabled **Status** line — names the connected Phone when there is one.
2. **Show pairing code** — disabled while Paused; opens a fresh Pairing Attempt and D3 (Section 6, D3).
3. **Confirm pairing** — disabled until a locally-verified Phone submission awaits it (Q10); one-shot.
4. **Paired devices** — opens D5; available while Paused (Q30).
5. **Setup help** — opens D1; available while Paused (Q30).
6. **Request input permission again** — present only in the input-unavailable state; the re-consent path for Q29 (starts a new portal consent request without restarting the agent process manually).
7. **Pause/Resume** — the single stop/start toggle. Pause ends the live Session, releases all held input, and withdraws mDNS and the control/movement servers; Paired Devices and identity persist (HEAD semantics retained). Resume restarts on the configured port; if binding fails the agent stays Paused rather than reporting a false Waiting state.
8. **Quit** — removes the tray icon, stops the LAN servers, exits; Paired Devices persist on disk.

No separate Start item and no Revoke-all item (Q20, Q30). While Paused, Show pairing code is disabled; Paired devices, Setup help, and Quit stay available (Q30).

Tray icon (Q31; review fix 12, closes OQ4): five states with HEAD priority — Paused > Input unavailable (injector error) > Connected > Pairing open > Waiting — with these exact colours: **Connected `#2EAD4B`, Pairing open `#FFD11A`, Input unavailable `#D03238`, Paused `#6E706D`, Waiting `#454745`**. The state is always present in the status line and tooltip text, never colour-only. A **Status: Input unavailable — {reason}** line overrides Connected/Pairing display (but not Paused).

GNOME/launcher (Q32): a `.desktop` launcher entry starts the agent if needed and opens a localhost status page mirroring the tray controls and status, **including Confirm pairing with the same enabled condition as the tray** (review fix 8 — disabled until a verified submission awaits it, Q10 — since the tray may be unavailable). No native window is created in P0; the tray remains the primary surface where a tray is available. The status page is served by the existing loopback admin server — no second server or port (review fix 14, closes OQ8); if the agent cannot start, the launcher opens nothing and the failure is logged.

**Loopback rule (review fix 8):** all localhost surfaces — GNOME status page, D1, D3, D5 — are loopback-only with the existing CSRF-token and Host/Origin protections; none is ever LAN-reachable.

### D3 — Pairing code window

Traceability: FR-03.

- Localhost browser page (loopback-only, Q33; existing CSRF/Host protections retained). Before any Phone connects it shows waiting-for-Phone with the PC IP:port; after hello it shows the Phone Display Name, the six-digit Verification Value, the QR encoding the same value (SPEC §6.2 — QR primary, code fallback), the IP:port, and a visible countdown to the 120-second expiry.
- The 120-second clock starts at Phone hello; an attempt that never receives a hello also expires 2 minutes after opening (Q10). On expiry D3 stays open showing expired with a **New code** button; it does not auto-close (Q15). New code opens a fresh Pairing Attempt (fresh code/value) — this owns the Phone's Request new code prompt (Q15). No silent re-open from the Phone side.
- **Cancel cancels (Q33):** the explicit Cancel button is the cancel action; a best-effort tab-close beacon assists, and the 120-second expiry is the backstop. (Q15's "closing cancels" is amended to Cancel-button-cancels; Section 9.) Cancelling on the Phone likewise cancels the attempt (Q13).
- Confirmation state is shown on D3 once a verified submission awaits or completes the single PC confirmation (Q10); the confirmation action itself is the D2 tray item — or, where the tray is unavailable, the identical Confirm pairing control on the GNOME status page (review fix 8, D2). There is no separate approval dialog surface (D4).

### D4 — Approval (no separate dialog in P0)

Traceability: FR-03.

D4 is **not** a separate P0 surface. The attached document's Allow/Reject dialog does not exist in 1.0 (Q10): approval is the single explicit PC confirmation — tray Confirm pairing (D2), or the identical control on the GNOME status page where the tray is unavailable (review fix 8) — enabled only after a locally-verified submission, showing the Phone Display Name and Verification Value on D3. SPEC §6 requires exactly one explicit PC confirmation; no second approval step is added. Rejection is closing/cancelling the attempt (Cancel on D3 or Phone-side cancel, Q10/Q13/Q33). No answer before expiry is an expiry, handled on D3 and on the Phone per Q15/Q13.

### D5 — Paired devices (PC)

Traceability: FR-11.

- Localhost browser page (loopback-only, CSRF/Host protections, Q33), opened from the tray. Lists every Paired Device by Display Name **and** Device Identity (never name-keyed), marks the live Session, and shows last-connected/online status where known.
- Per entry: inline rename (per-side cosmetic; blank rejected, trimmed, **maximum 64 characters** — review fix 9, same cap as A9; Q18) and a per-device **Revoke** button that is one click with **no confirmation step** (Q20, SPEC §6.8's one-click stale-entry removal). A reinstalled Phone (new Device Identity, same Display Name) appears as a second entry, independently revocable; revoking the stale entry leaves the fresh entry and its Session intact (Q16, SPEC §6.8). There is no tray revoke-all (Q20).
- Revocation is immediate: the entry is deleted, any Session for that Phone ends and its held input is released (SPEC §6.7). The same Phone may pair again later with a fresh code (Q19/Q20). Empty state points to Show pairing code (D3).
- While Paused, D5 remains available read/write for rename/revoke (Q30); the LAN servers being stopped does not hide stored Paired Devices.

## 7. Control session flow (F3)

Traceability: FR-05, FR-06, FR-07, FR-08, FR-09.

- Touchpad gestures and buttons per A7; keyboard per A8/Section 3. Text travels as Unicode over the control channel; special keys/modifiers as key codes layout-independent on the PC (SPEC §5). Clicks, buttons, and text use the reliable control channel; movement/scroll use the unordered movement channel with stale packets discarded (SPEC §8).
- Held keys/buttons live only within a Session: released on connection loss, heartbeat timeout, preemption, revocation, Pause, or explicit Disconnect; a new Session starts with none held and never restores them (SPEC §8, ADR-0004, Q5).
- Normal completion of a drag: press sent before the first held movement delta, release on lift (HEAD behaviour, unchanged).

## 8. Reconnect, Disconnect, and revocation flows (F2/F4)

Traceability: FR-04, FR-11.

- **Reconnect (F2):** on launch (when not explicitly disconnected) and after any drop, the Phone targets the cached last-known address of the last-used Paired Device first, then mDNS re-resolution — never a new Pairing Attempt (SPEC §8). State stays Reconnecting (yellow) throughout, indefinitely; Connected on success. There is no 5-second terminal transition (Q3; SPEC §11 amended, Section 9).
- **Explicit Disconnect:** header overflow or notification Stop (identical semantics, Q4/Q23 correction) → Session stops, held state released, auto-reconnect and auto-open suppressed until explicit Connect (overflow Connect or Paired-row tap, Q23 correction).
- **Revocation from the PC while the Phone is connected:** Session drops immediately (SPEC §6.7); the entry is removed from the Phone's Paired list exactly as in the offline path below (review fix 2), and the Phone surfaces the revoked state (Pairing removed + Pair again, Q3/Q21). Auto-reconnect for that entry stops; a timeout/unreachable PC never triggers this path (Q21).
- **Revocation from the PC while the Phone is offline:** the agent refuses the next connection for that unknown identity. On that explicit refusal, auto-reconnect for the entry stops, the entry is removed from the Phone's Paired list, and the Phone shows Pairing removed with Pair again, which starts the Pairing flow for that PC (Q16/Q21). A timeout/unreachable PC never triggers this path (Q21).
- **Revocation from the Phone (A9 Remove):** confirmation dialog, local entry/keys deleted, best-effort notify-PC, Session stopped if it was the active one (Q19).
- **Preemption (ADR-0004; SPEC §8; review fix 1, closes OQ3):** a PC runs one live Session; a new Session from any Paired Device preempts the running one, releasing its held state and rejecting its further input. The preempted Phone enters **Disconnected** with a reason naming that another device connected, offers **Connect** to take the Session back explicitly, and performs **no auto-reconnect** — otherwise the two Phones would steal the Session back and forth. It stays out of auto-reconnect and auto-open (Q1) until that explicit Connect. The Paired Device entry is unaffected.

## 9. Amendments applied to locked documents

These were recorded during the grill and applied when this spec was written:

1. **SPEC §11 — terminal-after-5s removal (Q3; entry conditions amended by review fix 1):** the "disconnected (red) with a retry button" wording replaced by the three-state model: Reconnecting is a single yellow state with indefinite background auto-retry and no terminal timeout; Disconnected appears only after explicit Disconnect/Stop, preemption by another device, revocation, or when no Paired Device exists, and offers Connect (Pair again when revoked). A preempted Phone never auto-reconnects (Section 2).
2. **SPEC §11 — modifier tap semantics (Q7):** "press and hold, or double-tap to latch" replaced by the Section 3 hybrid model: finger-held momentary; single tap one-shot for the next key; double-tap latched; no modifier press sent by arming/latching/unlatching alone; Win double-tap must not open Start.
3. **DESIGN.md — theme wording (Q38):** "dark mode (selectable in Settings)" replaced by system-following light/dark in 1.0 with no in-app theme selector; manual selection is 1.1 (FR-15).
4. **Cancel-button-cancels (Q15/Q33):** D3 "closing the window cancels pairing" replaced by: explicit Cancel button is the cancel action, tab-close beacon best-effort, 120-second expiry backstop. (No SPEC.md/DESIGN.md text carried the old wording; this amendment is normative in D3 above.)

Conforming SPEC §11 edits made alongside: Settings row now lists only scroll-direction inversion (paired-device management moved to A9/D5 per Q17/Q20), and the connection-status/tray paragraph now matches Sections 2 and 6 (D2). SPEC.md remains the functional/protocol source of truth; DESIGN.md remains the visual source of truth.

## 10. Deferred 1.1 scope (named only — not in any P0 list)

Tracked in issue #14; excluded from every P0 screen and settings list above:

- FR-13: F1–F12 function row and shortcut panel.
- FR-14: media buttons.
- FR-15: expanded settings — sensitivity, pointer acceleration, **in-app theme selector**, vibration.
- FR-16: presentation mode, next/previous slide, laser pointer.
- FR-17: physical volume-key control.
- FR-22/FR-23: in-app/agent version checks.
- Double-tap-hold-drag selection extension (Q8; observed GNOME behaviour is unsupported sequence behaviour in 1.0).
- Login autostart and installer (Q34). Distribution is GitHub Releases only (SPEC §13.9).
- Multi-Session-per-PC input (rejected for 1.0 by ADR-0004, listed here only so it is not reintroduced via screens).

## 11. Narrowed notes (block nothing now)

Review fixes 11–15 closed OQ3–OQ8 in the sections above. OQ1 and OQ2 are narrowed so they block no ticket:

- **OQ1 (narrowed) — Agent download URL constant.** Q26 fixes the destination (single GitHub Releases page). A1 reads the URL from one named constant whose value is set in the release ticket (review fix 15). Blocks: nothing before the release ticket.
- **OQ2 (narrowed) — Copy strings.** Label semantics (short single-line badge labels, "Pairing removed", Connect, hidden-editor TalkBack label, D3/D5/Setup-help text, error explanations) are fully specified above; exact ID/EN strings are written in each screen ticket. Blocks: nothing.

## 12. Traceability (FR → surfaces)

| FR | Requirement (SPEC §9) | Screens / surfaces | Flows |
| --- | --- | --- | --- |
| FR-01 | Automatic mDNS discovery (≤5 s) | A1 (supporting), A2 | F1 |
| FR-02 | Manual IP:port connection | A2, A3 | F1 |
| FR-03 | Pairing: 6-digit code or QR, PC-initiated, 2-min expiry, 5 tries, no lockout, one PC confirmation | A2, A3, A4/A5/A6, D2 (Confirm), D3, D4 (single confirmation, no dialog) | F1 |
| FR-04 | Automatic reconnect (≤5 s target, cached address then mDNS, no new Pairing) | A2, A7, A8 (state) | F2 (Section 8) |
| FR-05 | Touchpad gestures incl. edge scroll strip; scroll direction invertible | A7 (strip + two-finger scroll); Settings adjunct (toggle) | F3 |
| FR-06 | Drag by tap-hold or dedicated Left button | A7 | F3 |
| FR-07 | Android-keyboard text input incl. Unicode/emoji | A8 | F3 |
| FR-08 | Special keys | A8 | F3 |
| FR-09 | Held modifiers, multi-modifier chords and combinations; cleared on disconnect | A8 (model Section 3), A7 header state | F3 |
| FR-10 | Tray agent: start/stop/status, pairing requests, paired devices, pause, quit | D1, D2, D3, D5; A1 (supporting) | Agent (Section 6) |
| FR-11 | Paired-device management both sides; revocation drops Session; stale same-name handling | A2, A9, D2, D5 | F4 (Section 8) |
| FR-12 | Windows 10/11; Linux X11 and Wayland injection paths | D1, D2 (input-unavailable state); surfaced on A7/A8 via Section 6 errors | Agent (Section 6) |

## 13. Decision register (Q1–Q38)

| Q | Decision (short) | Where normative |
| --- | --- | --- |
| Q1 | Launch auto-opens Touchpad for last-used Paired Device unless explicitly disconnected/revoked/none — or preempted, which also suppresses auto-open (review fix 1); rotation/process death restores screen | §1, §2, A7 |
| Q2 | Devices: Paired section always complete (last-used first, offline included) + Discovered unpaired only; Add manually always visible | A2 |
| Q3 | Three states only; Reconnecting indefinite, badge short single-line; Disconnected only on explicit stop/revoke/none — plus preemption (review fix 1: another device connected, Connect to retake, never auto-reconnects); Connect / Pair again actions | §2, §8 |
| Q4 | Back ≠ Disconnect; notification Stop ≡ Disconnect | §2, §8 |
| Q5 | Input disabled + no buffering while not Connected (incl. preempted-Disconnected); held/armed/latched cleared; navigation available | §2 |
| Q6 | No readable typed text on Phone; hidden IME editor only; invisible internal mirror permitted | A8 |
| Q7 | Modifier hybrid (momentary / one-shot / latched); no press on arm/latch alone; settles Win — SPEC §11 amended. Review fix 6: multi-modifier chords explicit (Ctrl+Alt+T), all one-shots consumed by the modifying key, each committed ASCII letter combines while held/latched, double-tap window pinned to Android 300 ms from first lift (closes OQ7) | §3, §9, A7 |
| Q8 | P0 drag = tap-hold 500 ms + Left-button hold; double-tap-hold-drag deferred to 1.1 (#14) | A7, §10 |
| Q9 | ACCESS_LOCAL_NETWORK only API 37+ at targetSdk 37, before first discovery; no-op on SDK 36 | A2 |
| Q10 | One PC confirmation only, after verified submission; no Allow/Reject dialog; clock from hello (+2-min pre-hello expiry) | F1, D3, D4 |
| Q11 | SPEC wins: 5 wrong per attempt then fresh attempt; no lockout; attempts-left only for PC rejections; local SAS mismatch message | A4/A5/A6 |
| Q12 | A3 separate, resolves to Pairing or Touchpad; Pairing defaults to QR | A3, A4/A5/A6 |
| Q13 | Waiting-for-PC is a phase in the one Pairing screen; success → Touchpad; else Devices with reason; Phone cancel cancels attempt | A4/A5/A6 |
| Q14 | Camera denial → code entry with explanation; invalid QR inline error, stays scanning | A4/A5/A6 |
| Q15 | Expiry visible both sides — countdown shown on the Phone Pairing screen as well as D3 (review fix 7); D3 New code in place; Phone Request new code never silent re-opens | A4/A5/A6, D3, F1 |
| Q16 | Already-paired never enters Pairing; re-pair only unpaired/post-revocation; same-name new identity = second entry | A3, A4/A5/A6, D5 |
| Q17 | A9 per-PC screen from Paired row; Settings' Paired-devices section retired; Settings keeps scroll toggle only | A9, §4.1 |
| Q18 | Rename per-side cosmetic, never propagates; blank rejected, trimmed, max 64 chars both sides (review fix 9) | A9, D5 |
| Q19 | Phone Remove requires confirmation dialog; immediate effect; re-pair allowed | A9 |
| Q20 | PC Revoke one click, no confirmation, incl. stale duplicate; no tray revoke-all | D5 |
| Q21 | Explicit identity refusal → stop auto-reconnect, Pairing removed + Pair again, entry removed; timeout never triggers. Review fix 2: revocation while connected removes the entry identically | §8, A9 |
| Q22 | Scroll-invert toggle in Settings only (SPEC wins over attached overflow toggle) | §4.1 |
| Q23 | Disconnect in A7/A8 header overflow; **overflow replaces the Settings gear** (owner correction), Settings inside overflow; Connect while Disconnected; Paired-row tap connects | §2, A7, A8, §4.1 |
| Q24 | Landscape = same Touchpad layout rotated; no landscape-only chrome. Review fix 5: A8 landscape likewise — header and special/modifier panels remain reachable. Amended by Q39: landscape panels fully reachable only with IME dismissed | A7, A8 |
| Q25 | A1 before Devices only when onboarding never completed/skipped AND no Paired Device exists (review fix 3); skippable; step restored; battery banner stays on Devices; notification permission at first Session start, denial non-blocking (review fix 11, closes OQ6) | A1, A2, §2 |
| Q26 | A1 link + QR → single GitHub Releases page via one named URL constant set in the release ticket (review fix 15) | A1, §11 |
| Q27 | No first-run wizard; Setup help on demand from tray with enumerated checklist (review fix 13, closes OQ5); failures still tray errors | D1 |
| Q28 | No privilege automation: OS firewall prompt; uinput documented opt-in only | D1 |
| Q29 | Wayland consent at agent start, persisted token; denial = tray error, no silent uinput fallback; PortalTooOld opt-in per ADR-0003 | D1, D2 |
| Q30 | Exact tray menu (Status / Show pairing code / Confirm pairing / Paired devices / Setup help / Request input permission again / Pause-Resume / Quit); Paused disables Show pairing code only | D2 |
| Q31 | Five tray icon states, HEAD priority, exact colours Connected `#2EAD4B` / Pairing `#FFD11A` / Input unavailable `#D03238` / Paused `#6E706D` / Waiting `#454745` (review fix 12, closes OQ4); state also in text | D2 |
| Q32 | GNOME: `.desktop` entry → existing loopback admin server's status page mirroring tray incl. Confirm pairing under the tray's enabled condition (review fixes 8/14, closes OQ8); no second server; start failure logged, nothing opened; no native window | D2, D3, D4 |
| Q33 | All localhost surfaces (status page, D1, D3, D5) loopback-only with CSRF + Host/Origin; D3 waiting→details phases; Cancel button cancels (amends Q15 closing) | D1, D3, D5, §9 |
| Q34 | No login autostart in 1.0; manual start only; deferred with installer | D1, §10 |
| Q35 | Non-letter input leaves armed/latched untouched; panel Bksp/Del still combinable | §3, A8 |
| Q36 | IME Enter sends Enter key code with modifiers, consumes one-shots, no literal newline | §3, A8 |
| Q37 | Leaving Keyboard clears one-shot, preserves latch (inert on Touchpad); Session end clears all | §3, A8 |
| Q38 | No theme selector in 1.0; follow system light/dark (DESIGN palettes); selector → 1.1 — DESIGN.md amended | §4.1, §9 |
| Q39 | A8 landscape with IME open: header, mode switch, and first special-key row visible/reachable, typing reaches PC; full panels incl. modifiers reachable after dismissing IME; armed/latched state survives IME dismiss/reopen. Portrait unchanged (all panels above IME). Amends review fix 5 / Q24 (owner decision) | A8 |
