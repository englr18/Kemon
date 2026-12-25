#!/usr/bin/env bash
# Test harness for release-verify.sh (issue #32 / W1).
#
# Exercises the script's two modes against fixture manifests - never the real
# agent/Cargo.toml or app/build.gradle.kts. The fixtures carry decoys (a
# [workspace.package] version and a commented-out versionName) so a passing
# case also proves the parsers read the right lines.
#
# Exit 0 when every case passes, 1 otherwise.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/release-verify.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

PASSED=0
FAILED=0
report() { # report <ok:0|1> <name>
    if [[ "$1" -eq 0 ]]; then
        PASSED=$((PASSED + 1)); echo "ok   - $2"
    else
        FAILED=$((FAILED + 1)); echo "FAIL - $2"
    fi
}

# write_fixtures <dir> <cargo-version> <app-version>
write_fixtures() {
    local dir="$1" cargo_v="$2" app_v="$3"
    mkdir -p "$dir/notes"
    cat > "$dir/Cargo.toml" <<EOF
# Decoy in a comment: version = "9.9.9"
[workspace.package]
version = "8.8.8"

[package]
name = "kemon-agent"
version = "$cargo_v"
edition = "2021"

[dependencies]
serde = "1"
EOF
    cat > "$dir/build.gradle.kts" <<EOF
// Decoy in a comment: versionName = "7.7.7"
android {
    defaultConfig {
        versionName = "$app_v"
    }
}
EOF
}

# run_verify <dir> <tag> : sets RC, OUT (combined output file), SUMMARY, GHOUT.
# Secrets are always unset: verify mode must never need them.
run_verify() {
    local dir="$1" tag="$2"
    SUMMARY="$dir/summary.md"; GHOUT="$dir/github-output.txt"
    : > "$SUMMARY"; : > "$GHOUT"; OUT="$dir/out.txt"
    env -u KEMON_RELEASE_KEYSTORE_BASE64 -u KEMON_RELEASE_KEYSTORE_PASSWORD \
        GITHUB_STEP_SUMMARY="$SUMMARY" GITHUB_OUTPUT="$GHOUT" \
        "$SCRIPT" verify \
            --tag "$tag" \
            --cargo "$dir/Cargo.toml" \
            --gradle "$dir/build.gradle.kts" \
            --notes-dir "$dir/notes" > "$OUT" 2>&1
    RC=$?
}

expect_rc() { # expect_rc <name> <wanted:0|nonzero>
    local name="$1" want="$2" ok=1
    if [[ "$want" -eq 0 && "$RC" -eq 0 ]]; then ok=0; fi
    if [[ "$want" -ne 0 && "$RC" -ne 0 ]]; then ok=0; fi
    report "$ok" "$name (rc=$RC)"
}

contains() { grep -qF -- "$2" "$1"; }

# --- Release mode: exact match passes, version emitted as a job output. ---
D="$TMP/case-match"; write_fixtures "$D" "0.1.0" "0.1.0"
touch "$D/notes/v0.1.0.md"
run_verify "$D" "v0.1.0"
expect_rc "release: tag == cargo == versionName passes" 0
contains "$GHOUT" "version=0.1.0"; report $? "release: version output emitted"
contains "$GHOUT" "mode=release"; report $? "release: mode output emitted"

# --- Release mode: any mismatch fails. ---
D="$TMP/case-tag-mismatch"; write_fixtures "$D" "0.1.0" "0.1.0"
touch "$D/notes/v0.1.0.md" "$D/notes/v0.2.0.md"
run_verify "$D" "v0.2.0"
expect_rc "release: tag != cargo version fails" 1

D="$TMP/case-app-mismatch"; write_fixtures "$D" "0.1.0" "0.1.1"
touch "$D/notes/v0.1.0.md"
run_verify "$D" "v0.1.0"
expect_rc "release: cargo != versionName fails" 1

# --- Dry-run mode: manifests must agree; nothing about tags. ---
D="$TMP/case-dryrun"; write_fixtures "$D" "0.1.0" "0.1.0"
run_verify "$D" ""
expect_rc "dry-run: cargo == versionName passes" 0
contains "$GHOUT" "mode=dry-run"; report $? "dry-run: mode output emitted"

D="$TMP/case-dryrun-mismatch"; write_fixtures "$D" "0.1.0" "0.2.0"
run_verify "$D" ""
expect_rc "dry-run: cargo != versionName fails" 1

# --- Notes gate: required in release mode, reported-only in dry-run. ---
D="$TMP/case-release-no-notes"; write_fixtures "$D" "0.1.0" "0.1.0"
run_verify "$D" "v0.1.0"
expect_rc "release: missing notes file fails" 1

D="$TMP/case-dryrun-no-notes"; write_fixtures "$D" "0.1.0" "0.1.0"
run_verify "$D" ""
expect_rc "dry-run: missing notes file still passes" 0
contains "$SUMMARY" "absent"; report $? "dry-run: summary reports notes absent"

D="$TMP/case-dryrun-notes"; write_fixtures "$D" "1.0.0" "1.0.0"
touch "$D/notes/v1.0.0.md"
run_verify "$D" ""
expect_rc "dry-run: notes present passes" 0
contains "$SUMMARY" "present"; report $? "dry-run: summary reports notes present"

# --- Strict tag shape: vX.Y.Z only, no leading zeros. ---
for TAG in "v1.0" "1.0.0" "v01.0.0" "v1.0.0.0" "v1.0.x" "vv1.0.0" "v1.0.0-rc1"; do
    D="$TMP/case-badtag-$(echo "$TAG" | tr -c 'a-zA-Z0-9' '_')"
    write_fixtures "$D" "1.0.0" "1.0.0"
    touch "$D/notes/v1.0.0.md"
    run_verify "$D" "$TAG"
    expect_rc "release: malformed tag '$TAG' fails" 1
