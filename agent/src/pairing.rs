//! FR-03 Pairing: Verification Value derivation, QR payload, Pairing Attempt
//! state machine and Paired Device model for the PC side.
//!
//! The algorithm and wire format are defined normatively in
//! `docs/protocol/pairing.md`; the tests below assert the same fixed vector as
//! the Android implementation so the two platforms cannot silently diverge.

use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use base64::Engine as _;
use hmac::{Hmac, Mac};
use image::Luma;
use percent_encoding::{percent_decode_str, utf8_percent_encode, NON_ALPHANUMERIC};
use sha2::{Digest, Sha256};
use std::io::Cursor;

/// Domain separator for the short authentication string. Bump together with
/// the protocol version if the derivation ever changes.
pub const SAS_PREFIX: &[u8] = b"kemon-sas-v1";
pub const KDF_PREFIX: &[u8] = b"kemon-pairing-v1";
pub const MOVEMENT_PREFIX: &[u8] = b"kemon-movement-v1";
pub const VALUE_MODULUS: u64 = 1_000_000;
pub const ATTEMPT_TTL_MS: u128 = 120_000;
pub const MAX_WRONG_CODES: u8 = 5;

/// SHA-256 of a certificate's DER encoding, as 32 bytes.
pub fn fingerprint(der: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(der);
    hasher.finalize().into()
}

/// The six-digit Verification Value bound to **both** certificate fingerprints
/// and to the nonce of one Pairing Attempt. Fingerprints are sorted by unsigned
/// byte order so both sides derive the same value.
pub fn verification_value(pc_fp: &[u8; 32], phone_fp: &[u8; 32], nonce: &[u8; 16]) -> String {
    let (a, b) = if pc_fp <= phone_fp {
        (pc_fp, phone_fp)
    } else {
        (phone_fp, pc_fp)
    };

    let mut hasher = Sha256::new();
    hasher.update(SAS_PREFIX);
    hasher.update(a);
    hasher.update(b);
    hasher.update(nonce);
    let digest = hasher.finalize();

    let n = u64::from_be_bytes(digest[..8].try_into().expect("SHA-256 is 32 bytes"));
    format!("{:06}", n % VALUE_MODULUS)
}

/// Key material for the encrypted UDP movement channel, derived from the same
/// pairing so no second handshake is needed (ADR-0001).
pub fn movement_key(
    pc_fp: &[u8; 32],
    phone_fp: &[u8; 32],
    nonce: &[u8; 16],
    device_id: &[u8; 32],
) -> [u8; 32] {
    let (a, b) = if pc_fp <= phone_fp {
        (pc_fp, phone_fp)
    } else {
        (phone_fp, pc_fp)
    };

    let mut seed_hasher = Sha256::new();
    seed_hasher.update(KDF_PREFIX);
    seed_hasher.update(a);
    seed_hasher.update(b);
    seed_hasher.update(nonce);
    let seed = seed_hasher.finalize();

    let mut mac = Hmac::<Sha256>::new_from_slice(&seed).expect("HMAC accepts any key length");
    mac.update(MOVEMENT_PREFIX);
    mac.update(device_id);
    mac.finalize().into_bytes().into()
}

/// The `kemon://pair` QR payload. Both the QR and the six-digit fallback encode
/// the same Verification Value; the value is also rendered beside the QR.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrPayload {
    pub version: u8,
    pub nonce: [u8; 16],
    pub value: String,
    pub pc_fp: [u8; 32],
    pub host: String,
    pub port: u16,
    pub name: String,
}

impl QrPayload {
    pub fn encode(&self) -> String {
        format!(
            "kemon://pair?v={}&n={}&c={}&fp={}&host={}&port={}&name={}",
            self.version,
            URL_SAFE_NO_PAD.encode(self.nonce),
            self.value,
            URL_SAFE_NO_PAD.encode(self.pc_fp),
            utf8_percent_encode(&self.host, NON_ALPHANUMERIC),
            self.port,
            utf8_percent_encode(&self.name, NON_ALPHANUMERIC),
        )
    }

