//! FR-10 tray presentation: the one status line the user reads from the icon,
//! the coloured icon behind it, and the paired-devices page. Everything here
//! is a pure function of a [`TraySnapshot`] so the tray behaviour is tested
//! without a desktop session; `main.rs` only pushes the results into
//! tray-icon/muda and opens the HTML in the default browser (like the
//! pairing dialog).

use crate::pairing::PairedDevice;

/// Everything the tray status is derived from, captured in one place so the
/// derivation cannot disagree with the servers it describes.
#[derive(Debug, Clone)]
pub struct TraySnapshot {
    /// The agent is paused: servers stopped, advertisement withdrawn.
    pub paused: bool,
    /// A Pairing Attempt is open and unexpired right now.
    pub pairing_open: bool,
    /// The Paired Device owning the live Session, if any.
    pub active_device_id: Option<[u8; 32]>,
    /// Every Paired Device on this PC.
    pub paired: Vec<PairedDevice>,
    /// FR-12: a live injection error (e.g. denied/revoked Wayland consent).
    /// Session/connection state keeps deriving as before, but the tray
    /// surfaces the error instead of claiming input works.
    pub injector_error: Option<String>,
}

/// The FR-10 connection status shown by the tray icon.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AgentStatus {
    /// Nothing is connected and no Pairing Attempt is open.
    Waiting,
    /// A Pairing Attempt is open; the Phone may connect and pair.
    Pairing,
    /// A Session is live for this Paired Device.
    Connected { display_name: String },
    /// The agent is paused from the tray.
    Paused,
    /// FR-12: injection is blocked (e.g. Wayland consent denied/revoked);
    /// input goes nowhere until the user fixes it.
    InjectorError { message: String },
}

impl AgentStatus {
    /// The disabled status menu item ("Status: …").
    pub fn label(&self) -> String {
        match self {
            AgentStatus::Waiting => "Status: Waiting for a Phone".into(),
            AgentStatus::Pairing => "Status: Pairing open".into(),
            AgentStatus::Connected { display_name } => {
                format!("Status: Connected to {display_name}")
            }
            AgentStatus::Paused => "Status: Paused".into(),
            AgentStatus::InjectorError { message } => format!("Status: Input unavailable — {message}"),
        }
    }

    /// The tray tooltip: PC name, port and status in one line.
    pub fn tooltip(&self, pc_name: &str, port: u16) -> String {
        let state = match self {
            AgentStatus::Waiting => "waiting for a Phone".to_owned(),
            AgentStatus::Pairing => "pairing open".to_owned(),
            AgentStatus::Connected { display_name } => {
                format!("connected to {display_name}")
            }
            AgentStatus::Paused => "paused".to_owned(),
            AgentStatus::InjectorError { message } => format!("input unavailable: {message}"),
        };
        format!("{pc_name} (port {port}) — {state}")
    }

    /// Solid RGBA colour standing in for the real icon artwork: green when
    /// connected, amber while pairing, grey-blue waiting, red paused,
    /// red-orange when input is unavailable.
    pub fn icon_rgb(&self) -> [u8; 3] {
        match self {
            AgentStatus::Waiting => [0x3F, 0x51, 0xB5],
            AgentStatus::Pairing => [0xF9, 0xA8, 0x25],
            AgentStatus::Connected { .. } => [0x2E, 0x7D, 0x32],
            AgentStatus::Paused => [0xC6, 0x28, 0x28],
            AgentStatus::InjectorError { .. } => [0xE6, 0x51, 0x00],
        }
    }
}

/// Derive the status from one snapshot. A live Session outranks an open
/// Pairing Attempt (the attempt may still be open for a second Phone while
/// the first is connected), and Paused outranks both: while paused the
/// servers are stopped, so nothing can be connected or pairing.
///
/// FR-12: a live injector error outranks everything except Paused — the
/// tray must say input is unavailable (e.g. Wayland consent denied or
/// revoked) instead of claiming a connection is working.
pub fn derive_status(snapshot: &TraySnapshot) -> AgentStatus {
    if snapshot.paused {
        return AgentStatus::Paused;
    }
    if let Some(message) = &snapshot.injector_error {
        if !message.trim().is_empty() {
            return AgentStatus::InjectorError {
                message: message.clone(),
            };
        }
    }
    if let Some(device_id) = &snapshot.active_device_id {
        let display_name = snapshot
            .paired
            .iter()
            .find(|device| &device.device_id == device_id)
            .map(|device| device.display_name.clone())
            .unwrap_or_else(|| "a paired Phone".into());
        return AgentStatus::Connected { display_name };
    }
    if snapshot.pairing_open {
        return AgentStatus::Pairing;
    }
    AgentStatus::Waiting
}

