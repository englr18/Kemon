//! Kemon desktop agent.
//!
//! FR-01: while the agent runs it advertises itself over mDNS/DNS-SD so a Phone
//! on the same network can list it. FR-03: a TLS 1.3 control server accepts
//! Pairing only during an attempt opened explicitly from the tray, and every
//! flow needs one explicit tray confirmation.
//!
//! FR-10/issue #25 (UX-SPEC §6 D2): the agent is a user-level background app
//! (ADR-0002) with one tray icon. The P0 tray menu is exactly: the disabled
//! status line, Show pairing code (disabled while Paused), Confirm pairing
//! (enabled only while a verified submission awaits it), Paired devices,
//! Setup help, Request input permission again (only in the
//! input-unavailable state), Pause/Resume and Quit. There is no Start item
//! and no revoke-all (Q20/Q30). Pause withdraws the advertisement, stops
//! the servers and ends the live Session (releasing held input, SPEC §8);
//! Resume re-listens on the configurable port, and Quit exits. The
//! user-level limitation — elevated windows and UAC prompts cannot receive
//! its input — is documented in the README.

mod admin;
mod cert;
mod control;
mod discovery;
mod injector;
mod movement;
mod pairing;
mod session;
mod tray;

use std::sync::Arc;
use std::time::{Duration, Instant};

use cert::Identity;
use control::{lan_address, now_ms, ControlServer, PairingDialog, Shared};
use discovery::{Advertiser, SERVICE_TYPE};
use injector::InputInjector;
use movement::MovementServer;
use pairing::{qr_with_value_png, QrPayload};
use rand::RngCore;

use tray_icon::menu::{Menu, MenuEvent, MenuId, MenuItem};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};
use winit::application::ApplicationHandler;
use winit::event_loop::{ActiveEventLoop, ControlFlow, EventLoop};

const PAUSE_LABEL: &str = "Pause";
const RESUME_LABEL: &str = "Resume";
const QUIT_LABEL: &str = "Quit";
const SHOW_PAIRING_LABEL: &str = "Show pairing code";
const CONFIRM_PAIRING_LABEL: &str = "Confirm pairing";
const PAIRED_DEVICES_LABEL: &str = "Paired devices";
const SETUP_HELP_LABEL: &str = "Setup help";
const REQUEST_INPUT_LABEL: &str = "Request input permission again";

/// The movement UDP port, next to the control TCP port (FR-05; see
/// docs/protocol/pairing.md "Movement channel"). KEMON_PORT overrides both.
pub const MOVEMENT_PORT_OFFSET: u16 = 1;

const POLL_INTERVAL: Duration = Duration::from_millis(100);

/// The three server handles the tray's Pause/Resume/Quit cycle owns.
/// `None` while paused (or before the first start) — but the identity, the
/// Shared pairing state and the Paired Devices all survive, so resuming
/// re-listens on the same port with the same trust material.
struct Servers {
    advertiser: Option<Advertiser>,
    control: Option<ControlServer>,
    movement: Option<MovementServer>,
    /// FR-11: the localhost-only paired-devices admin page. Bound to
    /// 127.0.0.1, so it stays up while the LAN servers are paused and a
    /// user can still rename/revoke a Paired Device from this PC.
    admin: Option<admin::AdminServer>,
}

impl Servers {
    fn blank() -> Self {
        Self {
            advertiser: None,
            control: None,
            movement: None,
            admin: None,
        }
    }

    fn stop_all(&mut self) {
        if let Some(advertiser) = self.advertiser.take() {
            advertiser.stop();
        }
        if let Some(control) = self.control.take() {
            control.stop();
        }
        if let Some(movement) = self.movement.take() {
            movement.stop();
        }
        // The admin page is loopback-only (never LAN-reachable), so pausing
        // the LAN agent does not take it down: a user must always be able
        // to revoke a Paired Device from this PC.
    }

