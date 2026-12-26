//! Windows exe prep (issue #38 / A1): embeds the application icon and the
//! VS_VERSIONINFO metadata into the Windows binary.
//!
//! The version numbers are derived from the Cargo package version
//! (`CARGO_PKG_VERSION`, set by Cargo from `agent/Cargo.toml`) — never a
//! hardcoded release version — so a dry-run build carries the manifest
//! version's metadata, and the 1.0.0 release-prep bump carries 1.0.0.
//!
//! Windows targets only; on every other platform this build script is a
//! no-op, so the Linux build is unchanged. Gated on the *target* OS
//! (`CARGO_CFG_TARGET_OS`), not the host cfg, so a cross-compile embeds
//! exactly when the target is Windows. `winresource` invokes the Windows
//! SDK resource compiler (rc.exe), found via the registry / RC_PATH. The
//! crate is a Windows-only build-dependency, so the embed call is cfg-gated
//! (host cfg and target cfg coincide in both CI jobs).

fn main() {
    if std::env::var_os("CARGO_CFG_TARGET_OS").as_deref() != Some(std::ffi::OsStr::new("windows")) {
        return;
    }
    #[cfg(windows)]
    embed_resources();
}

#[cfg(windows)]
fn embed_resources() {
    let version = std::env::var("CARGO_PKG_VERSION").expect("CARGO_PKG_VERSION set by Cargo");
    let mut nums = [0u64; 3];
    let mut parts = version.split('.');
    for slot in nums.iter_mut() {
        *slot = parts
            .next()
            .and_then(|p| p.parse().ok())
            .unwrap_or_else(|| panic!("CARGO_PKG_VERSION '{version}' is not a strict X.Y.Z version"));
    }
    if parts.next().is_some() {
        panic!("CARGO_PKG_VERSION '{version}' is not a strict X.Y.Z version");
    }
    let packed: u64 = (nums[0] << 48) | (nums[1] << 32) | (nums[2] << 16);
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
