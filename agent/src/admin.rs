//! FR-11 PC-side paired-device management, served to the user on this PC
//! only.
//!
//! The tray has no text entry, so rename and per-device revoke live on a
//! small HTTP page bound to **127.0.0.1 only** — it is never reachable from
//! the LAN, and the agent's control/movement ports are the only network
//! listeners. The page is a pure function (`render_page`) plus a thin
//! socket adapter (`serve_admin`), so the behaviour is tested without a
//! browser. Identity is the Device Identity (hex), never the Display Name:
//! a reinstalled Phone gets a second entry even with the same name, and
//! each entry carries its own one-click Revoke for the stale one.
//!
//! CSRF hardening (review finding on #12): loopback binding alone does
//! not stop a malicious web page in the user's browser from POSTing here,
//! so every mutating form carries a random per-agent-run token (generated
//! in [`AdminServer::start`], required on every POST) and requests whose
//! `Host` is not this server's own `127.0.0.1:<port>` origin are rejected
//! outright.

use crate::control::{now_ms, PairingPhase, PairingView, Shared};
use crate::pairing::{qr_with_value_png, PairedDevice, QrPayload};
use crate::tray::{escape_html, TraySnapshot};
use percent_encoding::{percent_decode_str, utf8_percent_encode, NON_ALPHANUMERIC};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::Duration;

/// The port the admin page listens on. Loopback-only; 0 lets the OS pick a
/// free ephemeral port, so it can never collide with the configurable LAN
/// control port. The tray opens the page by the actual bound port.
pub const ADMIN_PORT: u16 = 0;

/// Hard cap on one request head; bigger requests are refused untouched.
const MAX_HEAD_BYTES: usize = 8192;
/// How long [serve_admin] waits for a request before dropping the socket.
const READ_TIMEOUT: Duration = Duration::from_secs(2);

/// The CSRF token field name in every mutating form.
pub const TOKEN_FIELD: &str = "csrf_token";

/// One paired-devices page, live Session marked, with a rename form and a
/// revoke form per entry. Display Names are escaped; the revoke/rename
/// target is the hex Device Identity in a hidden field, never the name.
/// Every form also carries the per-run `csrf_token` (see module docs).
pub fn render_page(
    paired: &[PairedDevice],
    active_device_id: Option<&[u8; 32]>,
    csrf_token: &str,
) -> String {
    let mut body = String::from(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">\
         <title>Kemon paired devices</title>\
         <body style=\"font-family:sans-serif;max-width:640px;margin:48px auto;line-height:1.5\">\
         <h1>Paired devices</h1>",
    );
    if paired.is_empty() {
        body.push_str(
            "<p>No paired devices yet. Choose <strong>Show pairing code</strong> \
             in the tray menu and pair a Phone to list it here.</p>",
        );
    } else {
        body.push_str(
            "<p>Revoking a paired Phone removes it here and ends its Session \
             immediately; the Phone may pair again later with a fresh pairing code.</p>",
        );
        body.push_str("<ul>");
        for device in paired {
            let live = active_device_id.is_some_and(|id| id == &device.device_id);
            let name = escape_html(&device.display_name);
            let id = hex(&device.device_id);
            let live_mark = if live { " (connected)" } else { "" };
            body.push_str(&format!(
                "<li><strong>{name}</strong>{live_mark}<br>\
                 <span style=\"font-family:monospace;font-size:12px\">Device Identity {id}</span>\
                 <form method=\"post\" action=\"/rename\" style=\"display:inline\">\
                 <input type=\"hidden\" name=\"id\" value=\"{id}\">\
                 <input type=\"hidden\" name=\"{TOKEN_FIELD}\" value=\"{csrf_token}\">\
                 <input type=\"text\" name=\"name\" value=\"{name}\" maxlength=\"{MAX_DISPLAY_NAME}\" aria-label=\"New display name\">\
                 <button type=\"submit\">Rename</button></form> \
                 <form method=\"post\" action=\"/revoke\" style=\"display:inline\">\
                 <input type=\"hidden\" name=\"id\" value=\"{id}\">\
                 <input type=\"hidden\" name=\"{TOKEN_FIELD}\" value=\"{csrf_token}\">\
                 <button type=\"submit\">Revoke</button></form></li>",
            ));
        }
        body.push_str("</ul>");
    }
    body.push_str("</body></html>");
    body
}

/// FR-11: the Display Name is cosmetic, but a bound keeps a hostile or
/// corrupt form from growing the persisted entry without limit. Issue #25
/// (Q18/D5, review fix 9): 64 characters, matching the Phone-side A9 cap.
pub const MAX_DISPLAY_NAME: usize = 64;

/// Format a millisecond remainder as `m:ss` for the D3 countdown
/// (ceil, so 61.5 s reads `1:02` and 0 reads `0:00`).
pub fn format_countdown(ms: u128) -> String {
    let secs = ms.div_ceil(1_000);
    format!("{}:{:02}", secs / 60, secs % 60)
}

