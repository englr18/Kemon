# One Android Signing Keystore for the Life of the App

Kemon's Phone app is side-loaded from GitHub Releases, so the APK signing
certificate is the only update continuity: Android rejects signature-
mismatched updates and there is no store to mediate. We settle on a single
PKCS12 keystore — created once, locally, before v1.0.0; RSA 4096, alias
`kemon`, validity well past 2050, neutral DN (`CN=Kemon`) because the
certificate is public in every shipped APK. It reaches CI only as two
GitHub Actions secrets in a dedicated `release` environment and is never
committed to the repo in any form. The dry-run pipeline signs with the real
key, because signing with a throwaway debug key would prove nothing about
the real one.

The keystore has a two-place offline backup — password manager plus one
offline copy, stored together — verified before v1.0.0 ships: the backup
must open with the backed-up password and its SHA-256 certificate
fingerprint must match the fingerprint committed in the workflow. An
untested backup is not a backup.

## Consequences

- Losing the keystore means no future release can update an installed one:
  every user must uninstall and reinstall, and a reinstall regenerates the
  Phone's Device Identity, invalidating every Paired Device on every PC —
  fleet-wide re-pairing. The verified backup is therefore part of the
  release definition of done, not an afterthought.
- The expected SHA-256 certificate fingerprint is committed in the workflow
  and published in the README, so a wrong-key or unsigned build fails CI
  instead of reaching a Release.
- No key-rotation machinery in 1.0; rotation is a real future option only
  if a concrete need appears.