#!/usr/bin/env bash
# release-android.sh - Android asset packaging for the release workflow
# (.github/workflows/release.yml, issue #37 / W4).
#
# Modes:
#   package   Fingerprint proof, then copy the built APK to
#             dist/kemon-phone-{version}-android.apk.
#
# Signing happens in Gradle (issue #41): app/build.gradle.kts decodes
# KEMON_RELEASE_KEYSTORE_BASE64 to a temp file under build/ and reads
# KEMON_RELEASE_KEYSTORE_PASSWORD, and assembleRelease fails closed when
# either is missing - so this job never decodes a keystore and never sees
# the secrets beyond the Gradle step's environment.
#
# Fingerprint proof (proven from the APK, never asserted):
#   apksigner is NOT on the ubuntu-latest runner PATH (verified by a first
#   dry run, issue #37), so it is located under $ANDROID_HOME/build-tools/
#   (newest version directory wins; override with --apksigner). The script
#   runs `apksigner verify --print-certs` on the built APK and on the
#   renamed copy, parses the single "certificate SHA-256 digest" line, and
#   requires it to equal --expected-fingerprint after normalizing both
#   (strip colons/whitespace, lower-case). apksigner failing, zero or
#   multiple digest lines, a missing apksigner, or any mismatch fails the
#   job before anything is shipped - an unsigned or debug-signed build
#   (a different cert, hence a different digest) can never pass.
#
# The renamed copy is re-verified so the proof binds the exact bytes that
# ship, not just the build output they were copied from. The source APK is
# copied, never moved.
#
# The fingerprint is public information (committed in the workflow;
# publishing it in the README is A5/README work, issue #42) - never a secret.
set -uo pipefail
# No `set -e`: every failure path is explicit (fail() below, or a `|| fail`
# guard), matching the neighbouring scripts - adding -e would change the
# semantics of the `[[ ... ]] && ...` idioms used to scan candidates.

fail() { echo "release-android: error: $*" >&2; exit 1; }