/// The live D3 pairing page (issue #25): waiting-for-Phone with the PC
/// IP:port before hello; after hello the Phone Display Name, the
/// six-digit value, the QR encoding the same value, the IP:port and a
/// ticking countdown to the hello-anchored 120 s expiry. Expiry keeps
/// the page open with **New code**; **Cancel** cancels the attempt. The
/// confirmation *action* is deliberately absent (Q10/Q33): D3 only
/// *shows* the awaiting/done state — confirming happens in the tray or
/// on the GNOME status page. `pc_fp` is the agent identity fingerprint
/// the QR payload binds (supplied by the server context, not the view,
/// because the attempt does not own PC identity rendering).
pub fn render_pairing(
    view: &PairingView,
    host: &str,
    port: u16,
    pc_name: &str,
    pc_fp: &[u8; 32],
    csrf_token: &str,
) -> String {
    use base64::Engine as _;
    let mut body = String::from(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">\
         <title>Kemon pairing</title>\
         <body style=\"font-family:sans-serif;max-width:640px;margin:48px auto;line-height:1.5\">\
         <h1>Pairing</h1>",
    );
    let address = format!("{host}:{port}");
    let token_field =
        format!("<input type=\"hidden\" name=\"{TOKEN_FIELD}\" value=\"{csrf_token}\">");
    let countdown = |body: &mut String, view: &PairingView| {
        if let Some(ms) = view.expires_in_ms {
            // The ticking element the poll below rewrites every second
            // (issue #25 AC4); the server render is its initial value.
            body.push_str(&format!(
                "<p>Expires in <span id=\"cd\">{}</span> · Kedaluwarsa dalam <span id=\"cd-id\">{}</span></p>",
                format_countdown(ms),
                format_countdown(ms)
            ));
        }
    };
    match view.phase {
        PairingPhase::NoAttempt | PairingPhase::WaitingForPhone => {
            // Spec: the countdown appears after hello (the 120 s clock is
            // hello-anchored); before that D3 just waits with the IP:port.
            body.push_str(&format!(
                "<p>Waiting for a Phone to connect… · Menunggu HP terhubung…</p>\
                 <p>PC address: <strong>{address}</strong></p>"
            ));
        }
        PairingPhase::Expired => {
            body.push_str(&format!(
                "<p><strong>Expired</strong></p>\
                 <p>PC address: <strong>{address}</strong></p>\
                 <form method=\"post\" action=\"/pairing-new\" style=\"display:inline\">\
                 {token_field}<button type=\"submit\">New code · Kode baru</button></form>"
            ));
        }
        _ => {
            let name = view
                .display_name
                .as_deref()
                .map(escape_html)
                .unwrap_or_default();
            let value = view.value.as_deref().unwrap_or("");
            body.push_str(&format!(
                "<p>Phone: <strong>{name}</strong></p>\
                 <p>Verification code: <strong style=\"font-family:monospace;font-size:32px;letter-spacing:4px\">{value}</strong></p>\
                 <p>PC address: <strong>{address}</strong></p>"
            ));
            // The QR encodes the same Verification Value as the digits
            // beside it (SPEC §6.2; QR primary, code fallback). It needs
            // the attempt nonce + PC fingerprint — failures degrade to
            // the digits alone, never a broken page.
            if let (Some(nonce), Some(value)) = (view.nonce, view.value.as_deref()) {
                let payload = QrPayload {
                    version: 1,
                    nonce,
                    value: value.to_owned(),
                    pc_fp: *pc_fp,
                    host: host.to_owned(),
                    port,
                    name: pc_name.to_owned(),
                };
                if let Ok(png) = qr_with_value_png(&payload, value) {
                    body.push_str(&format!(
                        "<img alt=\"Pairing QR code\" style=\"display:block;width:100%;height:auto;max-width:100%;border:1px solid #ccc;image-rendering:pixelated\" \
                         src=\"data:image/png;base64,{}\">",
                        base64::engine::general_purpose::STANDARD.encode(png)
                    ));
                }
            }
            countdown(&mut body, view);
            match view.phase {
                PairingPhase::AwaitingConfirmation => {
                    body.push_str(
                        "<p>Waiting for confirmation on this PC — awaiting confirmation…</p>",
                    );
                }
                PairingPhase::Confirmed => {
                    body.push_str("<p>Confirmed — done. Waiting for the Phone to finish…</p>");
                }
                PairingPhase::AwaitingSubmission => {
                    body.push_str("<p>Enter or scan the code on the Phone.</p>");
                }
                _ => {}
            }
        }
    }
    // Cancel (explicit button cancels; the 120 s expiry is the backstop —
    // Q33). There is deliberately NO tab-close beacon: `pagehide` fires on
    // every poll-triggered reload and on the 303 after New code too, and
    // the navigation-type distinguishing a genuine close from those does
    // not exist for the *first* load's reload — a beacon there cancelled
    // the live attempt on every phase transition, pinning D3 at waiting
    // forever after hello (the #25 AC4 manual failure). Polling ticks the
    // countdown element and reloads on phase change
    // (waiting → hello details → awaiting → done/expired), so the page
    // follows the attempt without manual refresh (AC4).
    let phase_name = match view.phase {
        PairingPhase::NoAttempt => "none",
        PairingPhase::WaitingForPhone => "waiting",
        PairingPhase::AwaitingSubmission => "awaiting-submission",
        PairingPhase::AwaitingConfirmation => "awaiting-confirmation",
        PairingPhase::Confirmed => "confirmed",
        PairingPhase::Expired => "expired",
    };
    body.push_str(&format!(
        "<form method=\"post\" action=\"/pairing-cancel\" style=\"display:inline\">\
         {token_field}<button type=\"submit\">Cancel · Batal</button></form>\
         <script>\
         var CURRENT='{phase_name}';\
         setInterval(function(){{ fetch('/pairing-state', {{headers:{{'Accept':'application/json'}}}}).then(function(r){{return r.json();}}).then(function(s){{ \
         if (s.phase!==CURRENT) {{ location.reload(); return; }} \
         var el=document.getElementById('cd'); if (el) el.textContent=s.countdown; \
         var el2=document.getElementById('cd-id'); if (el2) el2.textContent=s.countdown; \
         }}).catch(function(){{}}); }}, 1000);\
         </script>\
         </body></html>"
    ));
    body
}

/// D1 — Setup help (issue #25, review fix 13): the enumerated checklist
/// sourced from README/SPEC §7/ADR-0003 (no new product decisions), plus
/// the current injector status line mirroring the tray.
pub fn render_setup_help(injector_error: Option<&str>, backend: &str) -> String {
    // Issue #25 (D1.4): backend name + any unavailable reason, mirroring
    // the tray status line.
    let status = match injector_error {
        Some(message) if !message.trim().is_empty() => format!(
            "<p>Injector status: {} — Input unavailable — {}</p>",
            escape_html(backend),
            escape_html(message)
        ),
        _ => format!(
            "<p>Injector status: {} — input injection is available.</p>",
            escape_html(backend)
        ),
    };
    format!(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">\
         <title>Kemon setup help</title>\
         <body style=\"font-family:sans-serif;max-width:640px;margin:48px auto;line-height:1.5\">\
         <h1>Setup help · Bantuan penyiapan</h1>\
         {status}\
         <h2>Checklist</h2>\
         <ol>\
         <li><strong>Windows firewall:</strong> allow Kemon through Windows Defender Firewall \
         when prompted on first listen; the agent never changes firewall settings itself \
         (no agent automation).</li>\
         <li><strong>Wayland portal consent:</strong> approve the one-time RemoteDesktop \
         portal dialog at agent start; consent persists (persisted token) so reconnects do \
         not re-prompt. Denial or revocation stops input with a clear tray error and never \
         silently falls back to uinput; recover with <em>Request input permission again</em> \
         in the tray menu or by restarting the agent. Compositors without portal v2 may use \
         the documented opt-in only (<code>KEMON_UINPUT=1</code>, ADR-0003).</li>\
         <li><strong>Linux X11 uinput opt-in (never auto-requested):</strong> set \
         <code>KEMON_UINPUT=1</code> only for apps that ignore synthetic XTest events; \
         grant write access to <code>/dev/uinput</code> by running as root or adding a \
         udev rule <code>KERNEL==\"uinput\", GROUP=\"input\", MODE=\"0660\"</code> plus \
         membership in the <code>input</code> group. Without the opt-in, uinput is never used.</li>\
         <li><strong>Injector status:</strong> the line above mirrors the tray status.</li>\
         </ol>\
         <p><a href=\"/\">Paired devices</a> · <a href=\"/pairing\">Pairing</a></p>\
         </body></html>"
    )
}

/// The GNOME launcher status page (issue #25, Q32): mirrors the tray
/// controls and status, including Confirm pairing under exactly the
/// tray's enabled condition (review fix 8), the conditional Request
/// input permission again (re-consent without a tray), and
/// Pause/Resume. No Start item, no revoke-all (Q20/Q30). Served by
/// this same loopback server. The page reloads on a short timer so the
/// Confirm gating follows the attempt without manual refresh.
pub fn render_status_page(
    snapshot: &TraySnapshot,
    pc_name: &str,
    port: u16,
    csrf_token: &str,
) -> String {
    let status = crate::tray::derive_status(snapshot);
    let confirm_disabled = if snapshot.confirm_enabled() {
        ""
    } else {
        " disabled"
    };
    let show_disabled = if snapshot.show_pairing_enabled() {
        ""
    } else {
        " disabled"
    };
    let pause_label = if snapshot.paused { "Resume" } else { "Pause" };
    let token_field =
        format!("<input type=\"hidden\" name=\"{TOKEN_FIELD}\" value=\"{csrf_token}\">");
    let request_input = if snapshot.request_input_again_visible() {
        format!(
            " <form method=\"post\" action=\"/input-again\" style=\"display:inline\">\
             {token_field}<button type=\"submit\">Request input permission again · Minta izin input lagi</button></form>"
        )
    } else {
        String::new()
    };
    format!(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">\
         <title>Kemon status</title>\
         <body style=\"font-family:sans-serif;max-width:640px;margin:48px auto;line-height:1.5\">\
         <h1>Kemon</h1>\
         <p>{}</p>\
         <p>{} (port {})</p>\
         <form method=\"post\" action=\"/pairing-show\" style=\"display:inline\">\
         {token_field}<button type=\"submit\"{show_disabled}>Show pairing code</button></form> \
         <form method=\"post\" action=\"/pairing-confirm\" style=\"display:inline\">\
         {token_field}<button type=\"submit\"{confirm_disabled}>Confirm pairing</button></form>{request_input} \
         <a href=\"/\">Paired devices</a> · <a href=\"/setup\">Setup help</a> · \
         <a href=\"/pairing\">Pairing</a>\
         <form method=\"post\" action=\"/pause-toggle\" style=\"display:inline\">\
         {token_field}<button type=\"submit\">{pause_label}</button></form>\
         <script>setInterval(function(){{ location.reload(); }}, 3000);</script>\
         </body></html>",
        escape_html(&status.label()),
        escape_html(pc_name),
        port,
    )
}

