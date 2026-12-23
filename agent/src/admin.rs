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

use crate::control::{now_ms, Shared};
use crate::pairing::PairedDevice;
use crate::tray::escape_html;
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
/// corrupt form from growing the persisted entry without limit.
pub const MAX_DISPLAY_NAME: usize = 128;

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

/// Apply one admin action (`rename`/`revoke`) against `shared`. The CSRF
/// token is verified **before** anything mutates: a missing or wrong
/// token is 403 and leaves every Paired Device untouched. Returns the
/// HTTP status: 303 (back to the list) on success, 400 for a malformed
/// request, 403 for a bad token, 404 for an unknown device, 501 for any
/// other action.
pub fn apply_action(shared: &Shared, csrf_token: &str, action: &str, body: &str) -> u16 {
    let fields = parse_form(body);
    if !token_matches(csrf_token, fields.get(TOKEN_FIELD).map(String::as_str)) {
        return 403;
    }
    let Some(id) = fields.get("id").and_then(|id| unhex(id)) else {
        return 400;
    };
    match action {
        "revoke" => {
            if shared.revoke_device(&id) {
                303
            } else {
                404
            }
        }
        "rename" => {
            let Some(name) = fields.get("name").and_then(|n| clean_display_name(n)) else {
                return 400;
            };
            match shared.rename_device(&id, &name) {
                Some(_) => 303,
                None => 404,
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
        Self::start_with_token(port, shared, new_csrf_token())
    }

    /// Test seam: start with a caller-supplied token so tests can mint
    /// valid/invalid requests deterministically.
    pub fn start_with_token(
        port: u16,
        shared: Arc<Shared>,
        csrf_token: String,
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
                        thread::spawn(move || {
                            let _ = handle_connection(stream, &shared, &token, &authority);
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
    if !host_matches(header_value(&text, "host").as_deref(), expected_authority) {
        let _ = stream.write_all(
            b"HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: 9\r\nConnection: close\r\n\r\nForbidden",
        );
        return Ok(());
    }
    let mut parts = text.splitn(3, ' ');
    let method = parts.next().unwrap_or("");
    let path = parts.next().unwrap_or("").split('?').next().unwrap_or("");
    let (status, headers, body) = match (method, path) {
        ("GET", "/") => (200u16, "text/html; charset=utf-8", list_page(shared, csrf_token)),
        ("POST", "/rename") => {
            let form = form_body(&text);
            let code = apply_action(shared, csrf_token, "rename", &form);
            (code, "text/plain; charset=utf-8", String::new())
        }
        ("POST", "/revoke") => {
            let form = form_body(&text);
            let code = apply_action(shared, csrf_token, "revoke", &form);
            (code, "text/plain; charset=utf-8", String::new())
        }
        _ => (404, "text/plain; charset=utf-8", "Not found".into()),
    };
    let reason = http_reason(status);
    let mut response = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: {headers}\r\nContent-Length: {}\r\nConnection: close\r\n",
        body.len(),
    );
    if status == 303 {
        response.push_str("Location: /\r\n");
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
            apply_action(&shared, TEST_TOKEN, "rename", &with_token(&format!("id={}&name=%20%20", hex(&a.device_id)))),
            400,
        );
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "rename", &with_token(&format!("id={}&name={}", hex(&a.device_id), "x".repeat(200)))),
            400,
        );
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "rename", &with_token(&format!("id={}&name=New", hex(&fingerprint(b"ghost"))))),
            404,
        );
        assert_eq!(apply_action(&shared, TEST_TOKEN, "revoke", &with_token("id=not-hex")), 400);
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "bogus", &with_token(&format!("id={}", hex(&a.device_id)))),
            501,
        );
        assert_eq!(shared.paired.lock().unwrap()[0].display_name, "Galaxy");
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
            apply_action(&shared, TEST_TOKEN, "revoke", &format!("id={}", hex(&phone.device_id))),
            403,
        );
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "rename", &format!("id={}&name=Hacked", hex(&phone.device_id))),
            403,
        );
        // Wrong token (another run's, or garbage).
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "revoke", &format!("id={}&{TOKEN_FIELD}={}", hex(&phone.device_id), "f".repeat(64))),
            403,
        );
        assert_eq!(
            apply_action(&shared, TEST_TOKEN, "rename", &format!("id={}&{TOKEN_FIELD}=x&name=Hacked", hex(&phone.device_id))),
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
        assert_eq!(clean_display_name("  Living Room Phone  ").as_deref(), Some("Living Room Phone"));
        assert_eq!(clean_display_name(""), None);
        assert_eq!(clean_display_name("   "), None);
        assert_eq!(clean_display_name(&"x".repeat(MAX_DISPLAY_NAME + 1)), None);
        assert_eq!(clean_display_name(&"x".repeat(MAX_DISPLAY_NAME)).map(|s| s.len()), Some(MAX_DISPLAY_NAME));
    }

    #[test]
    fn form_parsing_decodes_plus_and_percent() {
        let fields = parse_form("id=abc&name=Living+Room%20Phone+%C3%A9");
        assert_eq!(fields.get("id").map(String::as_str), Some("abc"));
        assert_eq!(fields.get("name").map(String::as_str), Some("Living Room Phone é"));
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
        let response = http(port, &format!("GET / HTTP/1.1\r\nHost: {authority}\r\n\r\n"));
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
        let body = format!("id={}&{TOKEN_FIELD}={}", hex(&phone.device_id), "0".repeat(64));
        let response = post(server.port(), &authority, "/revoke", &body);
        assert!(response.contains("403"), "response: {response}");

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![phone], "no mutation without the token");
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
        let body = format!("id={}&name=Hacked&{TOKEN_FIELD}={token}", hex(&phone.device_id));
        let response = post(server.port(), "evil.example.com:80", "/rename", &body);
        assert!(response.contains("403"), "response: {response}");
        // Missing Host entirely is refused too.
        let response = http(
            server.port(),
            &format!("POST /revoke HTTP/1.1\r\nContent-Length: {}\r\n\r\n{body}", body.len()),
        );
        assert!(response.contains("403"), "response: {response}");
        let response = http(server.port(), "GET / HTTP/1.1\r\nHost: evil.example.com\r\n\r\n");
        assert!(response.contains("403"), "response: {response}");
        assert!(!response.contains("Galaxy"), "foreign Host gets no page: {response}");

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![phone], "no mutation under a foreign Host");
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
