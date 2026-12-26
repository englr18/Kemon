#!/usr/bin/env bash
# Test harness for release-publish.sh (issue #36 / W5).
#
# Exercises assemble + verify-apk against fixture assets and a stub apksigner
# (the same stub seam as release-android-test.sh). Fixture bytes are fixed
# literals, and so are their expected SHA-256 sums (echo '<bytes>' | sha256sum
# on the runner); the harness never computes an expected sum the way the
# script does.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/release-publish.sh"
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

# --- Stub apksigner (same shape as release-android-test.sh) ----------------------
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

# Stub sha256sum for the binary-marker case (C2): a wrapper on PATH only
# when STUB_SHA256SUM=1; it rewrites the text marker "  name" to the binary
# marker " *name" on generated output, and passes -c through untouched.
cat > "$STUBBIN/sha256sum" <<'EOF'
#!/usr/bin/env bash
REAL_SUM="$(command -v sha256sum.real 2>/dev/null || true)"
if [[ -z "$REAL_SUM" ]]; then
    for d in /usr/bin /bin; do
        [[ -x "$d/sha256sum" ]] && REAL_SUM="$d/sha256sum" && break
    done
fi
if [[ "${STUB_SHA256SUM:-0}" == "1" ]]; then
    args=("$@")
    for a in "${args[@]}"; do
        [[ "$a" == "-c" || "$a" == "--check" ]] && exec "$REAL_SUM" "$@"
    done
    "$REAL_SUM" "$@" | sed -E 's/^([0-9a-f]{64})  /\1 */'
    exit ${PIPESTATUS[0]}
fi
exec "$REAL_SUM" "$@"
EOF
chmod +x "$STUBBIN/sha256sum"

# Real expected fingerprint shape (public, per issue #42); stub prints the
# same digest lower-case without colons, as real apksigner does.
GOOD_FP_COLON="FD:77:57:06:FD:A6:85:D8:E4:F8:6D:9B:A2:FC:D7:81:6C:BA:CD:9C:58:94:C7:B9:B9:E1:A2:74:35:24:80:44"
GOOD_FP_PLAIN="fd775706fda685d8e4f86d9ba2fcd7816cbacd9c5894c7b9b9e1a27435248044"
WRONG_FP="00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

# Fixture bytes and their independently-known SHA-256 sums:
#   windows fixture -> 74e0cb569e95b05ae2cb4bdda89f2e8d8a731899d0fb07201d4a06476751cef2
#   linux fixture   -> c7a1aa92b98cc9309be476f4dccc34c43cd7c127349ada91b84bf9c440ae6173
#   apk fixture     -> 8039e3f6a43efebb45d3691505ef3dd8c20167a64b7195606d0ccad6b6fe8445
#
# A stub `sha256sum` (STUB_SHA256SUM=1) emits the binary marker ` *name`
# like Git-Bash on Windows, so the two-space normalization in the script is
# exercised here even though the Linux release job's sha256sum needs it not.
WIN_SUM="74e0cb569e95b05ae2cb4bdda89f2e8d8a731899d0fb07201d4a06476751cef2"
LINUX_SUM="c7a1aa92b98cc9309be476f4dccc34c43cd7c127349ada91b84bf9c440ae6173"
APK_SUM="8039e3f6a43efebb45d3691505ef3dd8c20167a64b7195606d0ccad6b6fe8445"

# seed_assets <dir> <version>: writes the three fixture assets.
seed_assets() {
    local dir="$1" v="$2"
    mkdir -p "$dir"
    printf 'windows fixture\n' > "$dir/kemon-agent-${v}-windows-x86_64.exe"
    printf 'linux fixture\n'   > "$dir/kemon-agent-${v}-linux-x86_64.tar.gz"
    printf 'apk fixture\n'     > "$dir/kemon-phone-${v}-android.apk"
}

# run_assemble <dir> <version> <stub-fp> [stub-fail] [stub-two]
# Assumes notes at $dir/notes/v<version>.md.
run_assemble() {
    local dir="$1" v="$2" stub_fp="$3" fail="${4:-0}" two="${5:-0}"
    OUT="$dir/out.txt"; GHOUT="$dir/github-output.txt"
    : > "$GHOUT"
    STUB_FP="$stub_fp" STUB_FAIL="$fail" STUB_TWO="$two" GITHUB_OUTPUT="$GHOUT" \
        bash "$SCRIPT" assemble \
            --version "$v" \
            --dir "$dir/assets" \
            --apk "$dir/assets/kemon-phone-${v}-android.apk" \
            --expected-fingerprint "$GOOD_FP_COLON" \
            --apksigner "$STUB" \
            --notes "$dir/notes/v${v}.md" \
            --body-out "$dir/body.md" > "$OUT" 2>&1
    RC=$?
}

# setup_case <name> <version> : assets dir + notes file with sentinel content.
setup_case() {
    local name="$1" v="$2"
    D="$TMP/$name"
    mkdir -p "$D/assets" "$D/notes"
    seed_assets "$D/assets" "$v"
    printf '# Kemon v%s\n\nNotes sentinel.\n' "$v" > "$D/notes/v${v}.md"
}