/// Escape the five HTML-significant characters. Display Names are supplied
/// by the Phone, so they are untrusted markup until escaped.
pub fn escape_html(text: &str) -> String {
    let mut escaped = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            '"' => escaped.push_str("&quot;"),
            '\'' => escaped.push_str("&#39;"),
            _ => escaped.push(c),
        }
    }
    escaped
}

/// The paired-devices page: every Paired Device by Display Name, the live
/// Session marked, and the Revocation remedy spelled out. Display Names are
/// escaped; identity is the Device Identity, never the name.
pub fn paired_devices_html(paired: &[PairedDevice], active_device_id: Option<&[u8; 32]>) -> String {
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
        body.push_str("<ul>");
        for device in paired {
            let live = active_device_id.is_some_and(|id| id == &device.device_id);
            let name = escape_html(&device.display_name);
            if live {
                body.push_str(&format!("<li><strong>{name}</strong> (connected)</li>"));
            } else {
                body.push_str(&format!("<li>{name}</li>"));
            }
        }
        body.push_str("</ul>");
    }
    body.push_str(
        "<p>Open <strong>Paired devices</strong> in the tray menu to rename a \
         Paired Device or revoke one entry at a time. Revocation ends its \
         Session immediately; the Phone may pair again later with a fresh \
         pairing code.</p></body></html>",
    );
    body
}

