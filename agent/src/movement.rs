//! FR-05 movement channel: the encrypted UDP receiver for cursor and scroll
//! deltas, as defined in `docs/protocol/pairing.md` ("Movement channel").
//!
//! The wire format and discard rules are normative there. This module keeps
//! three pure pieces — the packet codec, the AES-256-GCM encryption, and the
//! acceptance rules driven by the live Session — plus the UDP server thread
//! that feeds datagrams into [`crate::control::Shared::accept_movement`].
//!
//! The movement key comes from Pairing (ADR-0001): one key per Paired Device,
//! derived from the same fingerprints and nonce as the Verification Value, so
//! the UDP channel needs no second handshake.

use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::rand::{SecureRandom, SystemRandom};

use crate::injector::InputEvent;
use crate::pairing::PairedDevice;

/// Fresh random bytes for the 12-byte AES-GCM nonce.
pub fn random_nonce() -> [u8; NONCE_LEN] {
    let mut nonce = [0u8; NONCE_LEN];
    SystemRandom::new()
        .fill(&mut nonce)
        .expect("system randomness is available");
    nonce
}

/// A fresh 63-bit movement epoch, small enough to travel as a JSON number
/// through Kotlin's signed `Long` without ever going negative.
pub fn random_epoch() -> u64 {
    let mut bytes = [0u8; 8];
    SystemRandom::new()
        .fill(&mut bytes)
        .expect("system randomness is available");
    u64::from_le_bytes(bytes) & !(1 << 63)
}

pub const NONCE_LEN: usize = 12;
pub const PLAINTEXT_LEN: usize = 28;
pub const TAG_LEN: usize = 16;
pub const DATAGRAM_LEN: usize = NONCE_LEN + PLAINTEXT_LEN + TAG_LEN;

/// One movement datagram's plaintext. `dx`/`dy` are pixels since the
/// previous datagram; `scroll` is wheel units (120 per notch).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Packet {
    pub epoch: u64,
    pub seq: u64,
    pub dx: i32,
    pub dy: i32,
    pub scroll: i32,
}

impl Packet {
    pub fn encode(self) -> [u8; PLAINTEXT_LEN] {
        let mut bytes = [0u8; PLAINTEXT_LEN];
        bytes[..8].copy_from_slice(&self.epoch.to_le_bytes());
        bytes[8..16].copy_from_slice(&self.seq.to_le_bytes());
        bytes[16..20].copy_from_slice(&self.dx.to_le_bytes());
        bytes[20..24].copy_from_slice(&self.dy.to_le_bytes());
        bytes[24..28].copy_from_slice(&self.scroll.to_le_bytes());
        bytes
    }

    pub fn decode(bytes: &[u8]) -> Option<Self> {
        if bytes.len() != PLAINTEXT_LEN {
            return None;
        }
        Some(Self {
            epoch: u64::from_le_bytes(bytes[..8].try_into().ok()?),
            seq: u64::from_le_bytes(bytes[8..16].try_into().ok()?),
            dx: i32::from_le_bytes(bytes[16..20].try_into().ok()?),
            dy: i32::from_le_bytes(bytes[20..24].try_into().ok()?),
            scroll: i32::from_le_bytes(bytes[24..28].try_into().ok()?),
        })
    }
}

fn less_safe_key(key: &[u8; 32]) -> Option<LessSafeKey> {
    UnboundKey::new(&AES_256_GCM, key).ok().map(LessSafeKey::new)
}

/// `nonce || AES-256-GCM(key, nonce, plaintext)` — the datagram on the wire.
/// The nonce is cleartext; the ciphertext is the 28-byte plaintext sealed
/// with the key, followed by the 16-byte GCM tag.
pub fn encrypt(key: &[u8; 32], packet: Packet, nonce: &[u8; NONCE_LEN]) -> Vec<u8> {
    let aead = less_safe_key(key).expect("AES-256 accepts any 32-byte key");
    let ring_nonce = Nonce::assume_unique_for_key(*nonce);
    let mut sealed = packet.encode().to_vec();
    aead
        .seal_in_place_append_tag(ring_nonce, Aad::empty(), &mut sealed)
        .expect("sealing always succeeds with a valid key and unique nonce");

    let mut datagram = Vec::with_capacity(DATAGRAM_LEN);
    datagram.extend_from_slice(nonce);
    datagram.extend_from_slice(&sealed);
    datagram
}

