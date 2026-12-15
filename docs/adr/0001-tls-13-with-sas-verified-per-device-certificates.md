# TLS 1.3 with SAS-verified per-device certificates

Trust is established once, at **Pairing**, and reused for both channels: the control channel runs TLS 1.3 with a self-signed certificate per **Phone**, and the movement-channel keys are derived from that same pairing so the UDP channel needs no second handshake. The six-digit code or QR carries the same **Verification Value** — a short authentication string taken from the certificate fingerprint — which the user confirms on the **PC**.

We chose this over Noise because the PRD already names TLS 1.3 as the control transport, and one trust establishment keeps the two channels consistent. Changing the handshake later means invalidating every **Paired Device**, so this choice is expensive to reverse.

## Considered Options

- **Noise Protocol**: rejected — it would introduce a second trust model and require re-pairing every device to migrate.
