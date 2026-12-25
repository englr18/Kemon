//! FR-12 Linux injection dispatch (SPEC section 7, ADR-0003): which backend
//! serves this session, and when the `uinput` opt-in fallback may engage.
//!
//! The backend choice is a pure function of the session facts (from the
//! environment and the portal version) so the consent rule is tested
//! without a desktop session: X11 → XTest; Wayland → portal EIS; a denied
//! or revoked consent → clear tray error, never a silent `uinput` switch;
//! `uinput` only when the compositor has no portal v2 at all *and* the user
//! opted in via `KEMON_UINPUT=1`.

use crate::injector::InputEvent;

#[path = "eis.rs"]
pub mod eis;
#[path = "uinput.rs"]
pub mod uinput;
#[path = "xtest.rs"]
pub mod xtest;

/// The graphical session type this PC runs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SessionType {
    X11,
    Wayland,
    Unknown,
}

/// Which injector backend serves the session.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Backend {
    /// XTest on X11 (primary path).
    XTest,
    /// RemoteDesktop portal v2 + EIS on Wayland (primary path).
    PortalEis,
    /// `uinput`, only as the documented opt-in fallback.
    Uinput,
    /// No backend: consent was denied/revoked, or the session is unknown.
    /// Input goes nowhere and the tray shows a clear error.
    Unavailable,
}

/// The outcome of choosing a backend.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Choice {
    pub backend: Backend,
    /// The tray-visible error when injection cannot happen; `None` when it can.
    pub error: Option<String>,
}

/// Choose the injection backend for one session. `portal_version` is the
/// RemoteDesktop portal interface version (`None` when the portal is absent
/// or unqueryable); `uinput_opted_in` is the user's explicit
/// `KEMON_UINPUT=1`. The rules are ADR-0003 verbatim:
///
/// - X11 always uses XTest (primary).
/// - Wayland with portal v2 uses EIS — and, once connected, exclusively.
/// - Wayland without portal v2 uses `uinput` only when the user opted in;
///   otherwise the tray shows a clear error. Never a silent switch.
/// - An unknown session type is never guessed.
pub fn choose_backend(
    session: SessionType,
    portal_version: Option<u32>,
    uinput_opted_in: bool,
) -> Choice {
    match session {
        SessionType::X11 => {
            // XTest is the X11 primary path. The documented opt-in
            // (`KEMON_UINPUT=1`, ADR-0003) selects uinput instead, for
            // applications that ignore synthetic XTest events.
            if uinput_opted_in {
                Choice {
                    backend: Backend::Uinput,
                    error: None,
                }
            } else {
                Choice {
                    backend: Backend::XTest,
                    error: None,
                }
            }
        }
        SessionType::Wayland => match portal_version {
            Some(version) if version >= 2 => Choice {
                backend: Backend::PortalEis,
                error: None,
            },
            _ => {
                if uinput_opted_in {
                    Choice {
                        backend: Backend::Uinput,
                        error: None,
                    }
                } else {
                    Choice {
                        backend: Backend::Unavailable,
                        error: Some(
                            "Wayland input needs the RemoteDesktop portal (version 2); \
                             set KEMON_UINPUT=1 to use the uinput fallback instead"
                                .into(),
                        ),
                    }
                }
            }
        },
        SessionType::Unknown => Choice {
            backend: Backend::Unavailable,
            error: Some(
                "could not determine the graphical session (neither X11 nor Wayland); \
                 input injection is unavailable"
                    .into(),
            ),
        },
    }
}

/// Read `KEMON_UINPUT`: only the exact value `1` opts in. Anything else —
/// unset, `0`, typos — is off, so a stray environment variable can never
/// enable the fallback implicitly.
pub fn uinput_opted_in() -> bool {
    std::env::var("KEMON_UINPUT").is_ok_and(|value| value == "1")
}

