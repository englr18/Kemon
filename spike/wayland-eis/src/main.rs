//! Kemon issue #16 spike.
//!
//! Linux is the only supported platform: the code talks to the XDG RemoteDesktop
//! portal and drives the returned EIS fd with the pure-Rust `reis` client.
//! The pure decision logic lives in modules that can be tested on the PC used
//! to author the spike.

mod consent;
mod inject;

#[cfg(target_os = "linux")]
mod linux;

#[cfg(target_os = "linux")]
fn main() -> std::process::ExitCode {
    linux::main()
}

#[cfg(not(target_os = "linux"))]
fn main() {
    println!(
        "kemon-wayland-spike runs only on Linux (GNOME/KDE Wayland). \
         Build and run it in the Fedora VM; see README.md."
    );
}