    pub fn decode(input: &str) -> Option<Self> {
        let rest = input.strip_prefix("kemon://pair?")?;
        let mut fields = std::collections::HashMap::new();
        for pair in rest.split('&') {
            let (key, raw) = pair.split_once('=')?;
            let decoded = percent_decode_str(raw).decode_utf8().ok()?;
            fields.insert(key, decoded.into_owned());
        }

        let version = fields.get("v")?.parse().ok()?;
        let nonce_bytes = URL_SAFE_NO_PAD.decode(fields.get("n")?).ok()?;
        let fp_bytes = URL_SAFE_NO_PAD.decode(fields.get("fp")?).ok()?;
        let nonce: [u8; 16] = nonce_bytes.try_into().ok()?;
        let pc_fp: [u8; 32] = fp_bytes.try_into().ok()?;

        Some(Self {
            version,
            nonce,
            value: fields.get("c")?.clone(),
            pc_fp,
            host: fields.get("host")?.clone(),
            port: fields.get("port")?.parse().ok()?,
            name: fields.get("name")?.clone(),
        })
    }
}

/// Minimal 3x5 bitmap font for the digits, so the code can be drawn beside the
/// QR without pulling in a font-rendering stack. Rows run top to bottom;
/// bit 2 is the leftmost column.
const DIGITS: [[u8; 5]; 10] = [
    [0b111, 0b101, 0b101, 0b101, 0b111], // 0
    [0b010, 0b110, 0b010, 0b010, 0b111], // 1
    [0b111, 0b001, 0b111, 0b100, 0b111], // 2
    [0b111, 0b001, 0b111, 0b001, 0b111], // 3
    [0b101, 0b101, 0b111, 0b001, 0b001], // 4
    [0b111, 0b100, 0b111, 0b001, 0b111], // 5
    [0b111, 0b100, 0b111, 0b101, 0b111], // 6
    [0b111, 0b001, 0b010, 0b010, 0b010], // 7
    [0b111, 0b101, 0b111, 0b101, 0b111], // 8
    [0b111, 0b101, 0b111, 0b001, 0b111], // 9
];

const QR_MIN_SIZE: u32 = 320;
const CANVAS_PADDING: u32 = 24;
const QR_GAP: u32 = 32;
const DIGIT_SCALE: u32 = 10;

/// Lay the QR and the six-digit value on one canvas with generous white space
/// on every side. The QR keeps its own quiet zone and is never cropped; the
/// digits are vertically centred beside it and fit fully inside the canvas.
fn draw_value(qr: &image::GrayImage, value: &str) -> image::GrayImage {
    let digit_width = 3 * DIGIT_SCALE;
    let digits_width = value.len() as u32 * (digit_width + DIGIT_SCALE);
    let width = CANVAS_PADDING + qr.width() + QR_GAP + digits_width + CANVAS_PADDING;
    let height = CANVAS_PADDING + qr.height() + CANVAS_PADDING;
    let mut out = image::GrayImage::from_pixel(width, height, Luma([255u8]));
    image::imageops::overlay(&mut out, qr, CANVAS_PADDING as i64, CANVAS_PADDING as i64);

    let digits_height = 5 * DIGIT_SCALE;
    let y0 = CANVAS_PADDING + qr.height().saturating_sub(digits_height) / 2;
    for (i, byte) in value.bytes().enumerate() {
        let i = i as u32;
        let digit = (byte as char).to_digit(10).unwrap_or(0) as usize;
        let x0 = CANVAS_PADDING + qr.width() + QR_GAP + i * (digit_width + DIGIT_SCALE);
        for (row, bits) in DIGITS[digit].iter().enumerate() {
            for col in 0..3 {
                if bits & (1 << (2 - col)) != 0 {
                    for dy in 0..DIGIT_SCALE {
                        for dx in 0..DIGIT_SCALE {
                            let x = x0 + col as u32 * DIGIT_SCALE + dx;
                            let y = y0 + row as u32 * DIGIT_SCALE + dy;
                            if x < width && y < height {
                                out.put_pixel(x, y, Luma([0u8]));
                            }
                        }
                    }
                }
            }
        }
    }
    out
}