    /// Start (or restart) discovery and both servers on `port`. Returns
    /// true only when the control server bound; on failure the caller keeps
    /// the agent paused so the tray status never claims "Waiting" while
    /// nothing listens. Issue #25: also (re)supplies the admin page
    /// context so D1/D3/status render the PC IP:port/name this launch.
    fn start_all(
        &mut self,
        pc_name: &str,
        port: u16,
        identity: &Identity,
        shared: &Arc<Shared>,
    ) -> bool {
        self.stop_all();
        match Advertiser::start(pc_name, port) {
            Ok(advertiser) => {
                eprintln!("Advertising '{pc_name}' as {SERVICE_TYPE} on port {port}");
                self.advertiser = Some(advertiser);
            }
            Err(error) => eprintln!("mDNS advertisement unavailable: {error}"),
        }
        let control_started = match ControlServer::start(port, identity.clone(), shared.clone()) {
            Ok(server) => {
                eprintln!("TLS 1.3 control server listening on port {port}");
                self.control = Some(server);
                true
            }
            Err(error) => {
                eprintln!("Control server unavailable: {error:?}");
                false
            }
        };
        match MovementServer::start(port + MOVEMENT_PORT_OFFSET, shared.clone()) {
            Ok(server) => {
                eprintln!(
                    "Movement receiver listening on UDP port {}",
                    server.local_addr().port()
                );
                self.movement = Some(server);
            }
            Err(error) => eprintln!("Movement receiver unavailable: {error:?}"),
        }
        // FR-11: localhost-only admin page for per-device list/rename/revoke.
        // Started once and kept across Pause (it is not LAN-reachable).
        // Issue #25: with the PC identity context so D1/D3/status (the
        // GNOME launcher surface) render this launch's IP:port/name.
        if self.admin.is_none() {
            let context = admin::ServerContext {
                pc_name: pc_name.to_owned(),
                control_port: port,
                lan_host: lan_address(),
                pc_fp: identity.fingerprint(),
            };
            match admin::AdminServer::start_with_context(admin::ADMIN_PORT, shared.clone(), context)
            {
                Ok(server) => {
                    eprintln!(
                        "Paired-devices admin page on http://127.0.0.1:{}/ (this PC only)",
                        server.port()
                    );
                    // Issue #25 (Q32): so the GNOME launcher can find the
                    // ephemeral port without probing or a fixed port.
                    server.publish_url(&shared.admin_url_dir());
                    self.admin = Some(server);
                }
                Err(error) => eprintln!("Paired-devices admin page unavailable: {error:?}"),
            }
        }
        control_started
    }

    /// The admin page URL for the tray's "Paired devices" entry, when up.
    fn admin_url(&self) -> Option<String> {
        self.admin
            .as_ref()
            .map(|server| format!("http://127.0.0.1:{}/", server.port()))
    }
}

/// Platform-specific application data directory for the persisted identity.
fn data_dir() -> std::path::PathBuf {
    if cfg!(windows) {
        std::env::var_os("APPDATA")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(std::env::temp_dir)
            .join("Kemon")
    } else {
        std::env::var_os("HOME")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(std::env::temp_dir)
            .join(".config")
            .join("kemon")
    }
}

/// Write an HTML page to a temp file and open it in the platform's default
/// browser. Shared by the pairing dialog and the paired-devices page.
/// Open a URL in the platform's default browser. Used for the localhost
/// admin page (FR-11), which needs live forms rather than a static file.
fn open_url(url: &str) {
    #[cfg(windows)]
    let result = std::process::Command::new("cmd")
        .args(["/c", "start", "", url])
        .spawn();
    #[cfg(not(windows))]
    let result = std::process::Command::new("xdg-open").arg(url).spawn();
    if let Err(error) = result {
        eprintln!("Could not open {url}: {error}");
    }
}

fn open_html_page(filename: &str, html: &str, what: &str) {
    let path = std::env::temp_dir().join(filename);
    if let Err(error) = std::fs::write(&path, html) {
        eprintln!("Could not write the {what} page: {error}");
        return;
    }

    #[cfg(windows)]
    let result = std::process::Command::new("cmd")
        .args(["/c", "start", "", path.to_string_lossy().as_ref()])
        .spawn();
    #[cfg(not(windows))]
    let result = std::process::Command::new("xdg-open").arg(&path).spawn();

    if let Err(error) = result {
        eprintln!("Could not open the {what} page: {error}");
    }
}

