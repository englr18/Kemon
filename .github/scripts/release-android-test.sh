#!/usr/bin/env bash
# Test harness for release-android.sh (issue #37 / W4).
#
# Exercises package against fixture APK bytes and a stub apksigner (on an
# explicit --apksigner path, or located under a fixture ANDROID_HOME) whose
# `verify --print-certs` output mimics the real format. The stub fingerprints
# are independent literals, never recomputed the way the script computes its
# own: the expected fingerprint passed in and the stub's printed digest are
# written out separately in each case. Never builds the real app and never
# reads a real keystore. Exit 0 when every case passes, 1 otherwise.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/release-android.sh"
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

expect_rc() { # expect_rc <name> <wanted:0|nonzero>
    local name="$1" want="$2" ok=1
    if [[ "$want" -eq 0 && "$RC" -eq 0 ]]; then ok=0; fi
    if [[ "$want" -ne 0 && "$RC" -ne 0 ]]; then ok=0; fi
    report "$ok" "$name (rc=$RC)"
}

contains() { grep -qF -- "$2" "$1"; }

# --- Stub apksigner -------------------------------------------------------------
# Driven by env, per case:
#   STUB_FP     SHA-256 digest token printed verbatim after "digest:"
#               (unset/empty = no SHA-256 line at all).
#   STUB_FAIL=1 every invocation exits 1 ("DOES NOT VERIFY").
#   STUB_TWO=1  a second signer line with a different digest follows.
# Any other argument shape exits 2: the harness also proves the script calls
# `verify --print-certs <apk>`.
STUBBIN="$TMP/stub-bin"
mkdir -p "$STUBBIN"
cat > "$STUBBIN/apksigner" <<'EOF'
#!/usr/bin/env bash
if [[ "${STUB_FAIL:-0}" == "1" ]]; then
    echo "DOES NOT VERIFY: stub apksigner forced failure" >&2
    exit 1
fi
if [[ "${1:-}" != "verify" || "${2:-}" != "--print-certs" || -z "${3:-}" ]]; then
    echo "stub apksigner: unsupported args: $*" >&2
    exit 2
fi
echo "Signer #1 certificate DN: CN=Kemon stub signer"
if [[ -n "${STUB_FP:-}" ]]; then
    echo "Signer #1 certificate SHA-256 digest: $STUB_FP"
fi
echo "Signer #1 certificate SHA-1 digest: 00112233445566778899aabbccddeeff00112233"
if [[ "${STUB_TWO:-0}" == "1" ]]; then
    echo "Signer #2 certificate DN: CN=Second stub signer"
    echo "Signer #2 certificate SHA-256 digest: ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
fi
exit 0
EOF
chmod +x "$STUBBIN/apksigner"
STUB="$STUBBIN/apksigner"

# Fixture APK bytes; packaging must ship identical bytes under the asset name.
write_apk() { # write_apk <path>
    mkdir -p "$(dirname "$1")"
    printf 'PK\x03\x04 fake kemon apk bytes for the packaging harness\n' > "$1"
}

# run_package <dir> <version> <expected-fingerprint> <stub-fp>
# The stub apksigner is passed explicitly. STUB_FP/STUB_FAIL/STUB_TWO are
# always (re)set per case (like the Windows harness), so an exported stub
# var in the harness environment cannot leak into a later case.
run_package() {
    local dir="$1" version="$2" expected="$3" stub_fp="$4"
    OUT="$dir/out.txt"; GHOUT="$dir/github-output.txt"
    mkdir -p "$dir"
    : > "$GHOUT"
    mkdir -p "$dir/out"
    write_apk "$dir/src/app-release.apk"
    STUB_FP="$stub_fp" STUB_FAIL=0 STUB_TWO=0 GITHUB_OUTPUT="$GHOUT" \
        bash "$SCRIPT" package \
            --version "$version" \
            --apk "$dir/src/app-release.apk" \
            --expected-fingerprint "$expected" \
            --apksigner "$STUB" \
            --out-dir "$dir/out" > "$OUT" 2>&1
    RC=$?
}

# The real expected fingerprint's shape: colon-separated upper-case hex.
# The stub prints the same digest lower-case with no colons (the format
# apksigner emits) - normalization must bridge the two.
GOOD_FP_COLON="FD:77:57:06:FD:A6:85:D8:E4:F8:6D:9B:A2:FC:D7:81:6C:BA:CD:9C:58:94:C7:B9:B9:E1:A2:74:35:24:80:44"
GOOD_FP_PLAIN="fd775706fda685d8e4f86d9ba2fcd7816cbacd9c5894c7b9b9e1a27435248044"

