//! Kemon desktop agent skeleton.
//!
//! This binary deliberately does no product work yet: no discovery, pairing,
//! input injection, settings or telemetry. It only places a placeholder icon
//! in the system tray with three menu entries — Start, Stop and Quit.
//! Start and Stop reserve the agent lifecycle slots that FR-10 will fill; for
//! now Stop and Quit both end the process.

use std::time::{Duration, Instant};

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
}

impl Agent {
    fn new() -> Self {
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
                .with_tooltip("Kemon agent (skeleton)")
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
                event_loop.exit();
                return;
            }
            if event.id == self.start_id {
                eprintln!("Start requested (placeholder; the agent is already running)");
            }
        }

        event_loop.set_control_flow(ControlFlow::WaitUntil(Instant::now() + POLL_INTERVAL));
    }
}

fn main() {
    let event_loop = EventLoop::new().expect("failed to initialise event loop");
    let mut agent = Agent::new();
    event_loop
        .run_app(&mut agent)
        .expect("tray event loop failed");
}