done

# Tag shape is validated before equality, so the error names the tag shape,
# not the manifest mismatch.
D="$TMP/case-tag-shape-first"; write_fixtures "$D" "0.1.0" "0.2.0"
run_verify "$D" "v1.0"
expect_rc "release: malformed tag + mismatch fails" 1
grep -qi "tag" "$OUT"; report $? "release: malformed-tag error names the tag"

# --- minor/patch >= 100 rejected (versionCode scheme), in tags and manifests. ---
D="$TMP/case-minor-100-tag"; write_fixtures "$D" "1.100.0" "1.100.0"
touch "$D/notes/v1.100.0.md"
run_verify "$D" "v1.100.0"
expect_rc "release: minor 100 fails" 1

D="$TMP/case-patch-100-tag"; write_fixtures "$D" "1.0.100" "1.0.100"
touch "$D/notes/v1.0.100.md"
run_verify "$D" "v1.0.100"
expect_rc "release: patch 100 fails" 1

D="$TMP/case-minor-100-dryrun"; write_fixtures "$D" "1.100.0" "1.100.0"
run_verify "$D" ""
expect_rc "dry-run: minor 100 in manifests fails" 1

# --- Unparseable / empty manifest versions fail, never silently pass. ---
D="$TMP/case-cargo-no-version"; write_fixtures "$D" "0.1.0" "0.1.0"
sed -i 's/^version = "0.1.0"$/edition = "2021"/' "$D/Cargo.toml"
run_verify "$D" ""
expect_rc "manifests: cargo without [package] version fails" 1

D="$TMP/case-gradle-no-version"; write_fixtures "$D" "0.1.0" "0.1.0"
sed -i '/versionName = "0.1.0"/d' "$D/build.gradle.kts"
run_verify "$D" ""
expect_rc "manifests: gradle without versionName fails" 1

D="$TMP/case-empty-cargo-version"; write_fixtures "$D" "" "0.1.0"
run_verify "$D" ""
expect_rc "manifests: empty cargo version fails" 1

D="$TMP/case-malformed-cargo-version"; write_fixtures "$D" "0.1" "0.1.0"
run_verify "$D" ""
expect_rc "manifests: malformed cargo version fails" 1

# --- Probe mode: names the missing secret, never prints a value. ---
CANARY_B64="CANARY-KEYSTORE-BASE64-VALUE"
CANARY_PW="CANARY-KEYSTORE-PASSWORD-VALUE"

OUT="$TMP/probe-out.txt"
KEMON_RELEASE_KEYSTORE_BASE64="$CANARY_B64" KEMON_RELEASE_KEYSTORE_PASSWORD="$CANARY_PW" \
    "$SCRIPT" probe > "$OUT" 2>&1
RC=$?; expect_rc "probe: both secrets present passes" 0
if grep -qF "$CANARY_B64" "$OUT" || grep -qF "$CANARY_PW" "$OUT"; then
    report 1 "probe: success output leaks no secret value"
else
    report 0 "probe: success output leaks no secret value"
fi

OUT="$TMP/probe-out.txt"
KEMON_RELEASE_KEYSTORE_PASSWORD="$CANARY_PW" bash -c \
    'unset KEMON_RELEASE_KEYSTORE_BASE64; exec "$@"' _ "$SCRIPT" probe > "$OUT" 2>&1
RC=$?; expect_rc "probe: missing keystore base64 fails" 1
contains "$OUT" "KEMON_RELEASE_KEYSTORE_BASE64"; report $? "probe: failure names KEMON_RELEASE_KEYSTORE_BASE64"
if grep -qF "$CANARY_PW" "$OUT"; then
    report 1 "probe: failure output leaks no secret value"
else
    report 0 "probe: failure output leaks no secret value"
fi

OUT="$TMP/probe-out.txt"
KEMON_RELEASE_KEYSTORE_BASE64="$CANARY_B64" bash -c \
    'unset KEMON_RELEASE_KEYSTORE_PASSWORD; exec "$@"' _ "$SCRIPT" probe > "$OUT" 2>&1
RC=$?; expect_rc "probe: missing keystore password fails" 1
contains "$OUT" "KEMON_RELEASE_KEYSTORE_PASSWORD"; report $? "probe: failure names KEMON_RELEASE_KEYSTORE_PASSWORD"

OUT="$TMP/probe-out.txt"
env -u KEMON_RELEASE_KEYSTORE_BASE64 -u KEMON_RELEASE_KEYSTORE_PASSWORD \
    "$SCRIPT" probe > "$OUT" 2>&1
RC=$?; expect_rc "probe: both secrets missing fails" 1
contains "$OUT" "KEMON_RELEASE_KEYSTORE_BASE64"; report $? "probe: both-missing names the base64 secret"
contains "$OUT" "KEMON_RELEASE_KEYSTORE_PASSWORD"; report $? "probe: both-missing names the password secret"

OUT="$TMP/probe-out.txt"
KEMON_RELEASE_KEYSTORE_BASE64="" KEMON_RELEASE_KEYSTORE_PASSWORD="$CANARY_PW" \
    "$SCRIPT" probe > "$OUT" 2>&1
RC=$?; expect_rc "probe: empty base64 secret fails" 1

# --- Unknown mode fails loudly. ---
OUT="$TMP/probe-out.txt"
"$SCRIPT" frobnicate > "$OUT" 2>&1
RC=$?; expect_rc "cli: unknown mode fails" 1

echo "release-verify-test: $PASSED passed, $FAILED failed"
[[ "$FAILED" -eq 0 ]]
