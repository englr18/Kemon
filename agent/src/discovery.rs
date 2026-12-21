//! mDNS/DNS-SD advertisement for the Kemon agent (FR-01).
//!
//! The advertisement is deliberately minimal: a PC name, the control port and
//! the protocol version. It carries no identity or pairing material and it
//! grants the Phone no input rights.

/// The DNS-SD service type (including the domain label) that the Phone browses
/// for. Must match `DiscoveryProtocol.SERVICE_TYPE` in the Android app.
pub const SERVICE_TYPE: &str = "_kemon._tcp.local.";

/// TXT record keys for the three advertised fields.
pub const TXT_NAME: &str = "name";
pub const TXT_PORT: &str = "port";
pub const TXT_VERSION: &str = "ver";

/// The discovery protocol version. Bump when the TXT layout changes incompatibly.
pub const PROTOCOL_VERSION: u8 = 1;

/// Default control port. Override with `KEMON_PORT`; the same value is shown
/// in the advertisement and used by the control server when it arrives.
pub const DEFAULT_CONTROL_PORT: u16 = 47840;
pub const PORT_ENV: &str = "KEMON_PORT";

/// The non-sensitive payload advertised over mDNS.
pub struct Advertisement {
    pub pc_name: String,
    pub port: u16,
    pub version: u8,
}

impl Advertisement {
    pub fn new(pc_name: impl Into<String>, port: u16) -> Self {
        Self {
            pc_name: pc_name.into(),
            port,
            version: PROTOCOL_VERSION,
        }
    }

    /// The TXT record entries that go on the wire. This is a pure function so
    /// the advertised payload can be verified without a multicast network.
    pub fn txt_properties(&self) -> Vec<(String, String)> {
        vec![
            (TXT_NAME.to_owned(), self.pc_name.clone()),
            (TXT_PORT.to_owned(), self.port.to_string()),
            (TXT_VERSION.to_owned(), self.version.to_string()),
        ]
    }
}

const INSTANCE_LABEL_MAX: usize = 63;
const HOST_LABEL_MAX: usize = 48;
const FALLBACK_INSTANCE: &str = "Kemon PC";
const FALLBACK_HOST: &str = "kemon-pc";

/// The PC name shown in the device list. GUI-launched processes do not always
/// inherit `HOSTNAME`, so fall back to a generic name rather than advertising
/// an empty label.
pub fn pc_name() -> String {
    ["COMPUTERNAME", "HOSTNAME"]
        .iter()
        .find_map(|key| std::env::var(key).ok().filter(|value| !value.trim().is_empty()))
        .map(|value| value.trim().to_owned())
        .unwrap_or_else(|| FALLBACK_INSTANCE.to_owned())
}

/// Parse the configurable control port; invalid values fall back to the default.
fn parse_port(value: &str) -> Option<u16> {
    value.trim().parse::<u16>().ok().filter(|port| *port != 0)
}

pub fn control_port() -> u16 {
    std::env::var(PORT_ENV)
        .ok()
        .and_then(|value| parse_port(&value))
        .unwrap_or(DEFAULT_CONTROL_PORT)
}

/// Owns the mDNS responder for as long as the agent is running. Dropping it
/// unregisters the service and shuts the daemon down.
pub struct Advertiser {
    daemon: mdns_sd::ServiceDaemon,
    fullname: String,
}

impl Advertiser {
    /// Register a `_kemon._tcp.local.` instance. Addresses are filled in
    /// automatically from the host's local interfaces and updated on changes.
    pub fn start(pc_name: &str, port: u16) -> mdns_sd::Result<Self> {
        use mdns_sd::{ServiceDaemon, ServiceInfo};

        let daemon = ServiceDaemon::new()?;
        let advertisement = Advertisement::new(pc_name, port);
        let properties = advertisement.txt_properties();
        let info = ServiceInfo::new(
            SERVICE_TYPE,
            &instance_name(&advertisement.pc_name),
            &host_name(&advertisement.pc_name),
            (), // no fixed address; enable_addr_auto() uses local interfaces
            advertisement.port,
            properties.as_slice(),
        )?
        .enable_addr_auto();

        let fullname = info.get_fullname().to_owned();
        daemon.register(info)?;
        Ok(Self { daemon, fullname })
    }

    /// Gracefully withdraw the advertisement before the process exits.
    pub fn stop(self) {
        let _ = self.daemon.unregister(&self.fullname);
        let _ = self.daemon.shutdown();
    }
}

