//! Kemon desktop agent.
//!
//! FR-01: while the agent runs it advertises itself over mDNS/DNS-SD so a Phone
//! on the same network can list it. FR-03: a TLS 1.3 control server accepts
//! Pairing only during an attempt opened explicitly from the tray, and every
//! flow needs one explicit tray confirmation. Input injection and settings are
//! still absent.

mod cert;
mod control;
mod discovery;
mod injector;
mod movement;
mod pairing;
mod session;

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

const START_LABEL: &str = "Start";
const STOP_LABEL: &str = "Stop";
const QUIT_LABEL: &str = "Quit";
const SHOW_PAIRING_LABEL: &str = "Show pairing code";
const CONFIRM_PAIRING_LABEL: &str = "Confirm pairing";
const REVOKE_LABEL: &str = "Revoke paired devices";

/// The movement UDP port, next to the control TCP port (FR-05; see
/// docs/protocol/pairing.md "Movement channel"). KEMON_PORT overrides both.
pub const MOVEMENT_PORT_OFFSET: u16 = 1;

const POLL_INTERVAL: Duration = Duration::from_millis(100);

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
    let safe_name = display_name
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;");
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
    let path = std::env::temp_dir().join("kemon-pairing.html");
    if let Err(error) = std::fs::write(&path, html) {
        eprintln!("Could not write pairing dialog: {error}");
        return;
    }
    eprintln!("Pairing dialog shown for '{display_name}'; Verification Value: {value}");

    #[cfg(windows)]
    let result = std::process::Command::new("cmd")
        .args(["/c", "start", "", path.to_string_lossy().as_ref()])
        .spawn();
    #[cfg(not(windows))]
    let result = std::process::Command::new("xdg-open")
        .arg(&path)
        .spawn();

    if let Err(error) = result {
        eprintln!("Could not open the pairing dialog: {error}");
    }
}

struct Agent {
    menu: Option<Menu>,
    start_id: MenuId,
    stop_id: MenuId,
    quit_id: MenuId,
    show_pairing_id: MenuId,
    confirm_pairing_id: MenuId,
    revoke_id: MenuId,
    tray: Option<TrayIcon>,
    advertiser: Option<Advertiser>,
    control: Option<ControlServer>,
    movement: Option<MovementServer>,
    shared: Arc<Shared>,
    identity: Identity,
    pc_name: String,
    port: u16,
}

impl Agent {
    fn new(
        advertiser: Option<Advertiser>,
        control: Option<ControlServer>,
        movement: Option<MovementServer>,
        shared: Arc<Shared>,
        identity: Identity,
        pc_name: String,
        port: u16,
    ) -> Self {
        let menu = Menu::new();
        let show_pairing = MenuItem::new(SHOW_PAIRING_LABEL, true, None);
        let confirm_pairing = MenuItem::new(CONFIRM_PAIRING_LABEL, true, None);
        let revoke = MenuItem::new(REVOKE_LABEL, true, None);
        let start = MenuItem::new(START_LABEL, true, None);
        let stop = MenuItem::new(STOP_LABEL, true, None);
        let quit = MenuItem::new(QUIT_LABEL, true, None);
        menu.append_items(&[
            &show_pairing,
            &confirm_pairing,
            &revoke,
            &start,
            &stop,
            &quit,
        ])
        .expect("failed to build tray menu");

        Self {
            menu: Some(menu),
            start_id: start.id().clone(),
            stop_id: stop.id().clone(),
            quit_id: quit.id().clone(),
            show_pairing_id: show_pairing.id().clone(),
            confirm_pairing_id: confirm_pairing.id().clone(),
            revoke_id: revoke.id().clone(),
            tray: None,
            advertiser,
            control,
            movement,
            shared,
            identity,
            pc_name,
            port,
        }
    }

    /// The one PC action that opens a Pairing Attempt. No ambient mode exists.
    /// The dialog is shown once the Phone's certificate is known (see `on_offer`).
    fn open_pairing(&self) {
        let mut nonce = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut nonce);
        self.shared.open_attempt(now_ms(), nonce);
        eprintln!("Pairing Attempt opened; waiting for the Phone to connect");
    }

    fn confirm_pairing(&self) {
        if self.shared.pc_confirm(now_ms()) {
            eprintln!("Pairing confirmed on the PC; waiting for the Phone to finish");
        } else {
            eprintln!("No live Pairing Attempt to confirm");
        }
    }
}