/// The PC-side confirmation dialog: an HTML page opened in the platform's
/// default browser showing the Phone's Display Name, the Verification Value
/// and the QR (which has the same value drawn beside it). QR is primary, the
/// numeric code is the fallback, and one tray click is the confirmation.
fn show_pairing_dialog(payload: &QrPayload, value: &str, display_name: &str) {
    use base64::Engine as _;

    let png = match qr_with_value_png(payload, value) {
        Ok(png) => png,
        Err(error) => {
            eprintln!("Could not render pairing QR: {error:?}");
            return;
        }
    };
    let safe_name = tray::escape_html(display_name);
    let html = format!(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">\
         <title>Kemon pairing</title>\
         <body style=\"font-family:sans-serif;max-width:640px;margin:48px auto;line-height:1.5\">\
         <h1>Confirm pairing</h1>\
         <p>Phone: <strong>{safe_name}</strong></p>\
         <p>Verification code: <strong style=\"font-family:monospace;font-size:32px;letter-spacing:4px\">{value}</strong></p>\
         <p>Scan this QR with the Phone, or enter the code above.</p>\
         <img alt=\"Pairing QR code\" style=\"display:block;width:100%;height:auto;max-width:100%;border:1px solid #ccc;image-rendering:pixelated\" \
         src=\"data:image/png;base64,{}\"></body></html>",
        base64::engine::general_purpose::STANDARD.encode(png),
    );
    eprintln!("Pairing dialog shown for '{display_name}'; Verification Value: {value}");
    open_html_page("kemon-pairing.html", &html, "pairing dialog");
}

struct Agent {
    menu: Option<Menu>,
    quit_id: MenuId,
    show_pairing_id: MenuId,
    confirm_pairing_id: MenuId,
    paired_devices_id: MenuId,
    setup_help_id: MenuId,
    request_input_id: MenuId,
    status_item: MenuItem,
    show_pairing_item: MenuItem,
    confirm_pairing_item: MenuItem,
    request_input_item: MenuItem,
    /// The live menu the tray owns (kept for insert/remove of the
    /// conditional Request-input item after `resumed` hands the menu to
    /// the tray builder — muda menus stay usable via their clones).
    menu_handle: Option<Menu>,
    pause_item: MenuItem,
    pause_id: MenuId,
    tray: Option<TrayIcon>,
    servers: Servers,
    shared: Arc<Shared>,
    identity: Identity,
    pc_name: String,
    port: u16,
    last_status_label: String,
    last_request_input_visible: bool,
    /// Issue #25 (Q32): Pause/Resume requests from the loopback status
    /// page, applied by the tray loop like the tray toggle itself.
    pause_requests: std::sync::mpsc::Receiver<bool>,
}

impl Agent {
    fn new(
        servers: Servers,
        shared: Arc<Shared>,
        identity: Identity,
        pc_name: String,
        port: u16,
        pause_requests: std::sync::mpsc::Receiver<bool>,
    ) -> Self {
        let menu = Menu::new();
        // Issue #25/Q30 (D2): the exact P0 tray menu, in order. The
        // conditional Request-input item is appended only while the
        // input-unavailable state holds (see `refresh_status`); it starts
        // absent. No Start item, no revoke-all (Q20).
        let status_item = MenuItem::new("Status: Waiting for a Phone", false, None);
        let show_pairing = MenuItem::new(SHOW_PAIRING_LABEL, true, None);
        let confirm_pairing = MenuItem::new(CONFIRM_PAIRING_LABEL, false, None);
        let paired_devices = MenuItem::new(PAIRED_DEVICES_LABEL, true, None);
        let setup_help = MenuItem::new(SETUP_HELP_LABEL, true, None);
        let request_input = MenuItem::new(REQUEST_INPUT_LABEL, true, None);
        let pause = MenuItem::new(PAUSE_LABEL, true, None);
        let quit = MenuItem::new(QUIT_LABEL, true, None);
        menu.append_items(&[
            &status_item,
            &show_pairing,
            &confirm_pairing,
            &paired_devices,
            &setup_help,
            &pause,
            &quit,
        ])
        .expect("failed to build tray menu");

        Self {
            menu: Some(menu.clone()),
            menu_handle: Some(menu),
            quit_id: quit.id().clone(),
            show_pairing_id: show_pairing.id().clone(),
            confirm_pairing_id: confirm_pairing.id().clone(),
            paired_devices_id: paired_devices.id().clone(),
            setup_help_id: setup_help.id().clone(),
            request_input_id: request_input.id().clone(),
            status_item,
            show_pairing_item: show_pairing.clone(),
            confirm_pairing_item: confirm_pairing.clone(),
            request_input_item: request_input,
            pause_item: pause.clone(),
            pause_id: pause.id().clone(),
            tray: None,
            servers,
            shared,
            identity,
            pc_name,
            port,
            last_status_label: String::new(),
            last_request_input_visible: false,
            pause_requests,
        }
    }