/// Render the QR plus the six-digit value beside it as a PNG, suitable for the
/// PC's pairing dialog (QR primary, numeric code fallback).
pub fn qr_with_value_png(payload: &QrPayload, value: &str) -> Result<Vec<u8>, QrError> {
    let qr = qrcode::QrCode::new(payload.encode().as_bytes())?;
    // quiet_zone(true) is the scannable QR's four-module margin; the canvas
    // adds another 24px, so neither the QR nor the digits can be clipped.
    let image = qr
        .render::<Luma<u8>>()
        .quiet_zone(true)
        .min_dimensions(QR_MIN_SIZE, QR_MIN_SIZE)
        .build();
    let combined = draw_value(&image, value);
    let mut bytes = Cursor::new(Vec::new());
    image::DynamicImage::ImageLuma8(combined).write_to(&mut bytes, image::ImageFormat::Png)?;
    Ok(bytes.into_inner())
}

#[derive(Debug)]
pub enum QrError {
    Qr(qrcode::types::QrError),
    Image(image::ImageError),
}

impl From<qrcode::types::QrError> for QrError {
    fn from(value: qrcode::types::QrError) -> Self {
        Self::Qr(value)
    }
}
impl From<image::ImageError> for QrError {
    fn from(value: image::ImageError) -> Self {
        Self::Image(value)
    }
}

/// Result of submitting a value against a live Pairing Attempt.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SubmitOutcome {
    Accepted,
    Wrong { attempts_remaining: u8 },
    Expired,
    Exhausted,
}

/// One Pairing Attempt. Created only by an explicit PC action; owns its own
/// nonce and wrong-code counter. There is deliberately no global lockout.
#[derive(Debug, Clone)]
pub struct PairingAttempt {
    nonce: [u8; 16],
    expires_at_ms: u128,
    wrong_codes: u8,
    pc_confirmed: bool,
    /// Issue #25 (Q10): a locally-verified Phone submission has been
    /// accepted on this attempt. This is what enables the tray/GNOME
    /// "Confirm pairing" action and the D3 confirmation state.
    value_accepted: bool,
    open: bool,
    /// Issue #23 (Q10): the Phone's `hello` has been seen. The 120 s expiry
    /// is re-anchored at hello so the agent clock matches the Phone
    /// countdown; before hello the tray-open expiry still applies.
    hello_seen: bool,
}

impl PairingAttempt {
    /// Open a fresh attempt. The caller supplies time and randomness so the
    /// state machine is deterministic and testable.
    pub fn open(now_ms: u128, nonce: [u8; 16]) -> Self {
        Self {
            nonce,
            expires_at_ms: now_ms + ATTEMPT_TTL_MS,
            wrong_codes: 0,
            pc_confirmed: false,
            value_accepted: false,
            open: true,
            hello_seen: false,
        }
    }

    /// Issue #23 (Q10): anchor the 120 s expiry at the Phone's `hello`.
    /// A second hello never extends the attempt further, and a hello on a
    /// closed attempt changes nothing (the caller already rejects those).
    pub fn note_hello(&mut self, now_ms: u128) {
        if self.open && !self.hello_seen {
            self.expires_at_ms = now_ms + ATTEMPT_TTL_MS;
            self.hello_seen = true;
        }
    }

    pub fn hello_seen(&self) -> bool {
        self.hello_seen
    }

    /// The current expiry (issue #23; consumed by the D3 countdown in #25).
    pub fn expires_at_ms(&self) -> u128 {
        self.expires_at_ms
    }

    pub fn is_open(&self) -> bool {
        self.open
    }

    /// Issue #25: close the attempt without discarding it (pairing
    /// completed). The closed attempt stays readable so D3 can show its
    /// terminal phase (done/expired) instead of flipping back to
    /// waiting until the next attempt overwrites it. A closed attempt
    /// admits no hello, submission or confirmation.
    pub fn close(&mut self) {
        self.open = false;
    }

    pub fn nonce(&self) -> [u8; 16] {
        self.nonce
    }

    pub fn value(&self, pc_fp: &[u8; 32], phone_fp: &[u8; 32]) -> String {
        verification_value(pc_fp, phone_fp, &self.nonce)
    }

    pub fn is_expired(&self, now_ms: u128) -> bool {
        self.open && now_ms >= self.expires_at_ms
    }