/// A solid-colour square icon in the status colour. Building it from raw
/// RGBA keeps the binary free of image/asset dependencies.
pub fn solid_icon(rgb: [u8; 3]) -> tray_icon::Icon {
    const SIZE: u32 = 32;
    let mut rgba = vec![0u8; (SIZE * SIZE * 4) as usize];
    for pixel in rgba.as_chunks_mut::<4>().0 {
        pixel[0] = rgb[0];
        pixel[1] = rgb[1];
        pixel[2] = rgb[2];
        pixel[3] = 0xFF;
    }
    tray_icon::Icon::from_rgba(rgba, SIZE, SIZE).expect("32x32 RGBA is a valid tray icon")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pairing::fingerprint;

    fn device(name: &str, seed: &[u8]) -> PairedDevice {
        let device_id = fingerprint(seed);
        PairedDevice {
            device_id,
            display_name: name.into(),
            pc_fp: [0; 32],
            movement_key: [0; 32],
            created_at_ms: 0,
        }
    }

    fn snapshot(
        paused: bool,
        pairing_open: bool,
        active: Option<[u8; 32]>,
        paired: Vec<PairedDevice>,
    ) -> TraySnapshot {
        TraySnapshot {
            paused,
            pairing_open,
            active_device_id: active,
            paired,
            injector_error: None,
        }
    }

    fn snapshot_with_error(
        paused: bool,
        pairing_open: bool,
        active: Option<[u8; 32]>,
        paired: Vec<PairedDevice>,
        injector_error: Option<String>,
    ) -> TraySnapshot {
        TraySnapshot {
            paused,
            pairing_open,
            active_device_id: active,
            paired,
            injector_error,
        }
    }

    #[test]
    fn status_is_waiting_with_no_session_and_no_open_attempt() {
        let status = derive_status(&snapshot(false, false, None, vec![]));
        assert_eq!(status, AgentStatus::Waiting);
        assert_eq!(status.label(), "Status: Waiting for a Phone");
        assert_eq!(
            status.tooltip("Living Room PC", 47840),
            "Living Room PC (port 47840) — waiting for a Phone",
        );
        assert_eq!(status.icon_rgb(), [0x3F, 0x51, 0xB5]);
    }

    #[test]
    fn status_is_pairing_while_an_attempt_is_open() {
        let status = derive_status(&snapshot(false, true, None, vec![]));
        assert_eq!(status, AgentStatus::Pairing);
        assert_eq!(status.label(), "Status: Pairing open");
        assert_eq!(status.icon_rgb(), [0xF9, 0xA8, 0x25]);
    }

    #[test]
    fn a_live_session_outranks_an_open_pairing_attempt() {
        let phone = device("Pixel 8", b"phone cert");
        let status = derive_status(&snapshot(
            false,
            true,
            Some(phone.device_id),
            vec![phone.clone()],
        ));
        assert_eq!(
            status,
            AgentStatus::Connected {
                display_name: "Pixel 8".into()
            }
        );
        assert_eq!(status.label(), "Status: Connected to Pixel 8");
        assert_eq!(status.icon_rgb(), [0x2E, 0x7D, 0x32]);
    }

    #[test]
    fn paused_outranks_everything_else() {
        let phone = device("Pixel 8", b"phone cert");
        let status = derive_status(&snapshot(
            true,
            true,
            Some(phone.device_id),
            vec![phone],
        ));
        assert_eq!(status, AgentStatus::Paused);
        assert_eq!(status.label(), "Status: Paused");
        assert_eq!(status.icon_rgb(), [0xC6, 0x28, 0x28]);
    }

    #[test]
    fn a_session_for_an_unknown_device_still_reports_connected() {
        // Revocation drops the Session, so an active id with no Paired Device
        // should not occur; if it ever does, "Connected" (not a stale name)
        // is the honest status.
        let ghost = fingerprint(b"ghost cert");
        let status = derive_status(&snapshot(false, false, Some(ghost), vec![]));
        assert_eq!(
            status,
            AgentStatus::Connected {
                display_name: "a paired Phone".into()
            }
        );
    }

    #[test]
    fn paired_devices_page_lists_names_marks_the_live_session_and_escapes_html() {
        let live = device("Pixel <8> & \"quoted\"", b"live cert");
        let idle = device("Galaxy", b"idle cert");
        let html = paired_devices_html(
            &[live.clone(), idle],
            Some(&live.device_id),
        );

        assert!(html.contains("Pixel &lt;8&gt; &amp; &quot;quoted&quot;"));
        assert!(!html.contains("Pixel <8>"));
        assert!(html.contains("Galaxy"));
        assert!(html.contains("(connected)"));
        assert!(html.contains("Paired devices"));
    }

    #[test]
    fn an_injector_error_outranks_connected_and_pairing() {
        // FR-12 (SPEC section 7): denied/revoked Wayland consent is a clear
        // tray error — the tray must not claim "Connected" while input goes
        // nowhere.
        let phone = device("Pixel 8", b"phone cert");
        let status = derive_status(&snapshot_with_error(
            false,
            true,
            Some(phone.device_id),
            vec![phone],
            Some("Wayland input permission was denied".into()),
        ));
        assert_eq!(
            status,
            AgentStatus::InjectorError {
                message: "Wayland input permission was denied".into()
            }
        );
        assert_eq!(
            status.label(),
            "Status: Input unavailable — Wayland input permission was denied"
        );
        assert_eq!(
            status.tooltip("Living Room PC", 47840),
            "Living Room PC (port 47840) — input unavailable: Wayland input permission was denied"
        );
        assert_eq!(status.icon_rgb(), [0xE6, 0x51, 0x00]);
    }

    #[test]
    fn paused_still_outranks_an_injector_error() {
        let status = derive_status(&snapshot_with_error(
            true,
            false,
            None,
            vec![],
            Some("Wayland input permission was revoked".into()),
        ));
        assert_eq!(status, AgentStatus::Paused);
    }

    #[test]
    fn an_empty_injector_error_is_no_error() {
        let status = derive_status(&snapshot_with_error(false, false, None, vec![], Some("  ".into())));
        assert_eq!(status, AgentStatus::Waiting);
    }

    #[test]
    fn paired_devices_page_says_so_when_none_are_paired() {
        let html = paired_devices_html(&[], None);
        assert!(html.contains("No paired devices yet"));
        assert!(html.contains("Show pairing code"));
    }

    #[test]
    fn escape_html_covers_all_five_characters() {
        assert_eq!(escape_html("&<>\"'"), "&amp;&lt;&gt;&quot;&#39;");
        assert_eq!(escape_html("plain name"), "plain name");
    }
}