    /// FR-10 Pause: withdraw the advertisement and stop both servers. The
    /// Shared pairing state and Paired Devices survive, so Resume re-listens
    /// on the same port (ADR-0002: user-level tray app, stoppable entirely
    /// from the tray).
    fn pause(&mut self) {
        self.shared.set_paused(true);
        self.servers.stop_all();
        eprintln!("Kemon agent paused from tray menu; Paired Devices kept");
    }

    /// FR-10 Resume/Start: restart discovery and both servers on the same
    /// configurable port (KEMON_PORT). If the control server cannot bind,
    /// stay paused so the tray status (red "Paused") never claims the agent
    /// is waiting for a Phone while nothing listens.
    fn resume_or_start(&mut self) {
        let started =
            self.servers
                .start_all(&self.pc_name, self.port, &self.identity, &self.shared);
        self.shared.set_paused(!started);
        if !started {
            eprintln!(
                "Kemon agent could not bind port {}; staying paused",
                self.port
            );
        }
    }

    fn shutdown(&mut self, event_loop: &ActiveEventLoop) {
        self.tray.take();
        self.servers.stop_all();
        event_loop.exit();
    }

    /// Refresh the status line, tooltip, icon colour and item enabled
    /// states from one snapshot (issue #25/Q30). Called every poll cycle;
    /// only changed values are pushed to the menu.
    fn refresh_status(&mut self) {
        let snapshot = self.shared.tray_snapshot(now_ms());
        let status = tray::derive_status(&snapshot);
        let label = status.label();
        if label != self.last_status_label {
            self.status_item.set_text(&label);
            self.last_status_label = label;
        }
        self.pause_item.set_text(if self.shared.is_paused() {
            RESUME_LABEL
        } else {
            PAUSE_LABEL
        });
        // Q30: Show pairing code disabled while Paused; Confirm pairing
        // enabled exactly while a verified submission awaits it.
        self.show_pairing_item
            .set_enabled(snapshot.show_pairing_enabled());
        self.confirm_pairing_item
            .set_enabled(snapshot.confirm_enabled());
        // Q30: "Request input permission again" exists only in the
        // input-unavailable state (before Pause in the menu order).
        let visible = snapshot.request_input_again_visible();
        if visible != self.last_request_input_visible {
            self.last_request_input_visible = visible;
            if let Some(menu) = self.menu_handle.as_ref() {
                if visible {
                    // Insert before Pause (position 5: status, show,
                    // confirm, paired, setup, [request], pause, quit).
                    let _ = menu.insert(&self.request_input_item, 5);
                } else {
                    let _ = menu.remove(&self.request_input_item);
                }
            }
        }
        if let Some(tray) = self.tray.as_ref() {
            let _ = tray.set_tooltip(Some(status.tooltip(&self.pc_name, self.port)));
            let _ = tray.set_icon(Some(placeholder_icon(status.icon_rgb())));
        }
    }

    /// The one PC action that opens a Pairing Attempt. No ambient mode exists.
    /// Issue #25/D3: also opens the live pairing page on the loopback admin
    /// server (replacing the static temp `file://` dialog); the page shows
    /// waiting-for-Phone until the Phone says hello.
    fn open_pairing(&self) {
        let mut nonce = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut nonce);
        self.shared.open_attempt(now_ms(), nonce);
        eprintln!("Pairing Attempt opened; waiting for the Phone to connect");
        if let Some(port) = self.servers.admin.as_ref().map(|server| server.port()) {
            open_url(&format!("http://127.0.0.1:{port}/pairing"));
        } else {
            eprintln!("admin page unavailable; D3 page not opened");
        }
    }

    fn confirm_pairing(&self) {
        if self.shared.pc_confirm(now_ms()) {
            eprintln!("Pairing confirmed on the PC; waiting for the Phone to finish");
        } else {
            eprintln!("No live Pairing Attempt to confirm");
        }
    }
}

