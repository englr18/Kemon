//! Windows exe prep (issue #38 / A1): embeds the application icon and the
//! VS_VERSIONINFO metadata into the Windows binary.
//!
//! The version numbers are derived from the Cargo package version
//! (`CARGO_PKG_VERSION`, set by Cargo from `agent/Cargo.toml`) — never a
//! hardcoded release version — so a dry-run build at 0.1.0 carries 0.1.0
//! metadata and the 1.0.0 release-prep bump carries 1.0.0.
//!
//! Windows targets only; on every other platform this build script is a
//! no-op, so the Linux build is unchanged. `winresource` invokes rc.exe
//! from the Windows SDK (`C:\Program Files (x86)\Windows Kits\10\bin\<ver>\x64\rc.exe`
//! on the canonical install, found via the registry / RC_PATH). The crate
//! is a Windows-only build-dependency, so the embed call is cfg-gated.

fn main() {
    #[cfg(windows)]
    embed_resources();
}

#[cfg(windows)]
fn embed_resources() {
    let version = std::env::var("CARGO_PKG_VERSION").expect("CARGO_PKG_VERSION set by Cargo");
    let mut parts = version.split('.');
    let major: u64 = parts.next().and_then(|p| p.parse().ok()).expect("CARGO_PKG_VERSION major");
    let minor: u64 = parts.next().and_then(|p| p.parse().ok()).expect("CARGO_PKG_VERSION minor");
    let patch: u64 = parts.next().and_then(|p| p.parse().ok()).expect("CARGO_PKG_VERSION patch");
    if parts.next().is_some() {
        panic!("CARGO_PKG_VERSION '{version}' is not a strict X.Y.Z version");
    }
    let packed: u64 = (major << 48) | (minor << 32) | (patch << 16);
    let version4 = format!("{version}.0");

    let mut res = winresource::WindowsResource::new();
    res.set_icon("resources/kemon.ico")
        .set("FileVersion", &version4)
        .set("ProductVersion", &version4)
        .set("ProductName", "Kemon")
        .set("FileDescription", "Kemon desktop agent")
        .set("InternalName", "kemon-agent")
        .set("OriginalFilename", "kemon-agent.exe")
        .set_version_info(winresource::VersionInfo::FILEVERSION, packed)
        .set_version_info(winresource::VersionInfo::PRODUCTVERSION, packed);
    res.compile().expect("failed to embed Windows resources");
}