# --- Happy path: matching fingerprint, renamed asset, bytes identical. ---------
D="$TMP/happy"; run_package "$D" "0.1.0" "$GOOD_FP_COLON" "$GOOD_FP_PLAIN"
expect_rc "package: matching fingerprint passes" 0
ASSET="$D/out/kemon-phone-0.1.0-android.apk"
if [[ -f "$ASSET" ]]; then
    report 0 "package: asset has the versioned Android name"
    if cmp -s "$D/src/app-release.apk" "$ASSET"; then
        report 0 "package: asset bytes identical to the build output"
    else
        report 1 "package: asset bytes identical to the build output"
    fi
else
    report 1 "package: asset has the versioned Android name"
    report 1 "package: asset bytes identical to the build output"
fi
contains "$GHOUT" "asset_name=kemon-phone-0.1.0-android.apk"
report $? "package: asset_name emitted as job output"
if [[ -f "$D/src/app-release.apk" ]]; then
    report 0 "package: source APK is copied, not moved"
else
    report 1 "package: source APK is copied, not moved"
fi

# Case/format variants of the same digest must also match.
D="$TMP/happy-upper-plain"; run_package "$D" "1.0.0" \
    "FD775706FDA685D8E4F86D9BA2FCD7816CBACD9C5894C7B9B9E1A27435248044" \
    "FD775706FDA685D8E4F86D9BA2FCD7816CBACD9C5894C7B9B9E1A27435248044"
expect_rc "package: upper-case plain expected matches upper-case plain printed" 0

D="$TMP/happy-colon-printed"; run_package "$D" "1.0.0" "$GOOD_FP_PLAIN" \
    "FD:77:57:06:FD:A6:85:D8:E4:F8:6D:9B:A2:FC:D7:81:6C:BA:CD:9C:58:94:C7:B9:B9:E1:A2:74:35:24:80:44"
expect_rc "package: colon printed matches plain expected" 0

# --- A mismatched fingerprint fails and ships nothing (debug-signed builds
# carry a different cert, so this is also the debug-key case). ------------------
WRONG_FP="00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
D="$TMP/mismatch"; run_package "$D" "0.1.0" "$GOOD_FP_COLON" "$WRONG_FP"
expect_rc "package: mismatched fingerprint fails" 1
contains "$OUT" "$WRONG_FP"
report $? "package: mismatch failure names the actual fingerprint"
if [[ -e "$D/out/kemon-phone-0.1.0-android.apk" ]]; then
    report 1 "package: no asset is produced on fingerprint mismatch"
else
    report 0 "package: no asset is produced on fingerprint mismatch"
fi

# --- apksigner itself failing (unsigned APK) fails closed. ----------------------
D="$TMP/verify-fails"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
STUB_FAIL=1 GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/app-release.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
    --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "package: apksigner verify failure fails (unsigned build)" 1
if [[ -e "$D/out/kemon-phone-0.1.0-android.apk" ]]; then
    report 1 "package: no asset is produced when verification fails"
else
    report 0 "package: no asset is produced when verification fails"
fi

# --- No SHA-256 digest line: never a vacuous pass. ------------------------------
D="$TMP/no-digest"; run_package "$D" "0.1.0" "$GOOD_FP_COLON" ""
expect_rc "package: missing SHA-256 digest line fails" 1

# --- Two signers: refuse rather than pick one. ----------------------------------
D="$TMP/two-signers"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
STUB_TWO=1 STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/app-release.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
    --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "package: two signer digests fail (exactly one expected)" 1

# --- Malformed expected fingerprints fail before anything ships. ----------------
for FP in "" "FD77" "zz775706fda685d8e4f86d9ba2fcd7816cbacd9c5894c7b9b9e1a27435248044" \
          "fd775706fda685d8e4f86d9ba2fcd7816cbacd9c5894c7b9b9e1a2743524804" \
          "fd775706fda685d8e4f86d9ba2fcd7816cbacd9c5894c7b9b9e1a2743524804455"; do
    D="$TMP/bad-fp-$(printf '%s' "${FP:-empty}" | tr -c 'a-zA-Z0-9' '_' | cut -c1-24)"
    run_package "$D" "0.1.0" "$FP" "$GOOD_FP_PLAIN"
    expect_rc "inputs: malformed expected fingerprint '${FP:-<empty>}' fails" 1
    if [[ -e "$D/out/kemon-phone-0.1.0-android.apk" ]]; then
        report 1 "inputs: no asset for malformed fingerprint '${FP:-<empty>}'"
    else
        report 0 "inputs: no asset for malformed fingerprint '${FP:-<empty>}'"
    fi