/// Normalise a rename request: trim, reject empty, cap length. Returns the
/// name to store, or `None` when the request must be refused.
pub fn clean_display_name(raw: &str) -> Option<String> {
    let name = raw.trim();
    if name.is_empty() || name.chars().count() > MAX_DISPLAY_NAME {
        return None;
    }
    Some(name.to_owned())
}

/// A fresh per-agent-run CSRF token (32 random bytes, hex). Generated once
/// when the admin page starts; a restart mints a new one, so a token
/// captured from an earlier run is useless.
pub fn new_csrf_token() -> String {
    use rand::RngCore;
    let mut bytes = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    hex(&bytes)
}

/// Constant-time token equality, so the check does not leak the token by
/// timing. Lengths are compared first (both are 64-hex by construction).
fn token_matches(expected: &str, provided: Option<&str>) -> bool {
    let Some(provided) = provided else {
        return false;
    };
    let (a, b) = (expected.as_bytes(), provided.as_bytes());
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for i in 0..a.len() {
        diff |= a[i] ^ b[i];
    }
    diff == 0
}

/// The only `Host` this server answers to: its own loopback origin. A
/// request addressed here under a foreign/leaked name (DNS rebinding) is
/// rejected — the browser sends the authority it navigated to, and any
/// other value is not this page's origin.
fn host_matches(host_header: Option<&str>, expected_authority: &str) -> bool {
    host_header.is_some_and(|host| host.trim().eq_ignore_ascii_case(expected_authority))
}

/// Reject any request whose `Origin` (when present) is not this
/// server's own loopback origin. Browsers always send `Origin` on
/// POSTs; a present-but-foreign Origin is exactly the cross-site case
/// the CSRF token also stops, so this is defence in depth (Q33).
fn origin_matches(origin_header: Option<&str>, expected_authority: &str) -> bool {
    match origin_header {
        None => true,
        Some(origin) => {
            let origin = origin.trim();
            origin == format!("http://{expected_authority}")
                || origin == format!("https://{expected_authority}")
        }
    }
}

/// Read one header (case-insensitive name) from a request head.
fn header_value(head: &str, name: &str) -> Option<String> {
    for line in head.lines() {
        if let Some((key, value)) = line.split_once(':') {
            if key.trim().eq_ignore_ascii_case(name) {
                return Some(value.trim().to_owned());
            }
        }
    }
    None
}

/// Apply one admin action (`rename`/`revoke`, plus the issue #25
/// tray-mirroring actions from the status page) against `shared`. The
/// CSRF token is verified **before** anything mutates: a missing or
/// wrong token is 403 and leaves everything untouched. Returns the HTTP
/// status: 303 on success, 400 for a malformed request, 403 for a bad
/// token, 404 for an unknown device, 409 when nothing awaits
/// confirmation, 501 for any other action.
///
/// The pairing actions need a fresh nonce for `pairing-new` and the
/// PC name/port for nothing here (rendering owns those); the nonce is
/// minted by the caller via `new_nonce` so tests stay deterministic.
pub fn apply_action(shared: &Shared, csrf_token: &str, action: &str, body: &str) -> u16 {
    apply_action_with_nonce(shared, csrf_token, action, body, || {
        let mut nonce = [0u8; 16];
        use rand::RngCore as _;
        rand::rngs::OsRng.fill_bytes(&mut nonce);
        nonce
    })
}

/// Deterministic-nonce variant of [`apply_action`] (test seam).
pub fn apply_action_with_nonce(
    shared: &Shared,
    csrf_token: &str,
    action: &str,
    body: &str,
    new_nonce: impl Fn() -> [u8; 16],
) -> u16 {
    let fields = parse_form(body);
    if !token_matches(csrf_token, fields.get(TOKEN_FIELD).map(String::as_str)) {
        return 403;
    }
    match action {
        // Issue #25 (Q32): the GNOME status page's Confirm pairing, under
        // exactly the tray's gate — [`Shared::pc_confirm`] succeeds only
        // while a verified submission awaits it.
        "pairing-confirm" => {
            if shared.pc_confirm(now_ms()) {
                303
            } else {
                409
            }
        }
        // Issue #25 (Q30/D3): open a fresh Pairing Attempt (tray "Show
        // pairing code" / status page / D3 New code share this path).
        "pairing-show" | "pairing-new" => {
            if shared.is_paused() {
                return 409;
            }
            shared.open_attempt(now_ms(), new_nonce());
            303
        }
        // Issue #25 (Q33): D3 Cancel (and the pagehide beacon) end the
        // attempt for good.
        "pairing-cancel" => {
            shared.cancel_attempt();
            303
        }
        // Issue #25 (Q32): the status page's Pause/Resume toggle.
        "pause-toggle" => {
            shared.toggle_pause();
            303
        }
        // Issue #25 (Q29/D2): the status page's Request-input control —
        // the tray-less GNOME desktop's re-consent path (same delegate
        // as the tray item).
        "input-again" => {
            shared.request_input_permission_again();
            303
        }
        "revoke" | "rename" => {
            let Some(id) = fields.get("id").and_then(|id| unhex(id)) else {
                return 400;
            };
            if action == "revoke" {
                if shared.revoke_device(&id) {
                    303
                } else {
                    404
                }
            } else {
                let Some(name) = fields.get("name").and_then(|n| clean_display_name(n)) else {
                    return 400;
                };
                match shared.rename_device(&id, &name) {
                    Some(_) => 303,
                    None => 404,
                }
            }
        }
        _ => 501,
    }
}

/// Parse an `application/x-www-form-urlencoded` body into fields. `+` is a
/// space, `%XX` is a byte, everything is UTF-8 (lossy pieces are dropped).
fn parse_form(body: &str) -> std::collections::HashMap<String, String> {
    let mut fields = std::collections::HashMap::new();
    for pair in body.split('&') {
        let Some((key, raw)) = pair.split_once('=') else {
            continue;
        };
        let decode = |raw: &str| -> String {
            let spaced = raw.replace('+', " ");
            percent_decode_str(&spaced).decode_utf8_lossy().into_owned()
        };
        fields.insert(decode(key), decode(raw));
    }
    fields
}

/// Percent-encode a form value for the page's hidden fields / attributes.
pub fn form_encode(value: &str) -> String {
    utf8_percent_encode(value, NON_ALPHANUMERIC).to_string()
}

