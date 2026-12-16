//! Consent-failure classification for the Wayland EIS spike.
//!
//! The portal is the only sanctioned injection path on Wayland. A denied or
//! revoked consent must therefore produce a visible error and must never be
//! translated into a `uinput` fallback (SPEC.md section 7, ADR-0003).
//!
//! This module is deliberately free of Linux-only dependencies so the decision
//! can be unit-tested on the Windows PC used to author the spike. `linux.rs`
//! maps concrete ashpd errors into a message before calling [`classify`].

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FailureKind {
    /// The user cancelled or denied the portal consent dialog.
    Denied,
    /// Consent was revoked after it had been granted (session closed, EIS gone).
    Revoked,
    /// The portal interface is too old for the requested operation.
    PortalTooOld,
    /// Anything else: transport, parsing, unknown portal behaviour.
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FailureOutcome {
    pub kind: FailureKind,
    pub message: &'static str,
    /// `true` only for a portal-version failure: ADR-0003 keeps `uinput` as an
    /// explicit, documented opt-in fallback for PCs without portal v2. It is
    /// `false` for denial or revocation, where any fallback would bypass the
    /// user's consent decision.
    pub fallback_allowed: bool,
}

/// Map a portal error description onto the consent-relevant failure classes.
pub fn classify(message: &str) -> FailureKind {
    let lower = message.to_ascii_lowercase();
    if lower.contains("cancel") || lower.contains("denied") || lower.contains("dismiss") {
        FailureKind::Denied
    } else if lower.contains("revok") || lower.contains("not allowed") {
        FailureKind::Revoked
    } else if lower.contains("requires version") {
        FailureKind::PortalTooOld
    } else {
        FailureKind::Other
    }
}

/// Turn a failure class into the operator-facing outcome.
pub fn outcome(kind: FailureKind) -> FailureOutcome {
    let (message, fallback_allowed) = match kind {
        FailureKind::Denied => (
            "ERROR: RemoteDesktop consent was denied or cancelled; no input was injected. Will NOT fall back to uinput.",
            false,
        ),
        FailureKind::Revoked => (
            "ERROR: RemoteDesktop consent was revoked (session closed or EIS disconnected); input injection stopped. Will NOT fall back to uinput.",
            false,
        ),
        FailureKind::PortalTooOld => (
            "ERROR: RemoteDesktop portal does not support the required version. ConnectToEIS and persist_mode/restore_token both require v2. uinput is an opt-in fallback only, never automatic (ADR-0003).",
            true,
        ),
        FailureKind::Other => (
            "ERROR: Wayland EIS spike failed; see the detail below. Will NOT fall back to uinput.",
            false,
        ),
    };
    FailureOutcome {
        kind,
        message,
        fallback_allowed,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn denial_is_recognised_from_both_portal_response_shapes() {
        // ashpd::Error::Response(Cancelled) displays "Portal request was cancelled".
        assert_eq!(
            classify("Portal request was cancelled"),
            FailureKind::Denied
        );
        // ashpd::PortalError::Cancelled displays "Request cancelled: ...".
        assert_eq!(
            classify("Request cancelled: user dismissed dialog"),
            FailureKind::Denied
        );
    }

    #[test]
    fn missing_connect_to_eis_version_is_reported_as_too_old() {
        assert_eq!(
            classify("This interface requires version 2, but 1 is available"),
            FailureKind::PortalTooOld
        );
    }

    #[test]
    fn revocation_is_distinguished_from_cancellation() {
        assert_eq!(
            classify("Permission was revoked by the user"),
            FailureKind::Revoked
        );
    }

    #[test]
    fn unrelated_errors_are_not_misreported_as_denial_or_version() {
        assert_eq!(classify("IO: connection reset by peer"), FailureKind::Other);
        // A bare "version" substring must not be read as a portal-version error.
        assert_eq!(
            classify("Conversion of EI message failed"),
            FailureKind::Other
        );
    }

    #[test]
    fn denial_and_revocation_are_visible_errors_with_no_uinput_fallback() {
        for kind in [FailureKind::Denied, FailureKind::Revoked] {
            let result = outcome(kind);
            assert_eq!(result.kind, kind);
            assert!(result.message.starts_with("ERROR:"), "must be visible");
            assert!(
                result.message.contains("uinput"),
                "must state the no-fallback rule explicitly"
            );
            assert!(
                !result.fallback_allowed,
                "ADR-0003 forbids silently falling back to uinput on consent loss"
            );
        }
    }

    #[test]
    fn revocation_message_names_revocation() {
        let result = outcome(FailureKind::Revoked);
        assert!(
            result.message.contains("revoked"),
            "operator must see that consent was revoked"
        );
    }

    #[test]
    fn only_portal_version_failure_admits_an_opt_in_fallback() {
        assert!(outcome(FailureKind::PortalTooOld).fallback_allowed);
        assert!(!outcome(FailureKind::Other).fallback_allowed);
    }
}