/// Which fallback engages, if any. One decision used by both the startup
/// choice and the live EIS-failure swap, so the consent rule lives in one
/// place (ADR-0003): consent loss never falls back; a too-old/absent
/// portal falls back only with the user's opt-in.
#[cfg(target_os = "linux")]
pub fn fallback_backend(failure: EisFailure) -> Backend {
    if failure.fallback_allowed(uinput_opted_in()) {
        Backend::Uinput
    } else {
        Backend::Unavailable
    }
}

/// The startup backend choice: known from the session type alone until the
/// portal version is queried (the Wayland worker queries it during connect
/// and, on `PortalTooOld` -- portal absent or below v2 -- with the opt-in
/// set, swaps in `uinput` via [`fallback_backend`]).
#[cfg(target_os = "linux")]
pub fn startup_choice(session: SessionType) -> Choice {
    match session {
        SessionType::Wayland => {
            // Optimistically EIS; the worker confirms the portal during
            // connect and reports PortalTooOld when it is absent or below
            // v2, which the opt-in fallback then engages on (SPEC section 13.7).
            Choice {
                backend: Backend::PortalEis,
                error: None,
            }
        }
        other => choose_backend(other, None, uinput_opted_in()),
    }
}

/// Detect the session type from the environment. Wayland wins when both are
/// present (GNOME/KDE Wayland sessions still set `DISPLAY` for XWayland, and
/// XTest there would silently go nowhere — the cua-driver failure mode).
/// `KEMON_SESSION=x11|wayland` overrides detection for testing.
pub fn detect_session() -> SessionType {
    detect_from_env(|key| std::env::var(key).ok())
}

/// Pure core of [`detect_session`], over an explicit environment map so the
/// precedence rules are testable without mutating process state, and so the
/// same logic runs on every platform in tests.
fn detect_from_env(get: impl Fn(&str) -> Option<String>) -> SessionType {
    if let Some(forced) = get("KEMON_SESSION") {
        match forced.as_str() {
            "x11" => return SessionType::X11,
            "wayland" => return SessionType::Wayland,
            _ => {}
        }
    }
    if get("WAYLAND_DISPLAY").is_some() {
        return SessionType::Wayland;
    }
    match get("XDG_SESSION_TYPE").as_deref() {
        Some("wayland") => return SessionType::Wayland,
        Some("x11") => return SessionType::X11,
        _ => {}
    }
    if get("DISPLAY").is_some() {
        return SessionType::X11;
    }
    SessionType::Unknown
}

/// Why the EIS path stopped: the tray error class (SPEC section 7 — a denied
/// or revoked permission is shown as a clear tray error and never silently
/// falls back to `uinput`; `uinput` is only for compositors without portal
/// v2, as the opt-in fallback).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EisFailure {
    /// The user denied/cancelled the consent dialog.
    Denied,
    /// Consent was revoked after being granted (session closed, EIS gone).
    Revoked,
    /// The portal lacks v2: the only path where the opt-in `uinput` fallback may engage.
    PortalTooOld,
    /// Anything else (transport, parsing): still no silent fallback.
    Other,
}

impl EisFailure {
    /// The tray-visible message for this failure.
    pub fn tray_message(&self) -> String {
        match self {
            EisFailure::Denied => {
                "Wayland input permission was denied; input injection is stopped \
                 (it will not fall back to uinput)"
                    .into()
            }
            EisFailure::Revoked => {
                "Wayland input permission was revoked; input injection is stopped \
                 (it will not fall back to uinput)"
                    .into()
            }
            EisFailure::PortalTooOld => {
                "the RemoteDesktop portal does not support version 2, which \
                 ConnectToEIS and consent persistence require; set KEMON_UINPUT=1 \
                 to use the uinput fallback"
                    .into()
            }
            EisFailure::Other => "Wayland input (EIS) failed; input injection is stopped \
                 (it will not fall back to uinput)"
                .into(),
        }
    }

