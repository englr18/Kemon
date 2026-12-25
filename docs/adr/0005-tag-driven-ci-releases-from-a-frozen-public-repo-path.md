# Tag-Driven CI Releases from a Frozen Public Repo Path

Kemon ships free, MIT, from GitHub Releases only, with no accounts and no
cloud. For 1.0 we settle how a release becomes real: every release asset is
built by GitHub Actions from a strict `vX.Y.Z` tag push, in a public
repository whose owner and name are frozen from v1.0.0 — because
`AgentDownload.RELEASES_URL`
(`https://github.com/englr18/Kemon/releases/latest`) is baked into every
shipped APK, a rename or transfer would break the download link inside every
installed 1.0 phone.

No local builds exist for releases; the public workflow run is the provenance
a stranger can check. A published version is immutable: a tag push that
fails before its Release publishes may be deleted, fixed, and re-pushed, but
once a Release exists, any fix ships as the next patch version.

## Considered Options

- **Manual local builds with CI verifying only**: rejected — requires three
  local toolchains, makes every release depend on one machine's state, and
  reduces "the tag is the source of truth" to an assertion no stranger can
  check.
- **Pinning the `ubuntu-22.04` runner image for the glibc floor**: rejected —
  that image is fully unsupported from April 2027, so the pin would be a
  time bomb; the `ubuntu:22.04` container pinned by digest keeps the floor
  (glibc 2.35) independent of GitHub's image rotation.

## Consequences

- The Linux binary's glibc 2.35 floor is a deliberate choice proven by CI
  (max `GLIBC_*` symbol version and a dynamic-dependency allowlist), not a
  side effect of whichever runner image happens to run; RHEL/Rocky/Alma 9
  (glibc 2.34) is excluded and documented as build-from-source.
- The Windows exe is built with a static CRT so it carries no Visual C++
  Redistributable prerequisite, and ships unsigned in 1.0 — SmartScreen is
  documented as expected behavior, and a signing revisit is parked as a
  ticket. Unlike the Android keystore there is no identity continuity to
  break, so a future signed exe simply replaces the unsigned one.