/// Decrypt a datagram with one Paired Device's movement key. `None` means
/// this key is not the sender's (the unpaired gate: a datagram from an
/// unknown key fails here against every stored Paired Device).
pub fn decrypt(key: &[u8; 32], datagram: &[u8]) -> Option<Packet> {
    if datagram.len() != DATAGRAM_LEN {
        return None;
    }
    let (nonce, sealed) = datagram.split_at(NONCE_LEN);
    let nonce: [u8; NONCE_LEN] = nonce.try_into().ok()?;
    let aead = less_safe_key(key)?;
    let mut sealed = sealed.to_vec();
    let plain = aead
        .open_in_place(Nonce::assume_unique_for_key(nonce), Aad::empty(), &mut sealed)
        .ok()?;
    Packet::decode(plain)
}

/// The UDP listener that feeds datagrams into the live Session's acceptance
/// rules. Bound next to the control server; stopped from the tray's Quit.
pub struct MovementServer {
    stop: std::sync::Arc<std::sync::atomic::AtomicBool>,
    thread: Option<std::thread::JoinHandle<()>>,
    addr: std::net::SocketAddr,
}

impl MovementServer {
    /// Start listening on `port`. The thread exits when `stop()` is called.
    pub fn start(port: u16, shared: std::sync::Arc<crate::control::Shared>) -> std::io::Result<Self> {
        use std::sync::atomic::Ordering;

        let socket = std::net::UdpSocket::bind(("0.0.0.0", port))?;
        let addr = socket.local_addr()?;
        socket.set_nonblocking(true)?;
        let stop = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let thread_stop = stop.clone();
        let thread = std::thread::spawn(move || {
            let mut buf = [0u8; DATAGRAM_LEN];
            while !thread_stop.load(Ordering::Relaxed) {
                match socket.recv_from(&mut buf) {
                    Ok((len, _peer)) => {
                        // Acceptance (unpaired gate, epoch, sequence, injector)
                        // lives on Shared with the rest of the channel gates.
                        let _ = shared.accept_movement(&buf[..len]);
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                        std::thread::sleep(std::time::Duration::from_millis(10));
                    }
                    Err(error) => {
                        eprintln!("movement receive failed: {error}");
                        break;
                    }
                }
            }
        });
        Ok(Self {
            stop,
            thread: Some(thread),
            addr,
        })
    }

    /// Bound address, useful when listening on port 0 in tests.
    pub fn local_addr(&self) -> std::net::SocketAddr {
        self.addr
    }