    /// True only for [`EisFailure::PortalTooOld`] when the user opted in to
    /// `uinput`. Denial/revocation never falls back: that would bypass the
    /// user's consent (ADR-0003).
    pub fn fallback_allowed(&self, uinput_opted_in: bool) -> bool {
        matches!(self, EisFailure::PortalTooOld) && uinput_opted_in
    }
}

/// Classify a portal/EIS error description onto [`EisFailure`]. Pure, so the
/// consent rules are testable on any platform; the Linux worker maps ashpd
/// errors onto this string first.
pub fn classify_eis_error(message: &str) -> EisFailure {
    let lower = message.to_ascii_lowercase();
    if lower.contains("cancel") || lower.contains("denied") || lower.contains("dismiss") {
        EisFailure::Denied
    } else if lower.contains("revok") || lower.contains("not allowed") {
        EisFailure::Revoked
    } else if lower.contains("requires version") {
        EisFailure::PortalTooOld
    } else {
        EisFailure::Other
    }
}

/// The EIS consent persistence: the portal's single-use restore token,
/// persisted in the agent's data directory so reconnects do not re-prompt.
pub fn token_file(dir: &std::path::Path) -> std::path::PathBuf {
    dir.join("wayland-restore-token.txt")
}

pub fn load_token(dir: &std::path::Path) -> Option<String> {
    let text = std::fs::read_to_string(token_file(dir)).ok()?;
    let token = text.trim().to_owned();
    (!token.is_empty()).then_some(token)
}

pub fn save_token(dir: &std::path::Path, token: &str) {
    let _ = std::fs::create_dir_all(dir);
    // The restore token is a standing consent grant (it lets the agent
    // inject without re-promoting), so keep it owner-only: 0600 on Unix.
    // Best-effort: the file is later only a hint for skipping the dialog.
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt as _;
        if let Ok(mut file) = std::fs::OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(true)
            .mode(0o600)
            .open(token_file(dir))
        {
            use std::io::Write as _;
            let _ = file.write_all(token.as_bytes());
            return;
        }
    }
    #[cfg(not(unix))]
    {
        let _ = std::fs::write(token_file(dir), token);
    }
}

pub fn clear_token(dir: &std::path::Path) {
    let _ = std::fs::remove_file(token_file(dir));
}

/// The platform injector behind the [`crate::injector::InputInjector`] seam
/// on Linux. Created once from the session facts; the EIS path spawns its
/// worker on this first injection.
#[cfg(target_os = "linux")]
pub enum LinuxInjector {
    XTest(xtest::XTestInjector),
    /// EIS plus its lazily-created opt-in `uinput` fallback device (created
    /// once, on the first `PortalTooOld` failure with the opt-in set).
    Eis {
        injector: eis::EisInjector,
        fallback: std::sync::Mutex<Option<uinput::UinputInjector>>,
    },
    Uinput(uinput::UinputInjector),
    Unavailable {
        startup_error: Option<String>,
    },
}

#[cfg(target_os = "linux")]
impl LinuxInjector {
    /// Build the injector for this session. `data_dir` holds the persisted
    /// EIS restore token. Blocking portal setup (EIS consent) happens in
    /// `EisInjector::new`, so this is called off the main thread.
    pub fn from_session(session: SessionType, choice: &Choice, data_dir: &std::path::Path) -> Self {
        match choice.backend {
            Backend::XTest => match xtest::XTestInjector::new() {
                Ok(injector) => Self::XTest(injector),
                Err(error) => {
                    eprintln!("XTest injection unavailable: {error}");
                    // The documented opt-in remedy (ADR-0003): apps/sessions
                    // where XTest is unusable may fall back to uinput.
                    if uinput_opted_in() {
                        if let Ok(device) = uinput::UinputInjector::new() {
                            eprintln!("using the opt-in uinput fallback instead of XTest");
                            return Self::Uinput(device);
                        }
                    }
                    Self::Unavailable {
                        startup_error: Some(format!("XTest injection unavailable: {error}")),
                    }
                }
            },
            Backend::PortalEis => Self::Eis {
                injector: eis::EisInjector::new(data_dir),
                fallback: std::sync::Mutex::new(None),
            },
            Backend::Uinput => match uinput::UinputInjector::new() {
                Ok(injector) => Self::Uinput(injector),
                Err(error) => {
                    eprintln!("uinput injection unavailable: {error}");
                    Self::Unavailable {
                        startup_error: Some(format!("uinput injection unavailable: {error}")),
                    }
                }
            },
            Backend::Unavailable => Self::Unavailable {
                startup_error: choice.error.clone(),
            },
        }
    }

