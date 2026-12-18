//! FR-03 per-device self-signed certificate for the PC side of the TLS 1.3
//! control channel. The certificate is persisted so its fingerprint — and
//! therefore every Paired Device bound to it — survives agent restarts.

use crate::pairing::fingerprint;
use rcgen::{CertificateParams, KeyPair};
use std::fs;
use std::path::{Path, PathBuf};

const CERT_FILE: &str = "kemon-cert.pem";
const KEY_FILE: &str = "kemon-key.pem";

#[derive(Debug)]
pub enum CertError {
    Io(std::io::Error),
    Rcgen(rcgen::Error),
}

impl From<std::io::Error> for CertError {
    fn from(value: std::io::Error) -> Self {
        Self::Io(value)
    }
}
impl From<rcgen::Error> for CertError {
    fn from(value: rcgen::Error) -> Self {
        Self::Rcgen(value)
    }
}

/// A persisted self-signed identity. The fingerprint is the Device Identity
/// material the Phone sees during Pairing (bound from the PC side).
#[derive(Debug, Clone)]
pub struct Identity {
    cert_pem: String,
    key_pem: String,
    cert_der: Vec<u8>,
    key_der: Vec<u8>,
    fingerprint: [u8; 32],
}

impl Identity {
    /// Read the identity from `dir`, generating and persisting a fresh P-256
    /// self-signed pair on first run.
    pub fn load_or_create(dir: &Path) -> Result<Self, CertError> {
        fs::create_dir_all(dir)?;
        let cert_path: PathBuf = dir.join(CERT_FILE);
        let key_path: PathBuf = dir.join(KEY_FILE);

        let (cert_pem, key_pem) = match (
            fs::read_to_string(&cert_path),
            fs::read_to_string(&key_path),
        ) {
            (Ok(cert), Ok(key)) if !cert.is_empty() && !key.is_empty() => (cert, key),
            _ => {
                let key_pair = KeyPair::generate()?;
                let params = CertificateParams::default();
                let cert = params.self_signed(&key_pair)?;
                let cert_pem = cert.pem();
                let key_pem = key_pair.serialize_pem();
                fs::write(&cert_path, &cert_pem)?;
                fs::write(&key_path, &key_pem)?;
                (cert_pem, key_pem)
            }
        };

        // Re-derive DER from the persisted PEM so the in-memory identity always
        // matches what the TLS stack will present.
        let cert_der = pem_to_der(&cert_pem, "CERTIFICATE")?;
        let key_der = pem_to_der(&key_pem, "PRIVATE KEY")?;
        Ok(Self {
            cert_pem,
            key_pem,
            fingerprint: fingerprint(&cert_der),
            cert_der,
            key_der,
        })
    }

    pub fn cert_pem(&self) -> &str {
        &self.cert_pem
    }
    pub fn key_pem(&self) -> &str {
        &self.key_pem
    }
    pub fn cert_der(&self) -> &[u8] {
        &self.cert_der
    }
    pub fn key_der(&self) -> &[u8] {
        &self.key_der
    }
    pub fn fingerprint(&self) -> [u8; 32] {
        self.fingerprint
    }
}

/// Minimal PEM decoder for our own files; avoids an extra dependency.
fn pem_to_der(pem: &str, label: &str) -> Result<Vec<u8>, CertError> {
    let begin = format!("-----BEGIN {label}-----");
    let end = format!("-----END {label}-----");
    let body = pem
        .split_once(&begin)
        .and_then(|(_, rest)| rest.split_once(&end))
        .map(|(body, _)| body)
        .ok_or_else(|| {
            CertError::Io(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                format!("missing {label} in PEM"),
            ))
        })?;

    use base64::Engine as _;
    base64::engine::general_purpose::STANDARD
        .decode(
            body.bytes()
                .filter(|b| !b.is_ascii_whitespace())
                .collect::<Vec<_>>(),
        )
        .map_err(|error| {
            CertError::Io(std::io::Error::new(std::io::ErrorKind::InvalidData, error))
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_is_stable_across_reloads() {
        let dir = std::env::temp_dir().join(format!("kemon-cert-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);

        let first = Identity::load_or_create(&dir).expect("create identity");
        let second = Identity::load_or_create(&dir).expect("reload identity");
        assert_eq!(first.fingerprint(), second.fingerprint());
        assert_eq!(first.cert_der(), second.cert_der());
        assert_eq!(first.key_der(), second.key_der());
        assert!(!first.cert_der().is_empty());
        assert!(!first.key_der().is_empty());

        fs::remove_dir_all(&dir).ok();
    }
}