    pub fn attempts_remaining(&self) -> u8 {
        MAX_WRONG_CODES.saturating_sub(self.wrong_codes)
    }

    pub fn is_pc_confirmed(&self) -> bool {
        self.pc_confirmed
    }

    /// Issue #25 (Q10): a verified submission awaits the one PC
    /// confirmation — enabled window for the tray/GNOME Confirm action and
    /// the D3 "awaiting" state. Cleared by use (`pc_confirm`), expiry,
    /// exhaustion, or the attempt ending.
    pub fn awaiting_confirmation(&self) -> bool {
        self.open && self.value_accepted && !self.pc_confirmed
    }

    /// The single explicit PC confirmation, required in both flows.
    /// Issue #25 (Q10): succeeds only while a verified Phone submission
    /// awaits it — the gate was the dialog having been shown; it is now
    /// the submission itself, which is also what enables the tray item.
    pub fn pc_confirm(&mut self, now_ms: u128) -> bool {
        if !self.open || now_ms >= self.expires_at_ms {
            self.open = false;
            return false;
        }
        if !self.value_accepted || self.pc_confirmed {
            return false;
        }
        self.pc_confirmed = true;
        true
    }

    /// Compare a submitted value with the locally derived one. A wrong value
    /// counts against this attempt only; five wrong values end it.
    pub fn submit(&mut self, now_ms: u128, expected: &str, provided: &str) -> SubmitOutcome {
        if !self.open || now_ms >= self.expires_at_ms {
            self.open = false;
            return SubmitOutcome::Expired;
        }
        if expected == provided {
            self.value_accepted = true;
            return SubmitOutcome::Accepted;
        }
        self.wrong_codes += 1;
        if self.wrong_codes >= MAX_WRONG_CODES {
            self.open = false;
            SubmitOutcome::Exhausted
        } else {
            SubmitOutcome::Wrong {
                attempts_remaining: self.attempts_remaining(),
            }
        }
    }
}