    /// The tray-visible error currently blocking injection, if any: the
    /// live EIS failure after consent loss, or the startup choice error for
    /// `Unavailable`. `None` while a backend is accepting input (including
    /// when the opt-in `uinput` fallback has engaged for a too-old portal).
    pub fn current_error(&self) -> Option<String> {
        match self {
            Self::Eis { injector, .. } => match injector.failure() {
                Some(failure) if fallback_backend(failure) == Backend::Uinput => None,
                failure => failure.map(|failure| failure.tray_message()),
            },
            Self::Unavailable { startup_error } => startup_error.clone(),
            _ => None,
        }
    }
}

#[cfg(target_os = "linux")]
impl crate::injector::InputInjector for LinuxInjector {
    fn backend_label(&self) -> &'static str {
        // Issue #25 (D1.4): the live backend name for Setup help.
        match self {
            Self::XTest(_) => "XTest (X11)",
            Self::Eis { .. } => "RemoteDesktop portal EIS (Wayland)",
            Self::Uinput(_) => "uinput (opt-in fallback)",
            Self::Unavailable { .. } => "unavailable (see status line)",
        }
    }

    fn inject(&self, event: InputEvent) {
        match self {
            Self::XTest(injector) => injector.inject(event),
            Self::Eis { injector, fallback } => {
                // The one sanctioned backend swap (ADR-0003): a too-old
                // portal with the user's explicit uinput opt-in, via the
                // single `fallback_backend` decision. Consent loss never
                // reaches here -- denied/revoked stay errors.
                if injector
                    .failure()
                    .is_some_and(|failure| fallback_backend(failure) == Backend::Uinput)
                {
                    let mut slot = fallback.lock().unwrap();
                    if slot.is_none() {
                        match uinput::UinputInjector::new() {
                            Ok(device) => {
                                eprintln!(
                                    "RemoteDesktop portal is too old for ConnectToEIS; \
                                     using the opt-in uinput fallback (KEMON_UINPUT=1)"
                                );
                                *slot = Some(device);
                            }
                            Err(error) => {
                                eprintln!("uinput fallback unavailable: {error}");
                                return;
                            }
                        }
                    }
                    if let Some(device) = slot.as_ref() {
                        device.inject(event);
                    }
                } else {
                    injector.inject(event);
                }
            }
            Self::Uinput(injector) => injector.inject(event),
            Self::Unavailable { .. } => {
                // `InputEvent`'s Debug redacts typed text, so this stays
                // SPEC section 12-safe even for Text events.
                eprintln!("dropped input event, no Linux injector available: {event:?}");
            }
        }
    }

    fn status_error(&self) -> Option<String> {
        self.current_error()
    }

    fn request_permission_again(&self) {
        // Issue #25 (Q29): only the EIS backend has consent to renew.
        // The tray item is present exactly while an injector error
        // shows, so this is the recovery path for denial/revocation;
        // PortalTooOld with the opt-in already fell back to uinput
        // (no error, no item).
        if let Self::Eis { injector, .. } = self {
            injector.request_permission_again();
        }
    }
}

/// Off Linux there is no Linux injector; the platform-neutral decision logic
/// above (session detection, backend choice, consent classification, token
/// persistence) still compiles and is unit-tested here.
#[cfg(not(target_os = "linux"))]
pub struct LinuxInjector;

#[cfg(not(target_os = "linux"))]
impl LinuxInjector {
    pub fn from_session(
        _session: SessionType,
        _choice: &Choice,
        _data_dir: &std::path::Path,
    ) -> Self {
        Self
    }