fn hex(bytes: &[u8; 32]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(64);
    for byte in bytes {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

fn unhex(text: &str) -> Option<[u8; 32]> {
    if text.len() != 64 {
        return None;
    }
    let mut out = [0u8; 32];
    for (i, chunk) in text.as_bytes().chunks_exact(2).enumerate() {
        let hi = (chunk[0] as char).to_digit(16)?;
        let lo = (chunk[1] as char).to_digit(16)?;
        out[i] = ((hi << 4) | lo) as u8;
    }
    Some(out)
}

/// Everything the loopback pages need beyond `Shared`: the PC identity
/// facts the tray already knows. Carried into the server so D1/D3/status
/// render identically from the tray and the GNOME launcher (issue #25).
#[derive(Debug, Clone)]
pub struct ServerContext {
    pub pc_name: String,
    /// The control port Phones dial (shown on D3/status).
    pub control_port: u16,
    /// The LAN address the QR payload points Phones at, when known.
    pub lan_host: String,
    pub pc_fp: [u8; 32],
}

impl Default for ServerContext {
    fn default() -> Self {
        Self {
            pc_name: "Kemon PC".into(),
            control_port: 47840,
            lan_host: "127.0.0.1".into(),
            pc_fp: [0; 32],
        }
    }
}

/// The admin page server. Binds 127.0.0.1 only; `stop()` joins the thread.
pub struct AdminServer {
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
    port: u16,
    /// The per-run CSRF token embedded in every form (see module docs).
    csrf_token: String,
}

impl AdminServer {
    /// Start on 127.0.0.1:`port` (0 = an ephemeral port, for tests). Mints
    /// a fresh CSRF token for this run.
    pub fn start(port: u16, shared: Arc<Shared>) -> Result<Self, std::io::Error> {
        Self::start_with_token_and_context(port, shared, new_csrf_token(), ServerContext::default())
    }

    /// Start with the PC identity context the D1/D3/status pages render
    /// (issue #25). `main` supplies the real name/port/fingerprint.
    pub fn start_with_context(
        port: u16,
        shared: Arc<Shared>,
        context: ServerContext,
    ) -> Result<Self, std::io::Error> {
        Self::start_with_token_and_context(port, shared, new_csrf_token(), context)
    }

    /// Test seam: start with a caller-supplied token so tests can mint
    /// valid/invalid requests deterministically.
    pub fn start_with_token(
        port: u16,
        shared: Arc<Shared>,
        csrf_token: String,
    ) -> Result<Self, std::io::Error> {
        Self::start_with_token_and_context(port, shared, csrf_token, ServerContext::default())
    }

    fn start_with_token_and_context(
        port: u16,
        shared: Arc<Shared>,
        csrf_token: String,
        context: ServerContext,
    ) -> Result<Self, std::io::Error> {
        let listener = TcpListener::bind(("127.0.0.1", port))?;
        let addr = listener.local_addr()?;
        listener.set_nonblocking(true)?;
        let bound_port = addr.port();
        let authority = format!("127.0.0.1:{bound_port}");
        let stop = Arc::new(AtomicBool::new(false));
        let thread_stop = stop.clone();
        let token_for_thread = csrf_token.clone();
        let thread = thread::spawn(move || {
            while !thread_stop.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        let shared = shared.clone();
                        let authority = authority.clone();
                        let token = token_for_thread.clone();
                        let context = context.clone();
                        thread::spawn(move || {
                            let _ =
                                handle_connection(stream, &shared, &token, &authority, &context);
                        });
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(50));
                    }
                    Err(_) => break,
                }
            }
        });
        Ok(Self {
            stop,
            thread: Some(thread),
            port: bound_port,
            csrf_token,
        })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    /// Issue #25 (Q32): the status-page URL the GNOME launcher opens.
    pub fn status_url(&self) -> String {
        format!("http://127.0.0.1:{}/status", self.port)
    }

    /// Issue #25 (Q32): publish this run's admin URL where the GNOME
    /// launcher (`kemon-launch`) can find it without a second server or
    /// a fixed port. Written to `<data_dir>/admin-url.txt`; the launcher
    /// reads it, verifies the server answers, and only then opens the
    /// page. Best-effort: a failed write just means the launcher logs
    /// and opens nothing.
    pub fn publish_url(&self, data_dir: &std::path::Path) {
        let path = data_dir.join("admin-url.txt");
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let body = format!("{}\n", format!("http://127.0.0.1:{}/", self.port));
        let _ = std::fs::write(&path, body);
    }

    /// The per-run CSRF token this server requires on mutating POSTs.
    pub fn csrf_token(&self) -> &str {
        &self.csrf_token
    }

    pub fn stop(mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

impl Drop for AdminServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

/// The list page from one consistent `Shared` snapshot (FR-11).
fn list_page(shared: &Shared, csrf_token: &str) -> String {
    let snap = shared.tray_snapshot(now_ms());
    render_page(&snap.paired, snap.active_device_id.as_ref(), csrf_token)
}

fn handle_connection(
    mut stream: std::net::TcpStream,
    shared: &Shared,
    csrf_token: &str,
    expected_authority: &str,
    context: &ServerContext,
) -> std::io::Result<()> {
    stream.set_read_timeout(Some(READ_TIMEOUT))?;
    let mut head = Vec::new();
    let mut buf = [0u8; 1024];
    // Read until the form body is complete (headers + Content-Length) or
    // the cap is reached. Our forms are tiny, but a browser may split the
    // request across TCP segments. A read timeout means the request is
    // stalled: Windows surfaces it as TimedOut, Linux as WouldBlock
    // (EAGAIN) -- both just end this read (the `?` would otherwise drop
    // the connection with nothing written, which is also fine, but the
    // explicit branch keeps the behaviour identical on both platforms).
    loop {
        let n = match stream.read(&mut buf) {
            Ok(n) => n,
            Err(error) if crate::control::is_poll_timeout(&error) => break,
            Err(error) => return Err(error),
        };
        if n == 0 {
            break;
        }
        head.extend_from_slice(&buf[..n]);
        if head.len() > MAX_HEAD_BYTES {
            break;
        }
        if let Some(sep) = head.windows(4).position(|w| w == b"\r\n\r\n") {
            let expected = content_length(&head[..sep + 4]);
            if head.len() >= sep + 4 + expected {
                break;
            }
        }
    }
    let text = String::from_utf8_lossy(&head);
    // Origin gate first, for every route (DNS-rebinding defence): only a
    // request addressed to this server's own loopback authority is served;
    // a foreign Host is refused before routing, token or mutation.
    if !host_matches(header_value(&text, "host").as_deref(), expected_authority)
        || !origin_matches(header_value(&text, "origin").as_deref(), expected_authority)
    {
        let _ = stream.write_all(
            b"HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: 9\r\nConnection: close\r\n\r\nForbidden",
        );
        return Ok(());
    }
    let mut parts = text.splitn(3, ' ');
    let method = parts.next().unwrap_or("");
    let path = parts.next().unwrap_or("").split('?').next().unwrap_or("");
    let (status, headers, body) = match (method, path) {
        ("GET", "/") => (
            200u16,
            "text/html; charset=utf-8",
            list_page(shared, csrf_token),
        ),
        ("GET", "/setup") => (
            200,
            "text/html; charset=utf-8",
            render_setup_help(
                shared.injector_error().as_deref(),
                shared.injector_backend_label(),
            ),
        ),
        ("GET", "/pairing") => (
            200,
            "text/html; charset=utf-8",
            render_pairing(
                &shared.pairing_state(now_ms()),
                &context.lan_host,
                context.control_port,
                &context.pc_name,
                &context.pc_fp,
                csrf_token,
            ),
        ),
        ("GET", "/status") => (
            200,
            "text/html; charset=utf-8",
            render_status_page(
                &shared.tray_snapshot(now_ms()),
                &context.pc_name,
                context.control_port,
                csrf_token,
            ),
        ),
        ("GET", "/pairing-state") => {
            let view = shared.pairing_state(now_ms());
            let phase = match view.phase {
                PairingPhase::NoAttempt => "none",
                PairingPhase::WaitingForPhone => "waiting",
                PairingPhase::AwaitingSubmission => "awaiting-submission",
                PairingPhase::AwaitingConfirmation => "awaiting-confirmation",
                PairingPhase::Confirmed => "confirmed",
                PairingPhase::Expired => "expired",
            };
            let countdown = view.expires_in_ms.map(format_countdown).unwrap_or_default();
            (
                200,
                "application/json",
                format!("{{\"phase\":\"{phase}\",\"countdown\":\"{countdown}\"}}"),
            )
        }
        ("POST", "/rename") | ("POST", "/revoke") => {
            let action = &path[1..];
            let form = form_body(&text);
            let code = apply_action(shared, csrf_token, action, &form);
            (code, "text/plain; charset=utf-8", String::new())
        }
        ("POST", "/pairing-confirm")
        | ("POST", "/pairing-show")
        | ("POST", "/pairing-new")
        | ("POST", "/pairing-cancel")
        | ("POST", "/pause-toggle")
        | ("POST", "/input-again") => {
            let action = &path[1..];
            let form = form_body(&text);
            let code = apply_action(shared, csrf_token, action, &form);
            // Pairing actions land back on the page the user came from.
            (code, "text/plain; charset=utf-8", String::new())
        }
        // No `/pairing-cancel-beacon` route (#25 AC4): a tab-close beacon
        // cannot distinguish a genuine close from the poll's reloads, so
        // it cancelled live attempts. Cancel is the explicit button only.
        _ => (404, "text/plain; charset=utf-8", "Not found".into()),
    };
    let reason = http_reason(status);
    let mut response = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: {headers}\r\nContent-Length: {}\r\nConnection: close\r\n",
        body.len(),
    );
    if status == 303 {
        // Land back on the page the action came from (D5 list by default).
        let location = match path {
            "/pairing-confirm" | "/pairing-show" | "/pairing-new" | "/pairing-cancel" => "/pairing",
            "/pause-toggle" | "/input-again" => "/status",
            _ => "/",
        };
        response.push_str(&format!("Location: {location}\r\n"));
    }
    response.push_str("\r\n");
    stream.write_all(response.as_bytes())?;
    stream.write_all(body.as_bytes())?;
    stream.flush()?;
    Ok(())
}