# --- Happy path: exact set, sums file, body, no temp files left. -----------------
setup_case happy 0.1.0
run_assemble "$D" "0.1.0" "$GOOD_FP_PLAIN"
expect_rc "assemble: exact three assets pass" 0

SUMS="$D/assets/kemon-0.1.0-sha256sums.txt"
if [[ -f "$SUMS" ]]; then report 0 "assemble: sums file generated"; else report 1 "assemble: sums file generated"; fi
printf '%s  %s\n%s  %s\n%s  %s\n' \
    "$WIN_SUM" "kemon-agent-0.1.0-windows-x86_64.exe" \
    "$LINUX_SUM" "kemon-agent-0.1.0-linux-x86_64.tar.gz" \
    "$APK_SUM" "kemon-phone-0.1.0-android.apk" > "$TMP/expected-sums.txt"
if [[ -f "$SUMS" ]] && cmp -s "$SUMS" "$TMP/expected-sums.txt"; then
    report 0 "assemble: sums are the independent literals, two spaces, ordered"
else
    report 1 "assemble: sums are the independent literals, two spaces, ordered"
    [[ -f "$SUMS" ]] && { echo "--- got:"; cat "$SUMS"; echo "--- want:"; cat "$TMP/expected-sums.txt"; }
fi

BODY="$D/body.md"
contains "$BODY" "Notes sentinel."; report $? "assemble: body keeps the notes verbatim"
contains "$BODY" "| \`kemon-agent-0.1.0-windows-x86_64.exe\` |" ; report $? "assemble: body asset table lists the Windows exe"
contains "$BODY" "| \`kemon-agent-0.1.0-linux-x86_64.tar.gz\` |" ; report $? "assemble: body asset table lists the Linux tarball"
contains "$BODY" "| \`kemon-phone-0.1.0-android.apk\` |" ; report $? "assemble: body asset table lists the APK"
contains "$BODY" "| \`kemon-0.1.0-sha256sums.txt\` |" ; report $? "assemble: body asset table lists the sums file"
contains "$BODY" "$WIN_SUM"; report $? "assemble: body shows the Windows sum"
contains "$BODY" "$LINUX_SUM"; report $? "assemble: body shows the Linux sum"
contains "$BODY" "$APK_SUM"; report $? "assemble: body shows the APK sum"
contains "$BODY" "sha256sum -c kemon-0.1.0-sha256sums.txt"; report $? "assemble: body shows the verify snippet"
contains "$GHOUT" "checksums_name=kemon-0.1.0-sha256sums.txt"; report $? "assemble: checksums_name emitted as job output"

# Exactly four regular files in the assembled dir - nothing else (no .tmp).
COUNT="$(find "$D/assets" -maxdepth 1 -type f | wc -l)"
[[ "$COUNT" -eq 4 ]]; report $? "assemble: exactly four files after assembly (count=$COUNT)"

# --- Binary-marker sha256sum output is normalized to two spaces. ----------------
setup_case binary-marker 0.1.0
OUT="$D/out.txt"; GHOUT="$D/github-output.txt"; : > "$GHOUT"
STUB_SHA256SUM=1 PATH="$STUBBIN:$PATH" STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$GHOUT" \
    bash "$SCRIPT" assemble \
        --version "0.1.0" \
        --dir "$D/assets" \
        --apk "$D/assets/kemon-phone-0.1.0-android.apk" \
        --expected-fingerprint "$GOOD_FP_COLON" \
        --apksigner "$STUB" \
        --notes "$D/notes/v0.1.0.md" \
        --body-out "$D/body.md" > "$OUT" 2>&1
RC=$?; expect_rc "assemble: binary-marker sha256sum output still passes" 0
SUMS="$D/assets/kemon-0.1.0-sha256sums.txt"
if [[ -f "$SUMS" ]] && cmp -s "$SUMS" "$TMP/expected-sums.txt"; then
    report 0 "assemble: binary-marker output normalized to two spaces"
else
    report 1 "assemble: binary-marker output normalized to two spaces"
    [[ -f "$SUMS" ]] && { echo "--- got:"; cat "$SUMS"; }
fi

# --- Missing / extra / wrong-version assets fail before any sums file. -----------
for CASE in missing-windows missing-linux missing-apk extra-file wrong-version; do
    setup_case "$CASE" 0.1.0
    case "$CASE" in
        missing-windows) rm "$D/assets/kemon-agent-0.1.0-windows-x86_64.exe" ;;
        missing-linux)   rm "$D/assets/kemon-agent-0.1.0-linux-x86_64.tar.gz" ;;
        missing-apk)     rm "$D/assets/kemon-phone-0.1.0-android.apk" ;;
        extra-file)      printf 'surprise\n' > "$D/assets/surprise.txt" ;;
        wrong-version)   mv "$D/assets/kemon-agent-0.1.0-windows-x86_64.exe" "$D/assets/kemon-agent-9.9.9-windows-x86_64.exe" ;;
    esac
    run_assemble "$D" "0.1.0" "$GOOD_FP_PLAIN"
    expect_rc "assemble: $CASE fails" 1
    if [[ -e "$D/assets/kemon-0.1.0-sha256sums.txt" ]]; then
        report 1 "assemble: $CASE writes no sums file"
    else
        report 0 "assemble: $CASE writes no sums file"
    fi
    if [[ -e "$D/body.md" ]]; then
        report 1 "assemble: $CASE writes no body file"
    else
        report 0 "assemble: $CASE writes no body file"
    fi