is_valid_version() { # X.Y.Z, no leading zeros, minor/patch < 100 (same as release-verify.sh)
    local v="$1"
    [[ "$v" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]] || return 1
    local minor="${v#*.}"; minor="${minor%%.*}"
    local patch="${v##*.}"
    (( 10#$minor < 100 && 10#$patch < 100 ))
}

normalize_fingerprint() { # strip colons/whitespace, lower-case
    local fp="$1"
    fp="${fp//:/}"
    fp="${fp//[[:space:]]/}"
    printf '%s' "$fp" | tr '[:upper:]' '[:lower:]'
}

is_valid_fingerprint() { # exactly 64 hex digits after normalization
    local fp
    fp="$(normalize_fingerprint "$1")"
    [[ "$fp" =~ ^[0-9a-f]{64}$ ]]
}

# locate_apksigner <explicit-path>: prints the apksigner to use, or fails.
# Order: The explicit --apksigner override (must exist and be executable);
# then the newest apksigner under $ANDROID_HOME/build-tools/, or
# $ANDROID_SDK_ROOT/build-tools/; then PATH. Never guesses silently: no
# candidate means failure, not a skipped check.
locate_apksigner() {
    local explicit="$1"
    if [[ -n "$explicit" ]]; then
        [[ -x "$explicit" ]] \
            || fail "apksigner not found or not executable: $explicit (passed via --apksigner)"
        printf '%s\n' "$explicit"
        return 0
    fi
    local sdk_root=""
    if [[ -n "${ANDROID_HOME:-}" ]]; then
        sdk_root="$ANDROID_HOME"
    elif [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
        sdk_root="$ANDROID_SDK_ROOT"
    fi
    if [[ -n "$sdk_root" ]]; then
        local tools_dir="$sdk_root/build-tools"
        if [[ -d "$tools_dir" ]]; then
            local candidate best=""
            # Newest version directory wins: sort -V orders 35.0.0 < 36.0.0
            # (and any 36.0.0-rc1-style suffix) numerically, not lexically.
            while IFS= read -r candidate; do
                [[ -x "$candidate" ]] && best="$candidate"
            done < <(compgen -G "$tools_dir/*/apksigner" 2>/dev/null \
                | LC_ALL=C sort -V)
            if [[ -n "$best" ]]; then
                printf '%s\n' "$best"
                return 0
            fi
        fi
    fi
    if command -v apksigner >/dev/null 2>&1; then
        command -v apksigner
        return 0
    fi
    fail "apksigner not found: set ANDROID_HOME (build-tools/) or pass --apksigner; refusing to skip the fingerprint check"
}

# printed_digests <apksigner> <apk>: the normalized SHA-256 digests apksigner
# prints (one per signer), one per line. Returns 1 (no exit, no message)
# when apksigner itself fails - an unsigned APK makes `verify` exit
# non-zero - or when it prints no digest at all; callers turn either into a
# job failure with context. Refusing to pass vacuously lives in the caller.
printed_digests() {
    local apksigner="$1" apk="$2" out
    out="$("$apksigner" verify --print-certs "$apk" 2>&1)" || return 1
    printf '%s\n' "$out" \
        | sed -n 's/.*certificate SHA-256 digest:[[:space:]]*\([^[:space:]]*\).*/\1/p' \
        | while IFS= read -r d; do normalize_fingerprint "$d"; echo; done
}

# assert_fingerprint <apksigner> <apk> <expected-normalized>
# Prints the reason and returns 1 on any failure; never exits, so callers
# decide what a failure leaves behind (cmd_package removes the copy it
# just wrote when the post-copy proof fails).
assert_fingerprint() {
    local apksigner="$1" apk="$2" expected="$3"
    local digests count actual
    if ! digests="$(printed_digests "$apksigner" "$apk")"; then
        echo "release-android: error: apksigner verify --print-certs failed on $apk (an unsigned APK fails verification)" >&2
        return 1
    fi
    if [[ -z "$digests" ]]; then
        echo "release-android: error: apksigner printed no SHA-256 certificate digest for $apk; refusing to pass vacuously" >&2
        return 1
    fi
    count="$(printf '%s\n' "$digests" | wc -l)"
    if [[ "$count" -ne 1 ]]; then
        echo "release-android: error: $apk has $count signers; expected exactly one (the release key)" >&2
        return 1
    fi
    actual="$digests"
    if [[ "$actual" != "$expected" ]]; then
        echo "release-android: error: certificate SHA-256 fingerprint mismatch for $apk: expected $expected, apksigner printed $actual (unsigned, debug-signed, or wrong-key builds fail here)" >&2
        return 1
    fi
    echo "release-android: fingerprint OK - $apk is signed with the expected release certificate ($actual)"
    return 0
}

cmd_package() {
    local version="" apk="" expected_raw="" apksigner_arg="" out_dir=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --version)              version="$2"; shift 2 ;;
            --apk)                  apk="$2"; shift 2 ;;
            --expected-fingerprint) expected_raw="$2"; shift 2 ;;
            --apksigner)            apksigner_arg="$2"; shift 2 ;;
            --out-dir)              out_dir="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$version" ]]      || fail "--version is required"
    [[ -n "$apk" ]]          || fail "--apk is required"
    [[ -n "$expected_raw" ]] || fail "--expected-fingerprint is required"
    [[ -n "$out_dir" ]]      || fail "--out-dir is required"
    is_valid_version "$version" \
        || fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    is_valid_fingerprint "$expected_raw" \
        || fail "expected fingerprint '$expected_raw' is not a SHA-256 digest (64 hex digits, colons optional)"
    local expected
    expected="$(normalize_fingerprint "$expected_raw")"
    [[ -f "$apk" ]] || fail "APK not found: $apk"

    # locate_apksigner fails inside the command substitution, so it exits
    # only that subshell and yields an empty result here. Guard explicitly:
    # an empty result must fail loudly, never flow into a vacuous verify.
    local apksigner
    apksigner="$(locate_apksigner "$apksigner_arg")" || fail "apksigner location failed"
    [[ -n "$apksigner" ]] || fail "apksigner location returned nothing; refusing to skip the fingerprint check"
    echo "release-android: using apksigner: $apksigner"

    # Proof on the build output first: a wrong-key APK fails before anything
    # is copied into dist/.
    assert_fingerprint "$apksigner" "$apk" "$expected" || exit 1

    local asset="kemon-phone-${version}-android.apk"
    mkdir -p "$out_dir" || fail "cannot create out directory: $out_dir"
    local dest="$out_dir/$asset"
    cp "$apk" "$dest" || fail "copy failed: $apk -> $dest"
    if ! cmp -s "$apk" "$dest"; then
        rm -f "$dest"
        fail "copied asset does not match the build output: $dest"
    fi

        # Re-prove the exact bytes that ship. On failure the copy is removed,
    # so dist/ never holds an unproven asset (the job fails either way, and
    # the upload step requires success - this keeps the invariant local
    # rather than depending on the workflow's step ordering).
    if ! assert_fingerprint "$apksigner" "$dest" "$expected"; then
        rm -f "$dest"
        fail "post-copy fingerprint proof failed; removed $dest"
    fi

    if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
        echo "asset_name=$asset" >> "$GITHUB_OUTPUT"
    fi
    echo "release-android: package OK - $asset"
}

case "${1:-}" in
    package) shift; cmd_package "$@" ;;
    *) fail "usage: $0 <package> ..." ;;
esac