/// The `Content-Length` of a request head, or 0 when absent/unparseable.
fn content_length(head: &[u8]) -> usize {
    let text = String::from_utf8_lossy(head);
    for line in text.split("\r\n") {
        if let Some((name, value)) = line.split_once(':') {
            if name.eq_ignore_ascii_case("content-length") {
                return value.trim().parse().unwrap_or(0);
            }
        }
    }
    0
}

/// The form body of a request whose head (and small body) already arrived.
/// Our forms are tiny (`id=…&name=…`), far under the head cap.
fn form_body(head_and_body: &str) -> String {
    match head_and_body.split_once("\r\n\r\n") {
        Some((_, body)) => body.trim().to_owned(),
        None => String::new(),
    }
}

fn http_reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        303 => "See Other",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        501 => "Not Implemented",
        _ => "Error",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::control::Shared;
    use crate::pairing::fingerprint;
    use std::io::{Read as _, Write as _};

    fn device(name: &str, seed: &[u8]) -> PairedDevice {
        PairedDevice {
            device_id: fingerprint(seed),
            display_name: name.into(),
            pc_fp: [0; 32],
            movement_key: [0; 32],
            created_at_ms: 0,
        }
    }

    fn shared_with(devices: Vec<PairedDevice>) -> (Shared, std::path::PathBuf) {
        let dir = std::env::temp_dir().join(format!(
            "kemon-admin-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let shared = Shared::new([0; 32], dir.clone());
        for device in devices {
            shared.remember(device);
        }
        (shared, dir)
    }

    const TEST_TOKEN: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    fn with_token(body: &str) -> String {
        format!("{body}&{TOKEN_FIELD}={TEST_TOKEN}")
    }

    #[test]
    fn max_is_64_in_the_form_too() {
        // AC7 at the form seam: the rename input carries maxlength="64".
        let html = render_page(&[device("Galaxy", b"phone a cert")], None, TEST_TOKEN);
        assert!(
            html.contains("maxlength=\"64\""),
            "form maxlength must be 64: {html}"
        );
    }

    #[test]
    fn d3_waiting_phase_shows_waiting_copy_and_the_pc_address() {
        // D3 before hello: waiting copy (EN+ID per issue #25) + PC IP:port +
        // Cancel, and no code/QR yet.
        let view = crate::control::PairingView {
            phase: crate::control::PairingPhase::WaitingForPhone,
            display_name: None,
            value: None,
            expires_in_ms: Some(119_000),
            nonce: None,

        };
        let html = render_pairing(
            &view,
            "192.168.1.20",
            47840,
            "LivingRoomPC",
            &[7u8; 32],
            TEST_TOKEN,
        );
        assert!(html.contains("Waiting for a Phone to connect"), "{html}");
        assert!(html.contains("Menunggu HP terhubung"), "{html}");
        assert!(html.contains("192.168.1.20:47840"), "{html}");
        assert!(html.contains("action=\"/pairing-cancel\""), "{html}");
        assert!(!html.contains("<img"), "no QR before hello: {html}");
    }

    #[test]
    fn d3_after_hello_shows_name_code_qr_countdown_and_no_approve_button() {
        // D3 after hello: Phone Display Name (escaped), the 6-digit value,
        // QR (same value), IP:port and a ticking countdown; Cancel present;
        // NO approve/confirm action on D3 (Q10/Q33 — confirm lives in the
        // tray / GNOME status page only).
        let view = crate::control::PairingView {
            phase: crate::control::PairingPhase::AwaitingConfirmation,
            display_name: Some("Pixel <8>".into()),
            value: Some("868366".into()),
            expires_in_ms: Some(61_500),
            nonce: Some([1u8; 16]),

        };
        let html = render_pairing(
            &view,
            "192.168.1.20",
            47840,
            "LivingRoomPC",
            &[7u8; 32],
            TEST_TOKEN,
        );
        assert!(html.contains("Pixel &lt;8&gt;"), "name escaped: {html}");
        assert!(html.contains("868366"), "six-digit value shown: {html}");
        assert!(html.contains("192.168.1.20:47840"), "{html}");
        assert!(
            html.contains("Expires in <span id=\"cd\">1:02</span>"),
            "countdown mm:ss in the ticking element (61.5s rounds up): {html}"
        );
        assert!(
            html.contains("Kedaluwarsa dalam <span id=\"cd-id\">1:02</span>"),
            "ID countdown: {html}"
        );
        assert!(
            html.contains("awaiting"),
            "confirmation state shown: {html}"
        );
        assert!(
            html.contains("New code") || html.contains("action=\"/pairing-cancel\""),
            "cancel/new-code controls: {html}"
        );
        assert!(
            !html.contains("action=\"/pairing-confirm\""),
            "D3 has no approve button: {html}"
        );
        assert!(
            !html.contains(">Confirm<"),
            "no Confirm button on D3: {html}"
        );
        assert!(
            html.contains("<img"),
            "QR rendered after hello (same value): {html}"
        );
        assert!(
            html.contains(&format!("name=\"{TOKEN_FIELD}\"")),
            "CSRF token on forms: {html}"
        );
    }

    #[test]
    fn d3_expired_phase_offers_new_code_and_stays_open() {
        let view = crate::control::PairingView {
            phase: crate::control::PairingPhase::Expired,
            display_name: Some("Phone".into()),
            value: Some("868366".into()),
            expires_in_ms: Some(0),
            nonce: Some([1u8; 16]),

        };
        let html = render_pairing(&view, "192.168.1.20", 47840, "PC", &[7u8; 32], TEST_TOKEN);
        assert!(html.contains("Expired"), "{html}");
        assert!(
            html.contains("action=\"/pairing-new\""),
            "New code button: {html}"
        );
        assert!(html.contains("New code"), "EN label: {html}");
        assert!(html.contains("Kode baru"), "ID label: {html}");
    }

    #[test]
    fn d1_setup_help_carries_the_enumerated_checklist_with_the_udev_rule_verbatim() {
        // Review fix 13: the four checklist items, the udev rule verbatim,
        // the opt-in env var, and the current injector status line.
        let html = render_setup_help(
            Some("Wayland input permission was denied"),
            "RemoteDesktop portal EIS (Wayland)",
        );
        assert!(
            html.contains("Windows") && html.contains("firewall"),
            "firewall item: {html}"
        );
        assert!(
            html.contains("Wayland") && html.contains("portal"),
            "portal item: {html}"
        );
        assert!(html.contains("KEMON_UINPUT=1"), "uinput opt-in: {html}");
        assert!(
            html.contains("KERNEL==\"uinput\", GROUP=\"input\", MODE=\"0660\""),
            "udev rule verbatim: {html}"
        );
        assert!(html.contains("/dev/uinput"), "uinput device: {html}");
        assert!(
            html.contains("Wayland input permission was denied"),
            "status line: {html}"
        );
        assert!(html.contains("Bantuan penyiapan"), "ID heading: {html}");
    }

    #[test]
    fn status_page_mirrors_tray_with_confirm_gated_on_the_same_condition() {
        // Q32/review fix 8: the GNOME status page mirrors the tray controls
        // including Confirm pairing under the same enabled condition; the
        // Start/Revoke-all items do not exist here either (Q20/Q30).
        let snap = crate::tray::TraySnapshot {
            paused: false,
            pairing_open: true,
            active_device_id: None,
            paired: vec![],
            injector_error: None,
            awaiting_confirmation: false,
        };
        let html = render_status_page(&snap, "LivingRoomPC", 47840, TEST_TOKEN);
        assert!(html.contains("Confirm pairing"), "button present: {html}");
        assert!(
            html.contains("disabled"),
            "disabled until a verified submission awaits it: {html}"
        );
        assert!(
            !html.contains("Revoke all") && !html.contains("Revoke paired devices"),
            "no revoke-all: {html}"
        );
        assert!(!html.contains(">Start<"), "no Start item: {html}");
        assert!(html.contains("Setup help"), "setup help link: {html}");
        assert!(html.contains("Show pairing code"), "pairing action: {html}");

        let awaiting = crate::tray::TraySnapshot {
            awaiting_confirmation: true,
            ..snap.clone()
        };
        let html = render_status_page(&awaiting, "LivingRoomPC", 47840, TEST_TOKEN);
        assert!(
            html.contains("action=\"/pairing-confirm\"") && !html.contains("disabled"),
            "enabled exactly while awaiting confirmation: {html}"
        );
    }

    #[test]
    fn page_lists_every_entry_by_identity_with_revoke_and_rename_forms() {
        // FR-11/§6.8: a reinstalled Phone is a second entry with the same
        // Display Name; both stay listed, each with its own one-click revoke.
        let stale = device("Pixel 8", b"old phone cert");
        let fresh = device("Pixel 8", b"new phone cert");
        let html = render_page(
            &[stale.clone(), fresh.clone()],
            Some(&fresh.device_id),
            TEST_TOKEN,
        );

        assert_eq!(
            html.matches("<strong>Pixel 8</strong>").count(),
            2,
            "both entries listed (the name also appears in the rename input value)"
        );
        assert!(html.contains(&format!("Device Identity {}", hex(&stale.device_id))));
        assert!(html.contains(&format!("Device Identity {}", hex(&fresh.device_id))));
        assert!(html.contains(&format!("name=\"id\" value=\"{}\"", hex(&stale.device_id))));
        assert!(html.contains(&format!("name=\"id\" value=\"{}\"", hex(&fresh.device_id))));
        assert!(html.contains("(connected)"));
        assert!(html.contains("action=\"/revoke\""));
        assert!(html.contains("action=\"/rename\""));
        // CSRF: both forms carry the per-run token.
        assert_eq!(html.matches(&format!("name=\"{TOKEN_FIELD}\"")).count(), 4);
        assert!(html.contains(&format!("name=\"{TOKEN_FIELD}\" value=\"{TEST_TOKEN}\"")));
    }

    #[test]
    fn page_escapes_display_names() {
        let evil = device("<script>alert(1)</script>", b"evil cert");
        let html = render_page(&[evil], None, TEST_TOKEN);
        assert!(!html.contains("<script>alert(1)</script>"));
        assert!(html.contains("&lt;script&gt;"));
    }

    #[test]
    fn page_says_so_when_none_are_paired() {
        let html = render_page(&[], None, TEST_TOKEN);
        assert!(html.contains("No paired devices yet"));
        assert!(!html.contains("Revoke"));
    }

    #[test]
    fn revoking_the_stale_entry_leaves_the_fresh_one_and_its_session() {
        // FR-11 acceptance at the admin seam: one-click revoke of the stale
        // same-named entry removes exactly that identity.
        let stale = device("Pixel 8", b"stale phone cert");
        let fresh = device("Pixel 8", b"fresh phone cert");
        let (shared, dir) = shared_with(vec![stale.clone(), fresh.clone()]);
        let body = with_token(&format!("id={}", hex(&stale.device_id)));

        assert_eq!(apply_action(&shared, TEST_TOKEN, "revoke", &body), 303);
        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![fresh.clone()]);
        // Revoking again is a clean 404, not a silent success.
        assert_eq!(apply_action(&shared, TEST_TOKEN, "revoke", &body), 404);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn rename_is_cosmetic_and_does_not_replace_by_name() {
        // FR-11: renaming one entry never touches a same-named other entry.
        let a = device("Galaxy", b"phone a cert");
        let b = device("Galaxy", b"phone b cert");
        let (shared, dir) = shared_with(vec![a.clone(), b.clone()]);
        let body = with_token(&format!(
            "id={}&name={}",
            hex(&a.device_id),
            form_encode("Galaxy (old)")
        ));

        assert_eq!(apply_action(&shared, TEST_TOKEN, "rename", &body), 303);
        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired.len(), 2);
        assert_eq!(paired[0].display_name, "Galaxy (old)");
        assert_eq!(paired[1].display_name, "Galaxy");
        assert_eq!(paired[0].device_id, a.device_id);
        assert_eq!(paired[1].device_id, b.device_id);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_blank_or_overlong_rename_is_refused_and_unknown_ids_404() {
        let a = device("Galaxy", b"phone a cert");
        let (shared, dir) = shared_with(vec![a.clone()]);

        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &with_token(&format!("id={}&name=%20%20", hex(&a.device_id)))
            ),
            400,
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &with_token(&format!("id={}&name={}", hex(&a.device_id), "x".repeat(65)))
            ),
            400,
            "65 chars exceeds the 64-char D5 cap",
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &with_token(&format!("id={}&name={}", hex(&a.device_id), "x".repeat(64)))
            ),
            303,
            "64 chars is accepted (AC7)",
        );
        assert_eq!(
            shared.paired.lock().unwrap()[0].display_name,
            "x".repeat(64)
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &with_token(&format!("id={}&name=New", hex(&fingerprint(b"ghost"))))
            ),
            404,
        );
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "revoke", &with_token("id=not-hex")),
            400
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "bogus",
                &with_token(&format!("id={}", hex(&a.device_id)))
            ),
            501,
        );
        assert_eq!(
            shared.paired.lock().unwrap()[0].display_name,
            "x".repeat(64),
            "the accepted 64-char rename stuck; the refused ones did not"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_post_without_the_csrf_token_cannot_rename_or_revoke() {
        // Review finding (#12): a cross-site POST from another page in the
        // user's browser must not mutate anything — missing token, wrong
        // token and a token from another run all refuse with 403 before
        // any rename/revoke is applied.
        let phone = device("Galaxy", b"victim phone cert");
        let (shared, dir) = shared_with(vec![phone.clone()]);

        // Missing token entirely.
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "revoke",
                &format!("id={}", hex(&phone.device_id))
            ),
            403,
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &format!("id={}&name=Hacked", hex(&phone.device_id))
            ),
            403,
        );
        // Wrong token (another run's, or garbage).
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "revoke",
                &format!(
                    "id={}&{TOKEN_FIELD}={}",
                    hex(&phone.device_id),
                    "f".repeat(64)
                )
            ),
            403,
        );
        assert_eq!(
            apply_action(
                &shared,
                TEST_TOKEN,
                "rename",
                &format!("id={}&{TOKEN_FIELD}=x&name=Hacked", hex(&phone.device_id))
            ),
            403,
        );
        // Nothing mutated: still paired, still named Galaxy.
        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![phone]);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn tokens_are_per_run_random_and_compared_exactly() {
        let a = new_csrf_token();
        let b = new_csrf_token();
        assert_eq!(a.len(), 64);
        assert_ne!(a, b, "each agent run mints a fresh token");
        assert!(token_matches(&a, Some(&a)));
        assert!(!token_matches(&a, Some(&b)));
        assert!(!token_matches(&a, None));
        assert!(!token_matches(&a, Some("")));
    }

    #[test]
    fn host_must_be_this_servers_loopback_authority() {
        assert!(host_matches(Some("127.0.0.1:47840"), "127.0.0.1:47840"));
        assert!(host_matches(Some(" 127.0.0.1:47840 "), "127.0.0.1:47840"));
        assert!(!host_matches(Some("evil.example.com"), "127.0.0.1:47840"));
        assert!(!host_matches(Some("127.0.0.1:9999"), "127.0.0.1:47840"));
        assert!(!host_matches(Some("localhost:47840"), "127.0.0.1:47840"));
        assert!(!host_matches(None, "127.0.0.1:47840"));
    }

    #[test]
    fn clean_display_name_trims_caps_and_rejects_blank() {
        // Q18/D5 (review fix 9): the cap is 64 characters on both sides —
        // 64 accepted, 65 refused. The old 128 cap is gone.
        assert_eq!(MAX_DISPLAY_NAME, 64);
        assert_eq!(
            clean_display_name("  Living Room Phone  ").as_deref(),
            Some("Living Room Phone")
        );
        assert_eq!(clean_display_name(""), None);
        assert_eq!(clean_display_name("   "), None);
        assert_eq!(clean_display_name(&"x".repeat(65)), None);
        assert_eq!(
            clean_display_name(&"x".repeat(64)).map(|s| s.len()),
            Some(64)
        );
        // The cap counts characters, not bytes.
        assert_eq!(
            clean_display_name(&"é".repeat(64)).map(|s| s.chars().count()),
            Some(64)
        );
        assert_eq!(clean_display_name(&"é".repeat(65)), None);
    }

    #[test]
    fn form_parsing_decodes_plus_and_percent() {
        let fields = parse_form("id=abc&name=Living+Room%20Phone+%C3%A9");
        assert_eq!(fields.get("id").map(String::as_str), Some("abc"));
        assert_eq!(
            fields.get("name").map(String::as_str),
            Some("Living Room Phone é")
        );
    }

    #[test]
    fn hex_round_trips_and_rejects_garbage() {
        let id = fingerprint(b"phone cert");
        assert_eq!(unhex(&hex(&id)), Some(id));
        assert_eq!(unhex("zz"), None);
        assert_eq!(unhex(&"ab".repeat(31)), None);
    }

    fn http(port: u16, request: &str) -> String {
        use std::net::TcpStream;
        let mut stream = TcpStream::connect(("127.0.0.1", port)).expect("connect");
        stream.write_all(request.as_bytes()).unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).unwrap();
        response
    }

    fn post(port: u16, host: &str, path: &str, body: &str) -> String {
        http(
            port,
            &format!(
                "POST {path} HTTP/1.1\r\nHost: {host}\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: {}\r\n\r\n{body}",
                body.len()
            ),
        )
    }

    // Regression (#25 AC4 manual failure): D3 never left the waiting
    // phase after hello, and never showed Expired after pre-hello
    // expiry. These drive a real attempt through the control seam
    // (`handle_message` hello) and assert what the *page* renders —
    // the exact symptom (waiting forever) must stay fixed at this seam,
    // not only in `pairing_state` unit tests.
    #[test]
    fn d3_page_renders_hello_details_after_the_phone_says_hello() {
        use crate::control::{handle_message, ConnectionState, Inbound, PROTOCOL_VERSION};
        use crate::pairing::{fingerprint, verification_value, ATTEMPT_TTL_MS};

        let (shared, dir) = shared_with(vec![]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let authority = format!("127.0.0.1:{}", server.port());
        let get_pairing = |shared: &Arc<Shared>| {
            let _ = shared;
            http(
                server.port(),
                &format!("GET /pairing HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
            )
        };

        // Tray "Show pairing code": attempt opens, D3 waits.
        let nonce = [3u8; 16];
        shared.open_attempt(crate::control::now_ms(), nonce);
        let page = get_pairing(&shared);
        assert!(
            page.contains("Waiting for a Phone to connect"),
            "pre-hello waiting: {page:.300}"
        );

        // Phone hello (the cert the TLS layer captured + JSON hello).
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        use base64::Engine as _;
        let hello = serde_json::to_string(&Inbound::Hello {
            v: PROTOCOL_VERSION,
            display_name: "Pixel 8".into(),
            phone_cert: base64::engine::general_purpose::STANDARD.encode(b"phone cert"),
        })
        .unwrap();
        let now = crate::control::now_ms();
        let replies = handle_message(&shared, &mut session, now, &hello);
        assert!(
            replies.iter().any(|r| matches!(r, crate::control::Outbound::Offer { .. })),
            "hello must be answered with an offer: {replies:?}"
        );
        let expected = verification_value(&shared.pc_fp, &fingerprint(b"phone cert"), &nonce);
        let _ = ATTEMPT_TTL_MS;

        // A fresh page load (manual refresh) must render the details —
        // this is the exact AC4 symptom that was stuck at waiting.
        let page = get_pairing(&shared);
        assert!(page.contains("Pixel 8"), "name after hello: {page:.400}");
        assert!(page.contains(&expected), "code after hello: {page:.400}");
        assert!(page.contains("Expires in"), "countdown after hello: {page:.400}");
        assert!(page.contains("<img"), "QR after hello: {page:.400}");
        assert!(
            !page.contains("Waiting for a Phone to connect"),
            "must not stay in waiting after hello: {page:.400}"
        );

        // And /pairing-state agrees (the poll the page uses).
        let state = http(
            server.port(),
            &format!("GET /pairing-state HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(
            state.contains("\"phase\":\"awaiting-submission\""),
            "state after hello: {state}"
        );

        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn d3_page_renders_expired_with_new_code_after_pre_hello_expiry() {
        use crate::control::now_ms;
        use crate::pairing::ATTEMPT_TTL_MS;

        let (shared, dir) = shared_with(vec![]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let authority = format!("127.0.0.1:{}", server.port());

        // An attempt opened two minutes ago that never got a hello:
        // open it through the real seam, then read the state at
        // open+TTL+1 (the pre-hello expiry, AC4's second observation).
        let now = now_ms();
        shared.open_attempt(now, [4u8; 16]);
        let view = shared.pairing_state(now + ATTEMPT_TTL_MS + 1);
        assert_eq!(
            view.phase,
            crate::control::PairingPhase::Expired,
            "pre-hello expiry must render Expired, not waiting"
        );

        // The served page at that instant shows Expired + New code.
        // (Render through the pure path: pairing_state is the input.)
        let html = super::render_pairing(
            &view,
            "192.168.1.20",
            47840,
            "PC",
            &shared.pc_fp,
            TEST_TOKEN,
        );
        assert!(html.contains("Expired"), "expired copy: {html:.300}");
        assert!(
            html.contains("action=\"/pairing-new\"") && html.contains("New code"),
            "New code offered: {html:.300}"
        );
        assert!(
            !html.contains("Waiting for a Phone to connect"),
            "expired page must not render waiting: {html:.300}"
        );

        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
        let _ = authority;
    }

    #[test]
    fn d3_page_carries_no_close_beacon_that_cancels_on_reload() {
        // The pagehide beacon cancelled the attempt on every
        // poll-triggered reload (the AC4 root cause) and on the 303
        // after New code. D3 must not ship a beacon at all: Cancel is
        // the explicit button, the 120 s expiry is the backstop (Q33).
        let view = crate::control::PairingView {
            phase: crate::control::PairingPhase::WaitingForPhone,
            display_name: None,
            value: None,
            expires_in_ms: Some(119_000),
            nonce: None,
        };
        let html = super::render_pairing(&view, "192.168.1.20", 47840, "PC", &[7u8; 32], TEST_TOKEN);
        assert!(
            !html.contains("pairing-cancel-beacon"),
            "no tab-close beacon may cancel the attempt: {html:.400}"
        );
        assert!(
            !html.contains("sendBeacon"),
            "no sendBeacon on D3: {html:.400}"
        );
        assert!(
            html.contains("action=\"/pairing-cancel\""),
            "explicit Cancel button stays: {html:.400}"
        );
    }

    #[test]
    fn the_page_is_served_over_a_real_loopback_socket() {
        let stale = device("Pixel 8", b"stale phone cert");
        let fresh = device("Pixel 8", b"fresh phone cert");
        let (shared, dir) = shared_with(vec![stale.clone(), fresh.clone()]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let port = server.port();
        assert_ne!(port, 0);
        let authority = format!("127.0.0.1:{port}");
        let token = server.csrf_token().to_owned();
        assert_eq!(token.len(), 64);

        // The page loads under its own authority and embeds the token.
        let response = http(
            port,
            &format!("GET / HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(response.contains("200 OK"), "response: {response}");
        assert!(response.contains("Pixel 8"));
        assert!(
            response.contains(&format!("name=\"{TOKEN_FIELD}\" value=\"{token}\"")),
            "page must embed this run's CSRF token: {response}"
        );

        // Revoke the stale entry with the page's own token + authority.
        let body = format!("id={}&{TOKEN_FIELD}={token}", hex(&stale.device_id));
        let response = post(port, &authority, "/revoke", &body);
        assert!(response.contains("303"), "response: {response}");

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![fresh]);
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_post_without_the_token_cannot_rename_or_revoke_over_the_socket() {
        // Review finding (#12), end to end: cross-site POSTs (no token from
        // this run's page) are refused and mutate nothing.
        let phone = device("Galaxy", b"victim phone cert");
        let (shared, dir) = shared_with(vec![phone.clone()]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let authority = format!("127.0.0.1:{}", server.port());

        // No token at all: a form submitted by another origin looks like this.
        let body = format!("id={}", hex(&phone.device_id));
        let response = post(server.port(), &authority, "/revoke", &body);
        assert!(response.contains("403"), "response: {response}");
        let body = format!("id={}&name=Hacked", hex(&phone.device_id));
        let response = post(server.port(), &authority, "/rename", &body);
        assert!(response.contains("403"), "response: {response}");
        // Someone else's token (another run / guessed).
        let body = format!(
            "id={}&{TOKEN_FIELD}={}",
            hex(&phone.device_id),
            "0".repeat(64)
        );
        let response = post(server.port(), &authority, "/revoke", &body);
        assert!(response.contains("403"), "response: {response}");

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![phone], "no mutation without the token");
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn setup_pairing_and_status_pages_serve_over_the_socket() {
        // Issue #25: D1, D3 and the GNOME status page all come from the
        // one loopback server (no second port), under the same
        // Host/CSRF protections as D5.
        let (shared, dir) = shared_with(vec![device("Galaxy", b"phone a cert")]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let authority = format!("127.0.0.1:{}", server.port());
        let token = server.csrf_token().to_owned();

        for path in ["/setup", "/pairing", "/status"] {
            let response = http(
                server.port(),
                &format!("GET {path} HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
            );
            assert!(response.contains("200 OK"), "{path}: {response}");
        }
        let setup = http(
            server.port(),
            &format!("GET /setup HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(
            setup.contains("KERNEL==\"uinput\", GROUP=\"input\", MODE=\"0660\""),
            "udev verbatim: {setup}"
        );
        let pairing = http(
            server.port(),
            &format!("GET /pairing HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(
            pairing.contains("Waiting for a Phone to connect"),
            "D3 waiting: {pairing}"
        );
        let status = http(
            server.port(),
            &format!("GET /status HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(
            status.contains("Confirm pairing"),
            "status mirrors tray: {status}"
        );
        assert!(
            status.contains(&format!("name=\"{TOKEN_FIELD}\" value=\"{token}\"")),
            "token embedded"
        );

        // Foreign Host gets nothing on the new routes either.
        let response = http(
            server.port(),
            "GET /setup HTTP/1.1\r\nHost: evil.example.com\r\n\r\n",
        );
        assert!(response.contains("403"), "foreign host refused: {response}");

        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn status_page_confirm_is_gated_and_opens_an_attempt_over_the_socket() {
        // Q32/Q10 end to end: POST /pairing-confirm refuses (409) while
        // nothing awaits confirmation and works once a verified
        // submission exists; POST /pairing-show opens an attempt (D3 then
        // shows waiting-for-Phone). All behind the CSRF token + Host.
        let (shared, dir) = shared_with(vec![]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let authority = format!("127.0.0.1:{}", server.port());
        let token = server.csrf_token().to_owned();

        // Nothing awaits confirmation yet.
        let body = format!("{TOKEN_FIELD}={token}");
        let response = post(server.port(), &authority, "/pairing-confirm", &body);
        assert!(
            response.contains("409"),
            "no submission awaiting: {response}"
        );

        // Open an attempt from the status page, then D3 shows waiting.
        let response = post(server.port(), &authority, "/pairing-show", &body);
        assert!(response.contains("303"), "attempt opened: {response}");
        assert!(
            response.contains("Location: /pairing"),
            "lands on D3: {response}"
        );
        let page = http(
            server.port(),
            &format!("GET /pairing HTTP/1.1\r\nHost: {authority}\r\n\r\n"),
        );
        assert!(
            page.contains("Waiting for a Phone to connect"),
            "D3 waiting after open: {page}"
        );

        // A tokenless cross-site POST cannot confirm.
        let response = post(server.port(), &authority, "/pairing-confirm", "");
        assert!(response.contains("403"), "no token, no confirm: {response}");

        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn publish_url_writes_the_loopback_base_for_the_launcher() {
        // Q32: the GNOME launcher reads this file instead of a fixed port.
        let (shared, dir) = shared_with(vec![]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        server.publish_url(&dir);
        let text = std::fs::read_to_string(dir.join("admin-url.txt")).expect("published");
        assert_eq!(
            text.trim(),
            format!("http://127.0.0.1:{}/", server.port()),
            "launcher discovers the ephemeral port here"
        );
        assert_eq!(
            server.status_url(),
            format!("http://127.0.0.1:{}/status", server.port())
        );
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_post_with_a_foreign_host_cannot_rename_or_revoke_over_the_socket() {
        // Review finding (#12), end to end: even with a valid token, a
        // request under a foreign Host (DNS rebinding / leaked origin) is
        // refused before routing. GET is refused too.
        let phone = device("Galaxy", b"victim phone cert");
        let (shared, dir) = shared_with(vec![phone.clone()]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let token = server.csrf_token().to_owned();

        let body = format!("id={}&{TOKEN_FIELD}={token}", hex(&phone.device_id));
        let response = post(server.port(), "evil.example.com", "/revoke", &body);
        assert!(response.contains("403"), "response: {response}");
        let body = format!(
            "id={}&name=Hacked&{TOKEN_FIELD}={token}",
            hex(&phone.device_id)
        );
        let response = post(server.port(), "evil.example.com:80", "/rename", &body);
        assert!(response.contains("403"), "response: {response}");
        // Missing Host entirely is refused too.
        let response = http(
            server.port(),
            &format!(
                "POST /revoke HTTP/1.1\r\nContent-Length: {}\r\n\r\n{body}",
                body.len()
            ),
        );
        assert!(response.contains("403"), "response: {response}");
        let response = http(
            server.port(),
            "GET / HTTP/1.1\r\nHost: evil.example.com\r\n\r\n",
        );
        assert!(response.contains("403"), "response: {response}");
        assert!(
            !response.contains("Galaxy"),
            "foreign Host gets no page: {response}"
        );

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![phone], "no mutation under a foreign Host");
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
