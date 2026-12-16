//! Kemon desktop agent.
//!
//! Implements FR-01: while the agent runs it advertises itself over mDNS/DNS-SD
//! so a Phone on the same network can list it. Pairing, input injection,
//! settings and telemetry are still absent; the tray menu remains a placeholder
//! with Start, Stop and Quit.

mod discovery;

use std::time::{Duration, Instant};

use discovery::{Advertiser, SERVICE_TYPE};

use tray_icon::menu::{Menu, MenuEvent, MenuId, MenuItem};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};
use winit::application::ApplicationHandler;
use winit::event_loop::{ActiveEventLoop, ControlFlow, EventLoop};

const START_LABEL: &str = "Start";
const STOP_LABEL: &str = "Stop";
const QUIT_LABEL: &str = "Quit";

const POLL_INTERVAL: Duration = Duration::from_millis(100);

struct Agent {
    menu: Option<Menu>,
    start_id: MenuId,
    stop_id: MenuId,
    quit_id: MenuId,
    tray: Option<TrayIcon>,
    advertiser: Option<Advertiser>,
}

impl Agent {
    fn new(advertiser: Option<Advertiser>) -> Self {
        let menu = Menu::new();
        let start = MenuItem::new(START_LABEL, true, None);
        let stop = MenuItem::new(STOP_LABEL, true, None);
        let quit = MenuItem::new(QUIT_LABEL, true, None);
        menu.append_items(&[&start, &stop, &quit])
            .expect("failed to build tray menu");

        Self {
            menu: Some(menu),
            start_id: start.id().clone(),
            stop_id: stop.id().clone(),
            quit_id: quit.id().clone(),
            tray: None,
            advertiser,
        }
    }
}

/// A solid-colour square standing in for the real tray icon. Building it from
/// raw RGBA keeps the skeleton free of image/asset dependencies.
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
        eprintln!("Kemon agent running; tray menu: {START_LABEL} / {STOP_LABEL} / {QUIT_LABEL}");
    }

    fn window_event(
        &mut self,
        _event_loop: &ActiveEventLoop,
        _window_id: winit::window::WindowId,
        _event: winit::event::WindowEvent,
    ) {
        // The skeleton has no windows.
    }

    fn about_to_wait(&mut self, event_loop: &ActiveEventLoop) {
        while let Ok(event) = MenuEvent::receiver().try_recv() {
            if event.id == self.quit_id || event.id == self.stop_id {
                eprintln!("Kemon agent stopping from tray menu");
                self.tray.take();
                if let Some(advertiser) = self.advertiser.take() {
                    advertiser.stop();
                }
                event_loop.exit();
                return;
            }
            if event.id == self.start_id {
                eprintln!("Start requested; discovery runs whenever the agent is running");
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

    let mut agent = Agent::new(advertiser);
    event_loop
        .run_app(&mut agent)
        .expect("tray event loop failed");
}