/// A solid-colour square standing in for the real tray icon. Building it from
/// raw RGBA keeps the binary free of image/asset dependencies.
fn placeholder_icon() -> Icon {
    const SIZE: u32 = 32;
    let mut rgba = vec![0u8; (SIZE * SIZE * 4) as usize];
    for pixel in rgba.chunks_exact_mut(4) {
        pixel[0] = 0x3F;
        pixel[1] = 0x51;
        pixel[2] = 0xB5;
        pixel[3] = 0xFF;
    }
    Icon::from_rgba(rgba, SIZE, SIZE).expect("failed to create tray icon")
}

impl ApplicationHandler for Agent {
    fn resumed(&mut self, _event_loop: &ActiveEventLoop) {
        if self.tray.is_some() {
            return;
        }

        let menu = self.menu.take().expect("tray menu was already consumed");
        self.tray = Some(
            TrayIconBuilder::new()
                .with_menu(Box::new(menu))
                .with_tooltip("Kemon agent")
                .with_icon(placeholder_icon())
                .build()
                .expect("failed to create tray icon"),
        );
        eprintln!(
            "Kemon agent running; tray menu: {SHOW_PAIRING_LABEL} / {CONFIRM_PAIRING_LABEL} / {REVOKE_LABEL} / {START_LABEL} / {STOP_LABEL} / {QUIT_LABEL}"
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
        while let Ok(event) = MenuEvent::receiver().try_recv() {
            if event.id == self.quit_id || event.id == self.stop_id {
                eprintln!("Kemon agent stopping from tray menu");
                self.tray.take();
                if let Some(advertiser) = self.advertiser.take() {
                    advertiser.stop();
                }
                if let Some(control) = self.control.take() {
                    control.stop();
                }
                if let Some(movement) = self.movement.take() {
                    movement.stop();
                }
                event_loop.exit();
                return;
            }
            if event.id == self.show_pairing_id {
                self.open_pairing();
            }
            if event.id == self.confirm_pairing_id {
                self.confirm_pairing();
            }
            if event.id == self.revoke_id {
                self.shared.revoke();
                eprintln!("Revoked Paired Devices; Sessions dropped; the Phone may pair again later");
            }
            if event.id == self.start_id {
                eprintln!("Start requested; discovery and the control server run while the agent runs");
            }
        }

        event_loop.set_control_flow(ControlFlow::WaitUntil(Instant::now() + POLL_INTERVAL));
    }
}

fn main() {
    let event_loop = EventLoop::new().expect("failed to initialise event loop");

    let pc_name = discovery::pc_name();
    let port = discovery::control_port();
    let advertiser = match Advertiser::start(&pc_name, port) {
        Ok(advertiser) => {
            eprintln!("Advertising '{pc_name}' as {SERVICE_TYPE} on port {port}");
            Some(advertiser)
        }
        Err(error) => {
            eprintln!("mDNS advertisement unavailable: {error}");
            None
        }
    };

    let identity_dir = data_dir();
    let identity = match Identity::load_or_create(&identity_dir) {
        Ok(identity) => identity,
        Err(error) => {
            eprintln!("Could not initialise the PC identity: {error:?}");
            return;
        }
    };
    let shared = Arc::new(Shared::new(identity.fingerprint(), identity_dir.clone()));
    // FR-05: the platform injection seam. Windows runs SendInput at user
    // level (ADR-0002); other platforms log loudly until their slice lands.
    *shared.injector.lock().unwrap() = Some(Arc::new(
        injector::windows::SendInputInjector::new(),
    ) as Arc<dyn InputInjector>);
    {
        let pc_name = pc_name.clone();
        let port = port;
        shared.on_offer.lock().unwrap().push(Box::new(move |dialog: PairingDialog| {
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
    shared.on_paired.lock().unwrap().push(Box::new(move |device| {
        eprintln!(
            "Paired Phone '{}' (Device Identity {})",
            device.display_name,
            device.device_id.iter().map(|b| format!("{b:02x}")).collect::<String>()
        );
    }));

    let control = match ControlServer::start(port, identity.clone(), shared.clone()) {
        Ok(server) => {
            eprintln!("TLS 1.3 control server listening on port {port}");
            Some(server)
        }
        Err(error) => {
            eprintln!("Control server unavailable: {error:?}");
            None
        }
    };

    // FR-05: the encrypted UDP movement channel, next to the control port.
    let movement = match MovementServer::start(port + MOVEMENT_PORT_OFFSET, shared.clone()) {
        Ok(server) => {
            eprintln!(
                "Movement receiver listening on UDP port {}",
                server.local_addr().port()
            );
            Some(server)
        }
        Err(error) => {
            eprintln!("Movement receiver unavailable: {error:?}");
            None
        }
    };

    let mut agent = Agent::new(advertiser, control, movement, shared, identity, pc_name, port);
    event_loop
        .run_app(&mut agent)
        .expect("tray event loop failed");
}