done

# --- Missing / malformed inputs fail before any asset. --------------------------
D="$TMP/missing-apk"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/does-not-exist.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
    --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "inputs: missing APK fails" 1

for V in "" "1.0" "v1.0.0" "01.0.0" "1.0.0.0" "../evil" "1.100.0" "1.0.100"; do
    D="$TMP/bad-version-$(printf '%s' "${V:-empty}" | tr -c 'a-zA-Z0-9' '_')"
    run_package "$D" "$V" "$GOOD_FP_COLON" "$GOOD_FP_PLAIN"
    expect_rc "inputs: malformed version '${V:-<empty>}' fails" 1
done

# Explicit --apksigner pointing at nothing fails closed.
D="$TMP/bad-apksigner"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/app-release.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" \
    --apksigner "$D/no-such-apksigner" --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "inputs: explicit missing apksigner fails" 1

# --- Location: newest build-tools under ANDROID_HOME wins, without --apksigner.
# The 35.0.0 stub prints a wrong fingerprint, the 36.0.0 stub the right one:
# a pass here proves the newest was located and used.
SDK_FIX="$TMP/android-sdk"
mkdir -p "$SDK_FIX/build-tools/35.0.0" "$SDK_FIX/build-tools/36.0.0"
cp "$STUB" "$SDK_FIX/build-tools/36.0.0/apksigner"
# Make the older stub always print the wrong digest regardless of STUB_FP.
cat > "$SDK_FIX/build-tools/35.0.0/apksigner" <<'EOF'
#!/usr/bin/env bash
echo "Signer #1 certificate DN: CN=old stub"
echo "Signer #1 certificate SHA-256 digest: 00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
exit 0
EOF
chmod +x "$SDK_FIX/build-tools/35.0.0/apksigner"

D="$TMP/locate-sdk"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
ANDROID_HOME="$SDK_FIX" STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$GHOUT" \
    bash "$SCRIPT" package \
        --version "0.1.0" --apk "$D/src/app-release.apk" \
        --expected-fingerprint "$GOOD_FP_COLON" \
        --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "locate: newest build-tools apksigner under ANDROID_HOME is used" 0

# No ANDROID_HOME, no ANDROID_SDK_ROOT, no apksigner on the (restricted) PATH:
# location must fail, never silently skip verification.
D="$TMP/locate-none"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
# $STUBBIN is deliberately excluded from PATH here (it holds a stub named
# apksigner, which PATH location would find): an empty stub dir exercises the
# none-found path.
mkdir -p "$TMP/empty-bin"
env -u ANDROID_HOME -u ANDROID_SDK_ROOT PATH="$TMP/empty-bin:/usr/bin:/bin" \
    STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$GHOUT" \
    bash "$SCRIPT" package \
        --version "0.1.0" --apk "$D/src/app-release.apk" \
        --expected-fingerprint "$GOOD_FP_COLON" \
        --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "locate: no apksigner anywhere fails" 1
if [[ -e "$D/out/kemon-phone-0.1.0-android.apk" ]]; then
    report 1 "locate: no asset is produced when apksigner is not found"
else
    report 0 "locate: no asset is produced when apksigner is not found"
fi

# --- Unknown mode / unknown or valueless option fails loudly. -------------------
OUT="$TMP/cli-out.txt"
bash "$SCRIPT" frobnicate > "$OUT" 2>&1
RC=$?
expect_rc "cli: unknown mode fails" 1

# A valueless trailing option must fail, not silently default - bash's `set
# -u` makes the missing "$2" an error, and the script must not swallow it.
D="$TMP/cli-valueless-opt"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/app-release.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
    --out-dir > "$OUT" 2>&1
RC=$?
expect_rc "cli: valueless option fails" 1

D="$TMP/cli-unknown-opt"
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"
mkdir -p "$D/out"; : > "$GHOUT"
write_apk "$D/src/app-release.apk"
GITHUB_OUTPUT="$GHOUT" bash "$SCRIPT" package \
    --version "0.1.0" --apk "$D/src/app-release.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
    --out-dir "$D/out" --bogus "x" > "$OUT" 2>&1
RC=$?
expect_rc "cli: unknown option to package fails" 1
contains "$OUT" "unknown argument"
report $? "cli: failure names the unknown argument"

echo "release-android-test: $PASSED passed, $FAILED failed"
[[ "$FAILED" -eq 0 ]]