    pub fn current_error(&self) -> Option<String> {
        None
    }
}

#[cfg(not(target_os = "linux"))]
impl crate::injector::InputInjector for LinuxInjector {
    fn backend_label(&self) -> &'static str {
        "the platform input injector"
    }

    fn inject(&self, event: InputEvent) {
        // No Linux injector off Linux; `Debug` redacts typed text (§12).
        eprintln!("dropped input event, no Linux injector on this platform: {event:?}");
    }

    fn request_permission_again(&self) {
        // Stub off Linux (see the `EisInjector` note): nothing to renew.
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn x11_uses_xtest_unless_the_uinput_opt_in_is_set() {
        // SPEC section 7: XTest is the X11 primary path, whatever the
        // portal says. The documented opt-in (ADR-0003) selects uinput
        // instead, for apps that ignore synthetic XTest events.
        for portal_version in [None, Some(1), Some(2)] {
            let choice = choose_backend(SessionType::X11, portal_version, false);
            assert_eq!(choice.backend, Backend::XTest, "portal {portal_version:?}");
            assert_eq!(choice.error, None);

            let opted = choose_backend(SessionType::X11, portal_version, true);
            assert_eq!(opted.backend, Backend::Uinput, "portal {portal_version:?}");
            assert_eq!(opted.error, None);
        }
    }

    #[test]
    fn wayland_with_portal_v2_uses_eis_exclusively() {
        // SPEC section 7 / ADR-0003: portal v2 gives ConnectToEIS, and once
        // EIS is connected input goes exclusively through EIS — the uinput
        // opt-in must not divert it even when set.
        for opted_in in [false, true] {
            let choice = choose_backend(SessionType::Wayland, Some(2), opted_in);
            assert_eq!(choice.backend, Backend::PortalEis, "opted_in={opted_in}");
            assert_eq!(choice.error, None);
        }
        assert_eq!(
            choose_backend(SessionType::Wayland, Some(3), false).backend,
            Backend::PortalEis,
            "newer portal versions keep EIS"
        );
    }

    #[test]
    fn wayland_without_portal_v2_needs_the_uinput_opt_in() {
        // The opt-in fallback engages only for compositors without portal
        // v2, and only with the user's explicit opt-in.
        for portal_version in [None, Some(1)] {
            let choice = choose_backend(SessionType::Wayland, portal_version, true);
            assert_eq!(choice.backend, Backend::Uinput, "portal {portal_version:?}");
            assert_eq!(choice.error, None);

            let choice = choose_backend(SessionType::Wayland, portal_version, false);
            assert_eq!(
                choice.backend,
                Backend::Unavailable,
                "portal {portal_version:?}"
            );
            let error = choice.error.expect("a clear tray error");
            assert!(error.contains("portal"), "names the portal: {error}");
            assert!(error.contains("KEMON_UINPUT"), "names the opt-in: {error}");
        }
    }

    #[test]
    fn unknown_session_is_never_guessed() {
        let choice = choose_backend(SessionType::Unknown, Some(2), true);
        assert_eq!(choice.backend, Backend::Unavailable);
        assert!(choice.error.is_some_and(|e| e.contains("session")));
    }

    #[test]
    fn wayland_detection_wins_over_display() {
        // GNOME/KDE Wayland sessions still export DISPLAY (XWayland); the
        // session is Wayland and XTest there would silently go nowhere.
        let env = |key: &str| match key {
            "WAYLAND_DISPLAY" => Some("wayland-1".into()),
            "DISPLAY" => Some(":0".into()),
            _ => None,
        };
        assert_eq!(detect_from_env(env), SessionType::Wayland);
    }

    #[test]
    fn xdg_session_type_decides_before_display() {
        let wayland = |key: &str| match key {
            "XDG_SESSION_TYPE" => Some("wayland".into()),
            "DISPLAY" => Some(":0".into()),
            _ => None,
        };
        assert_eq!(detect_from_env(wayland), SessionType::Wayland);

        let x11 = |key: &str| match key {
            "XDG_SESSION_TYPE" => Some("x11".into()),
            _ => None,
        };
        assert_eq!(detect_from_env(x11), SessionType::X11);
    }

    #[test]
    fn display_alone_means_x11_and_no_display_means_unknown() {
        let display = |key: &str| (key == "DISPLAY").then(|| ":0".to_string());
        assert_eq!(detect_from_env(display), SessionType::X11);

        let none = |_: &str| None::<String>;
        assert_eq!(detect_from_env(none), SessionType::Unknown);
    }

    #[test]
    fn kemon_session_override_wins_over_detection() {
        let forced_wayland = |key: &str| match key {
            "KEMON_SESSION" => Some("wayland".into()),
            "DISPLAY" => Some(":0".into()),
            _ => None,
        };
        assert_eq!(detect_from_env(forced_wayland), SessionType::Wayland);

        let forced_x11 = |key: &str| match key {
            "KEMON_SESSION" => Some("x11".into()),
            "WAYLAND_DISPLAY" => Some("wayland-1".into()),
            _ => None,
        };
        assert_eq!(detect_from_env(forced_x11), SessionType::X11);
    }

    #[test]
    fn denial_is_classified_from_the_portal_response_shapes() {
        assert_eq!(
            classify_eis_error("Portal request was cancelled"),
            EisFailure::Denied
        );
        assert_eq!(
            classify_eis_error("Request cancelled: user dismissed dialog"),
            EisFailure::Denied
        );
    }

    #[test]
    fn revocation_is_distinguished_from_cancellation() {
        assert_eq!(
            classify_eis_error("Permission was revoked by the user"),
            EisFailure::Revoked
        );
        assert_eq!(
            classify_eis_error("Session not allowed"),
            EisFailure::Revoked
        );
    }

    #[test]
    fn missing_portal_version_is_too_old_not_denied() {
        assert_eq!(
            classify_eis_error("This interface requires version 2, but 1 is available"),
            EisFailure::PortalTooOld
        );
        assert_eq!(
            classify_eis_error("IO: connection reset by peer"),
            EisFailure::Other
        );
        // A bare "version" substring must not be read as a version error.
        assert_eq!(
            classify_eis_error("Conversion of EI message failed"),
            EisFailure::Other
        );
    }

    #[test]
    fn denial_revocation_and_other_never_fall_back_to_uinput() {
        // ADR-0003: consent loss must never be bypassed by a silent switch
        // to uinput — only a too-old portal may engage the opt-in fallback.
        for failure in [EisFailure::Denied, EisFailure::Revoked, EisFailure::Other] {
            assert!(
                !failure.fallback_allowed(true),
                "{failure:?} must not fall back even when opted in"
            );
            let message = failure.tray_message();
            assert!(
                message.contains("uinput"),
                "the tray error states the no-fallback rule: {message}"
            );
        }
        assert!(EisFailure::PortalTooOld.fallback_allowed(true));
        assert!(!EisFailure::PortalTooOld.fallback_allowed(false));
    }

    #[test]
    fn restore_token_round_trips_through_the_data_dir() {
        let dir = std::env::temp_dir().join(format!(
            "kemon-eis-token-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        assert_eq!(load_token(&dir), None, "no token before consent");
        save_token(&dir, "token-123");
        assert_eq!(load_token(&dir).as_deref(), Some("token-123"));
        // A fresh token replaces the consumed single-use one on reconnect.
        save_token(&dir, "token-456");
        assert_eq!(load_token(&dir).as_deref(), Some("token-456"));
        clear_token(&dir);
        assert_eq!(load_token(&dir), None);
    }

    #[test]
    fn empty_token_file_loads_as_no_token() {
        let dir = std::env::temp_dir().join(format!(
            "kemon-eis-token-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        save_token(&dir, "  \n");
        assert_eq!(load_token(&dir), None);
    }
}