    pub fn stop(mut self) {
        self.stop.store(true, std::sync::atomic::Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

impl Drop for MovementServer {
    fn drop(&mut self) {
        self.stop.store(true, std::sync::atomic::Ordering::Relaxed);
    }
}

/// Convenience for tests: the events a packet would inject once accepted.
pub(crate) fn packet_events(packet: Packet) -> Vec<InputEvent> {
    let mut events = Vec::with_capacity(2);
    if packet.dx != 0 || packet.dy != 0 {
        events.push(InputEvent::MoveRelative {
            dx: packet.dx,
            dy: packet.dy,
        });
    }
    if packet.scroll != 0 {
        events.push(InputEvent::Scroll { dy: packet.scroll });
    }
    events
}

/// The Paired Device whose movement key decrypts a datagram; `None` when
/// the sender is not paired (or the datagram is corrupt).
pub(crate) fn identify_sender<'a>(
    paired: &'a [PairedDevice],
    datagram: &[u8],
) -> Option<(&'a PairedDevice, Packet)> {
    paired
        .iter()
        .find_map(|device| decrypt(&device.movement_key, datagram).map(|packet| (device, packet)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::control::Shared;
    use crate::injector::RecordingInjector;
    use crate::pairing::{fingerprint, movement_key, PairedDevice};
    use std::sync::Arc;
    use std::time::Duration;

    const PC: &str = "kemon-test-pc-cert";
    const PHONE: &str = "kemon-test-phone-cert";
    const NONCE_SEED: [u8; 16] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15];

    /// The fixed cross-platform vector: both this suite and the Android
    /// `MovementCryptoTest` hardcode the same datagram.
    const VECTOR_KEY: [u8; 32] = [
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23,
        24, 25, 26, 27, 28, 29, 30, 31,
    ];
    const VECTOR_NONCE: [u8; 12] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];
    const VECTOR_PACKET: Packet = Packet {
        epoch: 1,
        seq: 2,
        dx: 100,
        dy: -50,
        scroll: 120,
    };

    fn test_key() -> [u8; 32] {
        movement_key(&fingerprint(PC.as_bytes()), &fingerprint(PHONE.as_bytes()), &NONCE_SEED, &fingerprint(PHONE.as_bytes()))
    }

    #[test]
    fn packet_codec_round_trips_every_field_little_endian() {
        let packet = Packet {
            epoch: 0x0102_0304_0506_0708,
            seq: 9,
            dx: -2147483648,
            dy: 2147483647,
            scroll: -120,
        };
        let bytes = packet.encode();
        assert_eq!(bytes[0], 8, "epoch low byte first");
        assert_eq!(Packet::decode(&bytes), Some(packet));
        assert_eq!(bytes.len(), PLAINTEXT_LEN);
    }

    #[test]
    fn encryption_round_trips_with_the_paired_key() {
        let key = test_key();
        let nonce = random_nonce();
        let datagram = encrypt(&key, VECTOR_PACKET, &nonce);
        assert_eq!(datagram.len(), DATAGRAM_LEN);
        assert_eq!(decrypt(&key, &datagram), Some(VECTOR_PACKET));
    }

    #[test]
    fn encryption_matches_the_cross_platform_vector() {
        // Computed once from the definition in docs/protocol/pairing.md and
        // pinned here so Android and the agent cannot silently diverge.
        let datagram = encrypt(&VECTOR_KEY, VECTOR_PACKET, &VECTOR_NONCE);
        let hex: String = datagram.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(
            hex,
            "000102030405060708090a0b\
             4602d61bc5e5c21b8f41978bb1e9786d\
             e7d687343e84a0834067e585bf83a3a5\
             45a7154b7caa446f0872c325",
        );
    }

    #[test]
    fn a_datagram_from_another_key_does_not_decrypt() {
        let key = test_key();
        let nonce = random_nonce();
        let datagram = encrypt(&key, VECTOR_PACKET, &nonce);
        // A second Phone paired on a later attempt derives a different key.
        let mut other_seed = NONCE_SEED;
        other_seed[0] = 9;
        let other_key = movement_key(&fingerprint(PC.as_bytes()), &fingerprint(PHONE.as_bytes()), &other_seed, &fingerprint(PHONE.as_bytes()));
        assert_eq!(decrypt(&other_key, &datagram), None);
        // Tampering with the ciphertext fails the GCM tag.
        let mut tampered = datagram.clone();
        tampered[NONCE_LEN] ^= 1;
        assert_eq!(decrypt(&key, &tampered), None);
        // Truncated or padded datagrams are not the wire format.
        assert_eq!(decrypt(&key, &datagram[..datagram.len() - 1]), None);
    }

    #[test]
    fn random_epochs_stay_below_the_signed_long_range() {
        for _ in 0..8 {
            assert!(random_epoch() < (1 << 63));
        }
    }

    fn shared_with_paired_phone(injector: Arc<RecordingInjector>) -> (Arc<Shared>, [u8; 32], [u8; 32]) {
        let dir = std::env::temp_dir().join(format!("kemon-movement-{}-{}", std::process::id(), random_epoch()));
        let shared = Arc::new(Shared::new(fingerprint(PC.as_bytes()), dir));
        let key = test_key();
        let phone_fp = fingerprint(PHONE.as_bytes());
        shared.remember(PairedDevice {
            device_id: phone_fp,
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: key,
            created_at_ms: 0,
        });
        *shared.injector.lock().unwrap() = Some(injector);
        (shared, key, phone_fp)
    }

    #[test]
    fn a_live_session_accepts_movement_and_discards_stale_or_foreign_packets() {
        let injector = Arc::new(RecordingInjector::new());
        let (shared, key, _) = shared_with_paired_phone(injector.clone());

        // No Session is open: the paired Phone's movement is still rejected.
        let nonce = random_nonce();
        let datagram = encrypt(&key, Packet { epoch: 7, seq: 0, dx: 5, dy: 6, scroll: 0 }, &nonce);
        assert!(shared.accept_movement(&datagram).is_none());
        assert!(injector.events().is_empty());

        // Open the Session: its epoch is what datagrams must carry.
        shared.session_open(fingerprint(PHONE.as_bytes()));
        let epoch = shared.session.lock().unwrap().active().expect("session").movement_epoch();

        let packet = |seq, dx, dy, scroll| Packet { epoch, seq, dx, dy, scroll };
        let send = |packet: Packet| encrypt(&key, packet, &nonce);

        shared.accept_movement(&send(packet(0, 5, 6, 0))).expect("first packet accepted");
        shared.accept_movement(&send(packet(1, 1, 2, 120))).expect("second packet accepted");
        assert_eq!(
            injector.events(),
            vec![
                InputEvent::MoveRelative { dx: 5, dy: 6 },
                InputEvent::MoveRelative { dx: 1, dy: 2 },
                InputEvent::Scroll { dy: 120 },
            ],
        );

        // Replayed, out-of-order and stale datagrams are discarded, never
        // queued or replayed.
        assert!(shared.accept_movement(&send(packet(1, 9, 9, 0))).is_none(), "replayed seq");
        assert!(shared.accept_movement(&send(packet(0, 9, 9, 0))).is_none(), "out-of-order seq");
        assert_eq!(injector.events().len(), 3);

        // A datagram from the previous epoch is stale after a reconnect.
        shared.accept_movement(&send(packet(2, 3, 4, 0))).expect("in-order packet accepted");
        shared.session_open(fingerprint(PHONE.as_bytes()));
        assert!(shared.accept_movement(&send(packet(3, 8, 8, 0))).is_none(), "old epoch");
        // The fresh epoch resets the sequence window.
        let fresh = shared.session.lock().unwrap().active().unwrap().movement_epoch();
        shared.accept_movement(&encrypt(&key, Packet { epoch: fresh, seq: 0, dx: 2, dy: 2, scroll: 0 }, &nonce))
            .expect("seq 0 of the fresh epoch");
    }

    /// Issue #13 GNOME lab regression (pointer path): movement datagrams
    /// arrive at the agent (tcpdump-confirmed) but the cursor never moved
    /// on Wayland. This drives real encrypted datagrams through the UDP
    /// receiver into a fake injector -- the exact acceptance chain
    /// (key lookup, epoch, sequence) the lab datagrams travel -- and
    /// asserts the pointer events arrive intact. (The EIS-side drop that
    /// actually caused the lab failure -- per-capability seat binds
    /// un-binding the pointer device -- is pinned in eis.rs tests.)
    #[test]
    fn touchpad_datagrams_flow_from_the_wire_to_pointer_events() {
        let injector = Arc::new(RecordingInjector::new());
        let (shared, key, phone_fp) = shared_with_paired_phone(injector.clone());
        shared.session_open(phone_fp);
        let epoch = shared.session.lock().unwrap().active().unwrap().movement_epoch();

        let server = MovementServer::start(0, shared.clone()).expect("movement server");
        let socket = std::net::UdpSocket::bind(("127.0.0.1", 0)).expect("test socket");
        socket.connect(("127.0.0.1", server.local_addr().port())).expect("connect");

        let nonce = random_nonce();
        // Three touchpad frames: move, move+scroll, move. Seq 0,1,2.
        for (seq, dx, dy, scroll) in [(0u64, 10i32, -4i32, 0i32), (1, -3, 7, 120), (2, 5, 5, 0)] {
            socket
                .send(&encrypt(
                    &key,
                    Packet { epoch, seq, dx, dy, scroll },
                    &nonce,
                ))
                .expect("send");
        }

        let expected = vec![
            InputEvent::MoveRelative { dx: 10, dy: -4 },
            InputEvent::MoveRelative { dx: -3, dy: 7 },
            InputEvent::Scroll { dy: 120 },
            InputEvent::MoveRelative { dx: 5, dy: 5 },
        ];
        let mut received = false;
        for _ in 0..200 {
            if injector.events() == expected {
                received = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        assert!(received, "touchpad datagrams never reached the injector: {:?}", injector.events());

        server.stop();
    }

    #[test]
    fn movement_from_an_unpaired_key_is_rejected_without_touching_the_injector() {
        let injector = Arc::new(RecordingInjector::new());
        let (shared, _key, _) = shared_with_paired_phone(injector.clone());

        // A Session is open for the paired Phone...
        let token = shared.session_open(fingerprint(PHONE.as_bytes()));
        assert!(shared.session_is_active(token));

        // ...but this datagram was sealed with a key no Paired Device holds,
        // so it fails against every stored key and never reaches the injector.
        let mut other_seed = NONCE_SEED;
        other_seed[0] = 9;
        let stranger_key = movement_key(&fingerprint(PC.as_bytes()), &fingerprint(PHONE.as_bytes()), &other_seed, &fingerprint(PHONE.as_bytes()));
        let epoch = shared.session.lock().unwrap().active().unwrap().movement_epoch();
        let datagram = encrypt(&stranger_key, Packet { epoch, seq: 0, dx: 5, dy: 5, scroll: 0 }, &random_nonce());
        assert!(shared.accept_movement(&datagram).is_none());
        assert!(injector.events().is_empty(), "unpaired movement must not be injected");
    }

    #[test]
    fn movement_flows_end_to_end_over_a_real_udp_socket() {
        let injector = Arc::new(RecordingInjector::new());
        let (shared, key, _) = shared_with_paired_phone(injector.clone());
        shared.session_open(fingerprint(PHONE.as_bytes()));
        let epoch = shared.session.lock().unwrap().active().unwrap().movement_epoch();

        let server = MovementServer::start(0, shared.clone()).expect("movement server");
        let socket = std::net::UdpSocket::bind(("127.0.0.1", 0)).expect("test socket");
        socket
            .connect(("127.0.0.1", server.local_addr().port()))
            .expect("connect");

        let nonce = random_nonce();
        socket
            .send(&encrypt(&key, Packet { epoch, seq: 0, dx: 3, dy: 4, scroll: 0 }, &nonce))
            .expect("send");

        let expected = vec![InputEvent::MoveRelative { dx: 3, dy: 4 }];
        let mut received = false;
        for _ in 0..200 {
            if injector.events() == expected {
                received = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        assert!(received, "movement never reached the injector over UDP");

        // A replayed datagram on the real socket is discarded.
        socket
            .send(&encrypt(&key, Packet { epoch, seq: 0, dx: 3, dy: 4, scroll: 0 }, &nonce))
            .expect("replay");
        std::thread::sleep(Duration::from_millis(120));
        assert_eq!(injector.events(), expected, "the replayed datagram was discarded");

        server.stop();
    }
}