done

# A subdirectory in the assets dir is also an extra entry.
setup_case subdir-extra 0.1.0
mkdir -p "$D/assets/nested"
run_assemble "$D" "0.1.0" "$GOOD_FP_PLAIN"
expect_rc "assemble: nested subdirectory fails" 1

# --- APK fingerprint re-verification failures. ------------------------------------
setup_case fp-mismatch 0.1.0
run_assemble "$D" "0.1.0" "$WRONG_FP"
expect_rc "assemble: wrong APK fingerprint fails" 1
contains "$OUT" "$WRONG_FP"; report $? "assemble: fingerprint failure names the actual digest"
if [[ -e "$D/assets/kemon-0.1.0-sha256sums.txt" ]]; then
    report 1 "assemble: wrong fingerprint leaves no sums file"
else
    report 0 "assemble: wrong fingerprint leaves no sums file"
fi

setup_case fp-verify-fails 0.1.0
run_assemble "$D" "0.1.0" "$GOOD_FP_PLAIN" 1
expect_rc "assemble: apksigner failure fails" 1

setup_case fp-two-signers 0.1.0
run_assemble "$D" "0.1.0" "$GOOD_FP_PLAIN" 0 1
expect_rc "assemble: two signers fail" 1

setup_case fp-no-digest 0.1.0
run_assemble "$D" "0.1.0" ""
expect_rc "assemble: missing digest line fails" 1

# --- verify-apk mode (standalone, same seam as release-android.sh). ---------------
run_verify_apk() { # <apk> <stub-fp> [stub-fail] [stub-two]
    local apk="$1" stub_fp="$2" fail="${3:-0}" two="${4:-0}"
    OUT="$TMP/verify-apk-out.txt"
    STUB_FP="$stub_fp" STUB_FAIL="$fail" STUB_TWO="$two" \
        bash "$SCRIPT" verify-apk \
            --apk "$apk" \
            --expected-fingerprint "$GOOD_FP_COLON" \
            --apksigner "$STUB" > "$OUT" 2>&1
    RC=$?
}

APK="$TMP/verify-apk.apk"; printf 'apk fixture\n' > "$APK"
run_verify_apk "$APK" "$GOOD_FP_PLAIN"
expect_rc "verify-apk: matching fingerprint passes" 0
run_verify_apk "$APK" "$WRONG_FP"
expect_rc "verify-apk: mismatched fingerprint fails" 1
run_verify_apk "$APK" "$GOOD_FP_PLAIN" 1
expect_rc "verify-apk: apksigner failure fails" 1
run_verify_apk "$APK" "$GOOD_FP_PLAIN" 0 1
expect_rc "verify-apk: two signers fail" 1

OUT="$TMP/verify-apk-missing.txt"
STUB_FP="$GOOD_FP_PLAIN" bash "$SCRIPT" verify-apk \
    --apk "$TMP/no-such.apk" \
    --expected-fingerprint "$GOOD_FP_COLON" \
    --apksigner "$STUB" > "$OUT" 2>&1
RC=$?; expect_rc "verify-apk: missing APK fails" 1

# --- Malformed --version fails closed (both modes share the validator). -----------
for V in "" "1.0" "v1.0.0" "01.0.0" "1.100.0" "../evil"; do
    setup_case "bad-version" 0.1.0
    run_assemble "$D" "$V" "$GOOD_FP_PLAIN"
    expect_rc "inputs: malformed version '${V:-<empty>}' fails" 1
done

# --- Unknown mode / option fails loudly. -------------------------------------------
OUT="$TMP/cli-out.txt"
bash "$SCRIPT" frobnicate > "$OUT" 2>&1; RC=$?
expect_rc "cli: unknown mode fails" 1

setup_case cli-bogus 0.1.0
OUT="$D/out.txt"
STUB_FP="$GOOD_FP_PLAIN" GITHUB_OUTPUT="$D/github-output.txt" \
    bash "$SCRIPT" assemble \
        --version "0.1.0" --dir "$D/assets" \
        --apk "$D/assets/kemon-phone-0.1.0-android.apk" \
        --expected-fingerprint "$GOOD_FP_COLON" --apksigner "$STUB" \
        --notes "$D/notes/v0.1.0.md" --body-out "$D/body.md" --bogus "x" > "$OUT" 2>&1
RC=$?; expect_rc "cli: unknown option fails" 1
contains "$OUT" "unknown argument"; report $? "cli: failure names the unknown argument"

echo "release-publish-test: $PASSED passed, $FAILED failed"
[[ "$FAILED" -eq 0 ]]
