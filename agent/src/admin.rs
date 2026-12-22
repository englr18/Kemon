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

/// One paired-devices page, live Session marked, with a rename form and a
/// revoke form per entry. Display Names are escaped; the revoke/rename
/// target is the hex Device Identity in a hidden field, never the name.
pub fn render_page(paired: &[PairedDevice], active_device_id: Option<&[u8; 32]>) -> String {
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
                 <input type=\"text\" name=\"name\" value=\"{name}\" maxlength=\"{MAX_DISPLAY_NAME}\" aria-label=\"New display name\">\
                 <button type=\"submit\">Rename</button></form> \
                 <form method=\"post\" action=\"/revoke\" style=\"display:inline\">\
                 <input type=\"hidden\" name=\"id\" value=\"{id}\">\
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

/// Apply one admin action (`rename`/`revoke`) against `shared`. Returns the
/// HTTP status: 303 (back to the list) on success, 400 for a malformed
/// request, 404 for an unknown device, 501 for any other action.
pub fn apply_action(shared: &Shared, action: &str, body: &str) -> u16 {
    let fields = parse_form(body);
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
}

impl AdminServer {
    /// Start on 127.0.0.1:`port` (0 = an ephemeral port, for tests).
    pub fn start(port: u16, shared: Arc<Shared>) -> Result<Self, std::io::Error> {
        let listener = TcpListener::bind(("127.0.0.1", port))?;
        let addr = listener.local_addr()?;
        listener.set_nonblocking(true)?;
        let stop = Arc::new(AtomicBool::new(false));
        let thread_stop = stop.clone();
        let thread = thread::spawn(move || {
            while !thread_stop.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        let shared = shared.clone();
                        thread::spawn(move || {
                            let _ = handle_connection(stream, &shared);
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
            port: addr.port(),
        })
    }

    pub fn port(&self) -> u16 {
        self.port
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
fn list_page(shared: &Shared) -> String {
    let snap = shared.tray_snapshot(now_ms());
    render_page(&snap.paired, snap.active_device_id.as_ref())
}

fn handle_connection(mut stream: std::net::TcpStream, shared: &Shared) -> std::io::Result<()> {
    stream.set_read_timeout(Some(READ_TIMEOUT))?;
    let mut head = Vec::new();
    let mut buf = [0u8; 1024];
    // Read until the form body is complete (headers + Content-Length) or
    // the cap is reached. Our forms are tiny, but a browser may split the
    // request across TCP segments.
    loop {
        let n = stream.read(&mut buf)?;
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
    let mut parts = text.splitn(3, ' ');
    let method = parts.next().unwrap_or("");
    let path = parts.next().unwrap_or("").split('?').next().unwrap_or("");
    let (status, headers, body) = match (method, path) {
        ("GET", "/") => (200u16, "text/html; charset=utf-8", list_page(shared)),
        ("POST", "/rename") => {
            let form = form_body(&text);
            let code = apply_action(shared, "rename", &form);
            (code, "text/plain; charset=utf-8", String::new())
        }
        ("POST", "/revoke") => {
            let form = form_body(&text);
            let code = apply_action(shared, "revoke", &form);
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

    #[test]
    fn page_lists_every_entry_by_identity_with_revoke_and_rename_forms() {
        // FR-11/§6.8: a reinstalled Phone is a second entry with the same
        // Display Name; both stay listed, each with its own one-click revoke.
        let stale = device("Pixel 8", b"old phone cert");
        let fresh = device("Pixel 8", b"new phone cert");
        let html = render_page(&[stale.clone(), fresh.clone()], Some(&fresh.device_id));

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
    }

    #[test]
    fn page_escapes_display_names() {
        let evil = device("<script>alert(1)</script>", b"evil cert");
        let html = render_page(&[evil], None);
        assert!(!html.contains("<script>alert(1)</script>"));
        assert!(html.contains("&lt;script&gt;"));
    }

    #[test]
    fn page_says_so_when_none_are_paired() {
        let html = render_page(&[], None);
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
        let body = format!("id={}", hex(&stale.device_id));

        assert_eq!(apply_action(&shared, "revoke", &body), 303);
        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![fresh.clone()]);
        // Revoking again is a clean 404, not a silent success.
        assert_eq!(apply_action(&shared, "revoke", &body), 404);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn rename_is_cosmetic_and_does_not_replace_by_name() {
        // FR-11: renaming one entry never touches a same-named other entry.
        let a = device("Galaxy", b"phone a cert");
        let b = device("Galaxy", b"phone b cert");
        let (shared, dir) = shared_with(vec![a.clone(), b.clone()]);
        let body = format!(
            "id={}&name={}",
            hex(&a.device_id),
            form_encode("Galaxy (old)")
        );

        assert_eq!(apply_action(&shared, "rename", &body), 303);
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
            apply_action(&shared, "rename", &format!("id={}&name=%20%20", hex(&a.device_id))),
            400,
        );
        assert_eq!(
            apply_action(&shared, "rename", &format!("id={}&name={}", hex(&a.device_id), "x".repeat(200))),
            400,
        );
        assert_eq!(
            apply_action(&shared, "rename", &format!("id={}&name=New", hex(&fingerprint(b"ghost")))),
            404,
        );
        assert_eq!(apply_action(&shared, "revoke", "id=not-hex"), 400);
        assert_eq!(apply_action(&shared, "bogus", &format!("id={}", hex(&a.device_id))), 501);
        assert_eq!(shared.paired.lock().unwrap()[0].display_name, "Galaxy");
        let _ = std::fs::remove_dir_all(&dir);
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

    #[test]
    fn the_page_is_served_over_a_real_loopback_socket() {
        use std::net::TcpStream;

        let stale = device("Pixel 8", b"stale phone cert");
        let fresh = device("Pixel 8", b"fresh phone cert");
        let (shared, dir) = shared_with(vec![stale.clone(), fresh.clone()]);
        let shared = Arc::new(shared);
        let server = AdminServer::start(0, shared.clone()).expect("admin server");
        let port = server.port();
        assert_ne!(port, 0);

        let mut stream = TcpStream::connect(("127.0.0.1", port)).expect("connect");
        stream.write_all(b"GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).unwrap();
        assert!(response.contains("200 OK"), "response: {response}");
        assert!(response.contains("Pixel 8"));

        // Revoke the stale entry through the real socket.
        let mut stream = TcpStream::connect(("127.0.0.1", port)).expect("connect");
        let body = format!("id={}", hex(&stale.device_id));
        let request = format!(
            "POST /revoke HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: {}\r\n\r\n{}",
            body.len(),
            body
        );
        stream.write_all(request.as_bytes()).unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).unwrap();
        assert!(response.contains("303"), "response: {response}");

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired, vec![fresh]);
        server.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