/// Split on everything that is not an ASCII letter or digit, then rejoin with
/// one separator. This keeps the name readable while guaranteeing a single,
/// legal DNS label and no accidental `..` or trailing separator.
fn join_name_tokens(pc_name: &str, separator: char, max_len: usize, lowercase: bool) -> String {
    let mut label = String::with_capacity(pc_name.len().min(max_len));

    for token in pc_name
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|token| !token.is_empty())
    {
        let token = if lowercase {
            token.to_ascii_lowercase()
        } else {
            token.to_owned()
        };

        if !label.is_empty() {
            label.push(separator);
        }
        if label.len() + token.len() > max_len {
            let room = max_len.saturating_sub(label.len());
            label.push_str(&token[..room]);
            break;
        }
        label.push_str(&token);
    }

    label.trim_end_matches(separator).to_owned()
}

/// DNS-SD instance label derived from the PC name. Kept human-readable but
/// limited to one DNS label: ASCII letters, digits and single spaces.
pub fn instance_name(pc_name: &str) -> String {
    let name = join_name_tokens(pc_name, ' ', INSTANCE_LABEL_MAX, false);
    if name.is_empty() {
        FALLBACK_INSTANCE.to_owned()
    } else {
        name
    }
}

/// Host name for the address records. mDNS requires it to end in `.local.`.
pub fn host_name(pc_name: &str) -> String {
    let label = join_name_tokens(pc_name, '-', HOST_LABEL_MAX, true);
    let label = if label.is_empty() {
        FALLBACK_HOST
    } else {
        &label
    };
    format!("{label}.local.")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn instance_name_keeps_readable_pc_names_unchanged() {
        assert_eq!(instance_name("Living Room PC"), "Living Room PC");
    }

    #[test]
    fn instance_name_replaces_illegal_characters_and_collapses_separators() {
        assert_eq!(instance_name("Desk.PC\\1"), "Desk PC 1");
        assert_eq!(instance_name("  --  Living   Room  "), "Living Room");
    }

    #[test]
    fn instance_name_falls_back_when_name_has_no_usable_characters() {
        assert_eq!(instance_name(" .\\/ "), "Kemon PC");
    }

    #[test]
    fn instance_name_truncates_to_one_dns_label() {
        let long = "a".repeat(80);
        assert_eq!(instance_name(&long), "a".repeat(63));
    }

    #[test]
    fn host_name_is_a_lowercase_label_with_local_suffix() {
        assert_eq!(host_name("Living Room PC"), "living-room-pc.local.");
        assert_eq!(host_name("PC Ruang Tamu \u{1F389}"), "pc-ruang-tamu.local.");
        assert_eq!(host_name(".."), "kemon-pc.local.");
    }

    #[test]
    #[ignore = "needs a multicast-capable interface; run manually on a real host"]
    fn advertisement_is_browsable_within_five_seconds() {
        use mdns_sd::{ServiceDaemon, ServiceEvent};
        use std::time::{Duration, Instant};

        let port = 47901;
        let name = format!("Kemon Smoke {}", std::process::id());
        let advertiser = Advertiser::start(&name, port).expect("start advertiser");
        let browser = ServiceDaemon::new().expect("start browser");
        let receiver = browser.browse(SERVICE_TYPE).expect("browse");

        let deadline = Instant::now() + Duration::from_secs(5);
        let mut found = false;
        while Instant::now() < deadline {
            match receiver.recv_timeout(Duration::from_millis(200)) {
                Ok(ServiceEvent::ServiceResolved(info)) if info.port == port => {
                    found = true;
                    break;
                }
                Ok(_) => {}
                Err(_) => {}
            }
        }

        let _ = browser.shutdown();
        advertiser.stop();
        assert!(found, "agent was not discovered within five seconds");
    }

    #[test]
    fn txt_properties_carry_only_name_port_and_version() {
        let advertisement = Advertisement::new("Living Room PC", 47840);

        assert_eq!(
            advertisement.txt_properties(),
            vec![
                (TXT_NAME.to_owned(), "Living Room PC".to_owned()),
                (TXT_PORT.to_owned(), "47840".to_owned()),
                (TXT_VERSION.to_owned(), "1".to_owned()),
            ]
        );
    }

    // FR-02: the manual connection uses this configurable port, so the
    // KEMON_PORT parsing the agent will actually honour is pinned here.
    #[test]
    fn parse_port_accepts_any_usable_port() {
        assert_eq!(parse_port("1"), Some(1));
        assert_eq!(parse_port(" 47841 "), Some(47841));
        assert_eq!(parse_port("65535"), Some(65535));
    }

    #[test]
    fn parse_port_rejects_zero_out_of_range_and_non_numeric() {
        assert_eq!(parse_port("0"), None);
        assert_eq!(parse_port("65536"), None);
        assert_eq!(parse_port("-1"), None);
        assert_eq!(parse_port(""), None);
        assert_eq!(parse_port("   "), None);
        assert_eq!(parse_port("http"), None);
        assert_eq!(parse_port("47840x"), None);
    }
}