/// A solid-colour square standing in for the real tray icon, in the status
/// colour (green connected, amber pairing, grey-blue waiting, red paused).
fn placeholder_icon(rgb: [u8; 3]) -> Icon {
    tray::solid_icon(rgb)
}

impl ApplicationHandler for Agent {
    fn resumed(&mut self, _event_loop: &ActiveEventLoop) {
        if self.tray.is_some() {
            return;
        }

        let menu = self.menu.take().expect("tray menu was already consumed");
        let status = tray::derive_status(&self.shared.tray_snapshot(now_ms()));
        self.tray = Some(
            TrayIconBuilder::new()
                .with_menu(Box::new(menu))
                .with_tooltip(status.tooltip(&self.pc_name, self.port))
                .with_icon(placeholder_icon(status.icon_rgb()))
                .build()
                .expect("failed to create tray icon"),
        );
        self.last_status_label = status.label();
        self.pause_item.set_text(if self.shared.is_paused() {
            RESUME_LABEL
        } else {
            PAUSE_LABEL
        });
        eprintln!(
            "Kemon agent running; tray menu: {SHOW_PAIRING_LABEL} / {CONFIRM_PAIRING_LABEL} / {PAIRED_DEVICES_LABEL} / {SETUP_HELP_LABEL} / {PAUSE_LABEL} / {QUIT_LABEL}"
        );
    }

    fn window_event(
        &mut self,
        _event_loop: &ActiveEventLoop,
        _window_id: winit::window::WindowId,
        _event: winit::event::WindowEvent,
    ) {
        // The agent has no windows.
    }

    fn about_to_wait(&mut self, event_loop: &ActiveEventLoop) {
        // Issue #25 (Q32): Pause/Resume from the loopback status page
        // (GNOME launcher) — applied exactly like the tray toggle.
        while let Ok(target_paused) = self.pause_requests.try_recv() {
            if target_paused && !self.shared.is_paused() {
                self.pause();
            } else if !target_paused && self.shared.is_paused() {
                self.resume_or_start();
            }
            eprintln!("Kemon agent pause state set from the status page");
            self.refresh_status();
        }
        while let Ok(event) = MenuEvent::receiver().try_recv() {
            if event.id == self.quit_id {
                eprintln!("Kemon agent quitting from tray menu");
                self.shutdown(event_loop);
                return;
            }
            if event.id == self.pause_id {
                if self.shared.is_paused() {
                    self.resume_or_start();
                    eprintln!("Kemon agent resumed from tray menu");
                } else {
                    self.pause();
                }
                self.refresh_status();
                continue;
            }
            if event.id == self.show_pairing_id {
                self.open_pairing();
            }
            if event.id == self.confirm_pairing_id {
                self.confirm_pairing();
                self.refresh_status();
            }
            if event.id == self.setup_help_id {
                // D1: the localhost Setup help page (available while Paused).
                match self.servers.admin_url() {
                    Some(url) => open_url(&format!("{}setup", url)),
                    None => eprintln!("admin page unavailable; Setup help not opened"),
                }
            }
            if event.id == self.request_input_id {
                // Issue #25/Q29: re-request Wayland portal consent without
                // restarting the agent process.
                self.shared.request_input_permission_again();
                eprintln!("re-requesting input permission from the tray menu");
                self.refresh_status();
            }
            if event.id == self.paired_devices_id {
                // FR-11: the live localhost page (list, rename, one-click
                // revoke per entry). If the page failed to start, fall back
                // to the static snapshot so the list is still readable.
                match self.servers.admin_url() {
                    Some(url) => open_url(&url),
                    None => {
                        let snap = self.shared.tray_snapshot(now_ms());
                        let html =
                            tray::paired_devices_html(&snap.paired, snap.active_device_id.as_ref());
                        open_html_page("kemon-paired-devices.html", &html, "paired devices");
                    }
                }
            }
        }

        self.refresh_status();
        event_loop.set_control_flow(ControlFlow::WaitUntil(Instant::now() + POLL_INTERVAL));
    }
}