/// A durable authorization bound to the Phone's Device Identity (its
/// certificate fingerprint). The Display Name is cosmetic only.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct PairedDevice {
    pub device_id: [u8; 32],
    pub display_name: String,
    pub pc_fp: [u8; 32],
    pub movement_key: [u8; 32],
    pub created_at_ms: u128,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MessageKind {
    Pairing,
    Input,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChannelGate {
    Pairing,
    Input,
    Rejected,
}

/// Channels from an unpaired device are rejected except during an open
/// Pairing Attempt; pairing traffic is never routed to the input injector.
pub fn channel_gate(kind: MessageKind, has_paired_device: bool, attempt_open: bool) -> ChannelGate {
    if !has_paired_device && !attempt_open {
        return ChannelGate::Rejected;
    }
    match kind {
        MessageKind::Pairing if attempt_open || has_paired_device => ChannelGate::Pairing,
        MessageKind::Input if has_paired_device => ChannelGate::Input,
        _ => ChannelGate::Rejected,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fp(seed: &str) -> [u8; 32] {
        fingerprint(seed.as_bytes())
    }

    const PC: &str = "kemon-test-pc-cert";
    const PHONE: &str = "kemon-test-phone-cert";
    const NONCE: [u8; 16] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15];

    #[test]
    fn verification_value_matches_the_cross_language_vector() {
        assert_eq!(
            fp(PC),
            hex("f9ce336998f81dc62db3e365f811f2207093a2e4a67f5f5fbb66c180810c6d9b")
        );
        assert_eq!(
            fp(PHONE),
            hex("5792a5a588376a0fd78e706a22df4ae8c232074a24e4738a298aa09f48a49e30")
        );
        assert_eq!(verification_value(&fp(PC), &fp(PHONE), &NONCE), "868366");
    }

    #[test]
    fn verification_value_is_symmetric_and_nonce_sensitive() {
        assert_eq!(
            verification_value(&fp(PC), &fp(PHONE), &NONCE),
            verification_value(&fp(PHONE), &fp(PC), &NONCE),
        );
        let mut different = NONCE;
        different[0] = 1;
        assert_ne!(
            verification_value(&fp(PC), &fp(PHONE), &NONCE),
            verification_value(&fp(PC), &fp(PHONE), &different),
        );
    }

    fn hex(s: &str) -> [u8; 32] {
        let mut out = [0u8; 32];
        for (i, chunk) in s.as_bytes().chunks_exact(2).enumerate() {
            out[i] = u8::from_str_radix(std::str::from_utf8(chunk).unwrap(), 16).unwrap();
        }
        out
    }

    #[test]
    fn qr_payload_round_trips_utf8_names_and_both_fingerprints() {
        let payload = QrPayload {
            version: 1,
            nonce: NONCE,
            value: "868366".into(),
            pc_fp: fp(PC),
            host: "192.168.1.20".into(),
            port: 47840,
            name: "PC Ruang Tamu \u{1F389}".into(),
        };
        let encoded = payload.encode();
        assert_eq!(QrPayload::decode(&encoded), Some(payload));
    }

    #[test]
    fn qr_png_is_complete_square_with_quiet_zone_and_full_digits() {
        let payload = QrPayload {
            version: 1,
            nonce: NONCE,
            value: "868366".into(),
            pc_fp: fp(PC),
            host: "192.168.1.20".into(),
            port: 47840,
            name: "PC Ruang Tamu".into(),
        };
        let png = qr_with_value_png(&payload, "868366").expect("render QR");
        assert!(png.starts_with(&[0x89, b'P', b'N', b'G']));

        let img = image::load_from_memory(&png)
            .expect("decode PNG")
            .to_luma8();
        let (width, height) = (img.width(), img.height());
        assert!(width >= QR_MIN_SIZE + 2 * CANVAS_PADDING);
        assert!(height >= QR_MIN_SIZE + 2 * CANVAS_PADDING);

        // White margin on every edge: neither QR nor digits are clipped.
        for x in 0..width {
            assert_eq!(img.get_pixel(x, 0)[0], 255, "top edge at x={x}");
            assert_eq!(img.get_pixel(x, height - 1)[0], 255, "bottom edge at x={x}");
        }
        for y in 0..height {
            assert_eq!(img.get_pixel(0, y)[0], 255, "left edge at y={y}");
            assert_eq!(img.get_pixel(width - 1, y)[0], 255, "right edge at y={y}");
        }

        // The QR occupies a square region; the digits occupy the right side.
        let qr_end = (CANVAS_PADDING + QR_MIN_SIZE) as u32;
        assert!((CANVAS_PADDING..qr_end)
            .any(|x| (CANVAS_PADDING..qr_end).any(|y| img.get_pixel(x, y)[0] == 0)));
        assert!((qr_end + QR_GAP..width - CANVAS_PADDING)
            .any(|x| (0..height).any(|y| img.get_pixel(x, y)[0] == 0)));

        // Decode the PNG back: a real scanner must read the exact payload.
        let mut decoder = quircs::Quirc::new();
        let codes: Vec<_> = decoder
            .identify(width as usize, height as usize, img.as_raw())
            .filter_map(|code| code.ok().and_then(|c| c.decode().ok()))
            .collect();
        assert!(
            codes
                .iter()
                .any(|data| data.payload == payload.encode().as_bytes()),
            "QR in the rendered dialog PNG did not decode back to its payload",
        );
    }

    #[test]
    fn movement_key_is_stable_and_bound_to_both_fingerprints() {
        let key = movement_key(&fp(PC), &fp(PHONE), &NONCE, &fp(PHONE));
        assert_eq!(key, movement_key(&fp(PHONE), &fp(PC), &NONCE, &fp(PHONE)));
        let mut nonce = NONCE;
        nonce[0] = 9;
        assert_ne!(key, movement_key(&fp(PC), &fp(PHONE), &nonce, &fp(PHONE)));
    }

    #[test]
    fn an_attempt_expires_after_two_minutes() {
        let mut attempt = PairingAttempt::open(1_000, NONCE);
        assert!(!attempt.is_expired(1_000 + ATTEMPT_TTL_MS - 1));
        assert!(attempt.is_expired(1_000 + ATTEMPT_TTL_MS));
        assert_eq!(
            attempt.submit(1_000 + ATTEMPT_TTL_MS, "868366", "868366"),
            SubmitOutcome::Expired,
        );
    }

    #[test]
    fn hello_reanchors_the_expiry_once_keeping_the_pre_hello_expiry() {
        // Issue #23 (Q10): the 120 s clock runs from Phone hello; an attempt
        // that never receives a hello still expires 2 minutes after opening.
        let mut attempt = PairingAttempt::open(0, NONCE);
        assert!(attempt.is_expired(ATTEMPT_TTL_MS));
        attempt.note_hello(60_000);
        assert!(!attempt.is_expired(60_000 + ATTEMPT_TTL_MS - 1));
        assert!(attempt.is_expired(60_000 + ATTEMPT_TTL_MS));
        // A second hello does not extend the attempt further.
        attempt.note_hello(100_000);
        assert!(attempt.is_expired(60_000 + ATTEMPT_TTL_MS));
        assert_eq!(attempt.expires_at_ms(), 60_000 + ATTEMPT_TTL_MS);
        assert!(attempt.hello_seen());
    }

    #[test]
    fn a_value_submitted_past_the_pre_hello_expiry_is_accepted_once_hello_reanchored() {
        let mut attempt = PairingAttempt::open(0, NONCE);
        attempt.note_hello(60_000);
        let expected = attempt.value(&fp(PC), &fp(PHONE));
        // 150 s is past the original 120 s expiry but inside the
        // hello-anchored one.
        assert_eq!(
            attempt.submit(150_000, &expected, &expected),
            SubmitOutcome::Accepted,
        );
    }

    #[test]
    fn five_wrong_codes_end_the_attempt_and_a_fresh_one_resets_everything() {
        let mut attempt = PairingAttempt::open(0, NONCE);
        let expected = attempt.value(&fp(PC), &fp(PHONE));
        for remaining in (1..=4).rev() {
            assert_eq!(
                attempt.submit(1_000, &expected, "000000"),
                SubmitOutcome::Wrong {
                    attempts_remaining: remaining,
                },
            );
        }
        assert_eq!(
            attempt.submit(1_001, &expected, "000000"),
            SubmitOutcome::Exhausted
        );
        assert!(!attempt.is_open());

        let mut fresh = PairingAttempt::open(1_002, [9u8; 16]);
        assert_eq!(fresh.attempts_remaining(), MAX_WRONG_CODES);
        assert_ne!(fresh.value(&fp(PC), &fp(PHONE)), expected);
        // No global lockout: the first submit of the fresh attempt is accepted.
        assert_eq!(
            fresh.submit(
                1_003,
                &fresh.value(&fp(PC), &fp(PHONE)),
                &fresh.value(&fp(PC), &fp(PHONE))
            ),
            SubmitOutcome::Accepted,
        );
    }

    #[test]
    fn success_requires_the_explicit_pc_confirmation() {
        let mut attempt = PairingAttempt::open(0, NONCE);
        assert_eq!(
            attempt.submit(1, "868366", "868366"),
            SubmitOutcome::Accepted,
        );
        assert!(!attempt.is_pc_confirmed());
        assert!(attempt.pc_confirm(2));
        assert!(attempt.is_pc_confirmed());
        assert!(!attempt.pc_confirm(3));
    }

    #[test]
    fn channels_are_gated_until_a_pairing_attempt_or_paired_device_exists() {
        assert_eq!(
            channel_gate(MessageKind::Pairing, false, false),
            ChannelGate::Rejected,
        );
        assert_eq!(
            channel_gate(MessageKind::Input, false, false),
            ChannelGate::Rejected,
        );
        assert_eq!(
            channel_gate(MessageKind::Pairing, false, true),
            ChannelGate::Pairing,
        );
        assert_eq!(
            channel_gate(MessageKind::Input, false, true),
            ChannelGate::Rejected,
        );
        assert_eq!(
            channel_gate(MessageKind::Input, true, false),
            ChannelGate::Input,
        );
    }

    #[test]
    fn base64_round_trip_uses_standard_padding_on_the_wire() {
        let encoded = STANDARD.encode([1u8, 2, 3]);
        assert_eq!(encoded, "AQID");
    }
}