fn main() {
    let event_loop = EventLoop::new().expect("failed to initialise event loop");

    let pc_name = discovery::pc_name();
    let port = discovery::control_port();

    let identity_dir = data_dir();
    let identity = match Identity::load_or_create(&identity_dir) {
        Ok(identity) => identity,
        Err(error) => {
            eprintln!("Could not initialise the PC identity: {error:?}");
            return;
        }
    };
    let shared = Arc::new(Shared::new(identity.fingerprint(), identity_dir.clone()));
    // FR-05/FR-12: the platform injection seam. Windows runs SendInput at
    // user level (ADR-0002); Linux runs XTest on X11 or the portal EIS on
    // Wayland (ADR-0003). The Linux choice is made off the main thread
    // because portal consent blocks on the user.
    #[cfg(windows)]
    {
        *shared.injector.lock().unwrap() =
            Some(Arc::new(injector::windows::SendInputInjector::new()) as Arc<dyn InputInjector>);
    }
    #[cfg(target_os = "linux")]
    {
        // Synchronous: registration must win the race against the servers
        // started below (events before registration would be dropped
        // silently). The only blocking part -- EIS portal consent -- runs
        // in the EIS worker thread inside the injector itself.
        let session = injector::linux::detect_session();
        let choice = injector::linux::startup_choice(session);
        if let Some(error) = &choice.error {
            eprintln!("input injection unavailable: {error}");
        }
        let injector =
            injector::linux::LinuxInjector::from_session(session, &choice, &identity_dir);
        *shared.injector.lock().unwrap() = Some(Arc::new(injector) as Arc<dyn InputInjector>);
    }
    #[cfg(not(any(windows, target_os = "linux")))]
    {
        *shared.injector.lock().unwrap() =
            Some(Arc::new(injector::windows::SendInputInjector::new()) as Arc<dyn InputInjector>);
    }
    {
        let pc_name = pc_name.clone();
        shared
            .on_offer
            .lock()
            .unwrap()
            .push(Box::new(move |dialog: PairingDialog| {
                let payload = QrPayload {
                    version: 1,
                    nonce: dialog.nonce,
                    value: dialog.value.clone(),
                    pc_fp: dialog.pc_fp,
                    host: lan_address(),
                    port,
                    name: pc_name.clone(),
                };
                show_pairing_dialog(&payload, &dialog.value, &dialog.display_name);
            }));
    }
    shared
        .on_paired
        .lock()
        .unwrap()
        .push(Box::new(move |device| {
            eprintln!(
                "Paired Phone '{}' (Device Identity {})",
                device.display_name,
                device
                    .device_id
                    .iter()
                    .map(|b| format!("{b:02x}"))
                    .collect::<String>()
            );
        }));

    // Issue #25 (Q32): the loopback status page's Pause/Resume control
    // (GNOME launcher surface) reaches the tray loop through this channel,
    // so it stops/starts the real servers exactly like the tray toggle.
    let (pause_tx, pause_rx) = std::sync::mpsc::channel::<bool>();
    shared
        .on_pause_toggle
        .lock()
        .unwrap()
        .push(Box::new(move |paused| {
            let _ = pause_tx.send(paused);
        }));

    let mut servers = Servers::blank();
    servers.start_all(&pc_name, port, &identity, &shared);

    let mut agent = Agent::new(servers, shared, identity, pc_name, port, pause_rx);
    event_loop
        .run_app(&mut agent)
        .expect("tray event loop failed");
}

#[cfg(test)]
mod lifecycle_tests {
    use super::*;
    use std::net::TcpStream;

    // FR-10: the tray's Start/Pause/Resume owns the servers. Pausing stops
    // them (the port refuses), resuming re-listens on the same port.
    #[test]
    fn pause_stops_listening_and_resume_restarts_on_the_same_port() {
        let dir = std::env::temp_dir().join(format!(
            "kemon-lifecycle-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir));
        let mut servers = Servers::blank();

        servers.start_all("Lifecycle PC", 0, &identity, &shared);
        let port = servers
            .control
            .as_ref()
            .expect("control server started")
            .local_addr()
            .port();
        assert!(port != 0);
        assert!(TcpStream::connect(("127.0.0.1", port)).is_ok());

        servers.stop_all();
        assert!(
            TcpStream::connect(("127.0.0.1", port)).is_err(),
            "port must refuse while paused"
        );

        servers.start_all("Lifecycle PC", port, &identity, &shared);
        assert!(TcpStream::connect(("127.0.0.1", port)).is_ok());
        servers.stop_all();
    }
}
