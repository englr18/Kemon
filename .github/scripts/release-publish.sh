#!/usr/bin/env bash
# release-publish.sh - release-job assembly for the release workflow
# (.github/workflows/release.yml, issue #36 / W5).
#
# Modes:
#   assemble     Assert the exact three downloaded build assets in --dir,
#                generate and verify kemon-{version}-sha256sums.txt over
#                them, re-verify the APK fingerprint, and write the release
#                body (--notes + appended asset table/checksum snippet) to
#                --body-out. Emits checksums_name= as a job output.
#   verify-apk   Standalone apksigner fingerprint proof on one APK (the same
#                checks as #37's packaging proof, re-run here on the
#                assembled copy - defense in depth).
#
# The release job is the only contents: write job. It downloads the three
# build artifacts, runs assemble, then either publishes the Release
# (draft create + asset assertion + publish, release mode) or uploads the
# four files as dry-run artifacts (dry-run mode).
set -uo pipefail

fail() { echo "release-publish: error: $*" >&2; exit 1; }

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

# locate_apksigner <explicit-path>: same location order as release-android.sh
# (see that script for the rationale): explicit override, else newest under
# $ANDROID_HOME/build-tools (or $ANDROID_SDK_ROOT), else PATH. No candidate
# fails closed - the fingerprint check is never silently skipped.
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

# printed_digests <apksigner> <apk>: normalized SHA-256 digests apksigner
# prints (one per signer), one per line. Returns 1 when apksigner itself
# fails or prints no digest; callers turn either into a failure.
printed_digests() {
    local apksigner="$1" apk="$2" out
    out="$("$apksigner" verify --print-certs "$apk" 2>&1)" || return 1
    printf '%s\n' "$out" \
        | sed -n 's/.*certificate SHA-256 digest:[[:space:]]*\([^[:space:]]*\).*/\1/p' \
        | while IFS= read -r d; do normalize_fingerprint "$d"; echo; done
}

# assert_fingerprint <apksigner> <apk> <expected-normalized>: fail (return 1,
# no exit) on apksigner failure, no/duplicate digest lines, or mismatch.
assert_fingerprint() {
    local apksigner="$1" apk="$2" expected="$3"
    local digests count actual
    if ! digests="$(printed_digests "$apksigner" "$apk")"; then
        echo "release-publish: error: apksigner verify --print-certs failed on $apk (an unsigned APK fails verification)" >&2
        return 1
    fi
    if [[ -z "$digests" ]]; then
        echo "release-publish: error: apksigner printed no SHA-256 certificate digest for $apk; refusing to pass vacuously" >&2
        return 1
    fi
    count="$(printf '%s\n' "$digests" | wc -l)"
    if [[ "$count" -ne 1 ]]; then
        echo "release-publish: error: $apk has $count signers; expected exactly one (the release key)" >&2
        return 1
    fi
    actual="$digests"
    if [[ "$actual" != "$expected" ]]; then
        echo "release-publish: error: certificate SHA-256 fingerprint mismatch for $apk: expected $expected, apksigner printed $actual (unsigned, debug-signed, or wrong-key builds fail here)" >&2
        return 1
    fi
    echo "release-publish: fingerprint OK - $apk is signed with the expected release certificate ($actual)"
    return 0
}

# resolve_apksigner <explicit>: locate or fail (the locate subshell's exit
# does not propagate out of the command substitution, so guard explicitly).
resolve_apksigner() {
    local apksigner
    apksigner="$(locate_apksigner "$1")" || fail "apksigner location failed"
    [[ -n "$apksigner" ]] || fail "apksigner location returned nothing; refusing to skip the fingerprint check"
    printf '%s\n' "$apksigner"
}

cmd_verify_apk() {
    local apk="" expected_raw="" apksigner_arg=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --apk)                  apk="$2"; shift 2 ;;
            --expected-fingerprint) expected_raw="$2"; shift 2 ;;
            --apksigner)            apksigner_arg="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$apk" ]]          || fail "--apk is required"
    [[ -n "$expected_raw" ]] || fail "--expected-fingerprint is required"
    is_valid_fingerprint "$expected_raw" \
        || fail "expected fingerprint '$expected_raw' is not a SHA-256 digest (64 hex digits, colons optional)"
    [[ -f "$apk" ]] || fail "APK not found: $apk"
    local expected apksigner
    expected="$(normalize_fingerprint "$expected_raw")"
    # resolve_apksigner fails inside the command substitution, so it exits
    # only that subshell; guard explicitly (same idiom as release-android.sh).
    apksigner="$(resolve_apksigner "$apksigner_arg")" || fail "apksigner location failed"
    [[ -n "$apksigner" ]] || fail "apksigner location returned nothing; refusing to skip the fingerprint check"
    echo "release-publish: using apksigner: $apksigner"
    assert_fingerprint "$apksigner" "$apk" "$expected" || exit 1
    echo "release-publish: verify-apk OK - $apk"
}

cmd_assemble() {
    local version="" dir="" apk="" expected_raw="" apksigner_arg="" notes="" body_out=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --version)              version="$2"; shift 2 ;;
            --dir)                  dir="$2"; shift 2 ;;
            --apk)                  apk="$2"; shift 2 ;;
            --expected-fingerprint) expected_raw="$2"; shift 2 ;;
            --apksigner)            apksigner_arg="$2"; shift 2 ;;
            --notes)                notes="$2"; shift 2 ;;
            --body-out)             body_out="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$version" ]]      || fail "--version is required"
    [[ -n "$dir" ]]          || fail "--dir is required"
    [[ -n "$apk" ]]          || fail "--apk is required"
    [[ -n "$expected_raw" ]] || fail "--expected-fingerprint is required"
    [[ -n "$notes" ]]        || fail "--notes is required"
    [[ -n "$body_out" ]]     || fail "--body-out is required"
    is_valid_version "$version" \
        || fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    is_valid_fingerprint "$expected_raw" \
        || fail "expected fingerprint '$expected_raw' is not a SHA-256 digest (64 hex digits, colons optional)"
    [[ -d "$dir" ]]  || fail "assets directory not found: $dir"
    [[ -f "$apk" ]]  || fail "APK not found: $apk"
    [[ -f "$notes" ]] || fail "release notes not found: $notes"

    # --- Exact asset-set assertion (BEFORE any output file is written). ---
    # The three build assets must be present under their exact generated
    # names, and nothing else may sit in the directory: a missing or extra
    # file fails here, before any Release can exist.
    local win="kemon-agent-${version}-windows-x86_64.exe"
    local linux="kemon-agent-${version}-linux-x86_64.tar.gz"
    local apk_name="kemon-phone-${version}-android.apk"
    local sums_name="kemon-${version}-sha256sums.txt"
    local expected="$win $linux $apk_name"

    local names=() entries=() entry
    while IFS= read -r entry; do
        entries+=("$entry")
        names+=("$(basename "$entry")")
    done < <(find "$dir" -mindepth 1 -maxdepth 1 -print | LC_ALL=C sort)
    [[ "${#entries[@]}" -eq 3 ]] \
        || fail "asset set mismatch in $dir: expected exactly 3 files ($expected), found ${#entries[@]}: ${names[*]:-<none>}"
    local n
    for n in "${names[@]}"; do
        case " $expected " in
            *" $n "*) ;;
            *) fail "asset set mismatch in $dir: unexpected file '$n' (expected exactly: $expected)" ;;
        esac
    done
    # Regular files only (a nested directory is an extra entry, above).
    for entry in "${entries[@]}"; do
        [[ -f "$entry" ]] \
            || fail "asset set mismatch in $dir: '$entry' is not a regular file"
    done
    # The assembled APK is one of the three (its exact name is in the set).
    [[ "$(basename "$apk")" == "$apk_name" ]] \
        || fail "--apk '$apk' is not the expected asset name $apk_name"

    # --- Checksums: generate, then verify against the assembled assets. ---
    local tmp="$dir/.${sums_name}.tmp"
    ( cd "$dir" && sha256sum -- "$win" "$linux" "$apk_name" ) > "$tmp" \
        || { rm -f "$tmp"; fail "sha256sum failed while generating $sums_name"; }
    # Normalize to the spec's exact format - lowercase hex, two spaces, name:
    # Git-Bash on Windows marks binaries with " *name" instead of "  name"
    # (the release job runs on Linux, where this is a no-op, but the format
    # must not depend on which sha256sum produced it).
    local norm="$tmp.norm"
    sed -E 's/^([0-9a-f]{64}) \*/\1  /' "$tmp" > "$norm" \
        && mv "$norm" "$tmp" \
        || { rm -f "$tmp" "$norm"; fail "cannot normalize $sums_name to the two-space format"; }
    # `sha256sum -c` re-hashes the actual files and compares every line:
    # a stale or truncated sums file fails here instead of publishing.
    ( cd "$dir" && sha256sum -c "$(basename "$tmp")" ) >/dev/null \
        || { rm -f "$tmp"; fail "generated $sums_name does not verify against the assembled assets"; }
    mv "$tmp" "$dir/$sums_name" \
        || { rm -f "$tmp"; fail "cannot move $sums_name into place in $dir"; }

    # --- Re-verify the APK fingerprint (defense in depth on top of W4). ---
    local expected_fp apksigner
    expected_fp="$(normalize_fingerprint "$expected_raw")"
    # resolve_apksigner fails inside the command substitution, so it exits
    # only that subshell; guard explicitly (same idiom as release-android.sh).
    apksigner="$(resolve_apksigner "$apksigner_arg")" || { rm -f "$dir/$sums_name"; fail "apksigner location failed; removed $dir/$sums_name"; }
    [[ -n "$apksigner" ]] || { rm -f "$dir/$sums_name"; fail "apksigner location returned nothing; refusing to skip the fingerprint check; removed $dir/$sums_name"; }
    echo "release-publish: using apksigner: $apksigner"
    if ! assert_fingerprint "$apksigner" "$apk" "$expected_fp"; then
        rm -f "$dir/$sums_name"
        fail "APK fingerprint re-verification failed; removed $dir/$sums_name"
    fi

    # --- Release body: notes verbatim + appended asset table + snippet. ---
    local body_tmp="${body_out}.tmp"
    {
        cat "$notes"
        printf '\n\n## Assets\n\n'
        printf '| File | SHA-256 |\n'
        printf '| --- | --- |\n'
        # The sums file lists the three binaries; its own row shows its sum.
        # Default IFS (whitespace, collapsed) splits "<hex>  <name>" into two
        # fields; filenames here contain no spaces (asserted asset names).
        while read -r sum name; do
            [[ -n "$sum" ]] || continue
            printf '| `%s` | `%s` |\n' "$name" "$sum"
        done < "$dir/$sums_name"
        printf '| `%s` | (lists the three binaries above) |\n' "$sums_name"
        printf '\nVerify a download in the directory containing the file and `kemon-%s-sha256sums.txt`:\n\n' "$version"
        printf '```sh\n'
        printf 'sha256sum -c %s\n' "$sums_name"
        printf '```\n'
    } > "$body_tmp" || { rm -f "$body_tmp"; fail "cannot write release body to $body_out"; }
    mv "$body_tmp" "$body_out" || { rm -f "$body_tmp"; fail "cannot move release body into place: $body_out"; }

    if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
        echo "checksums_name=$sums_name" >> "$GITHUB_OUTPUT"
    fi
    echo "release-publish: assemble OK - $sums_name generated and verified, $apk_name fingerprint re-verified, body written to $body_out"
}

case "${1:-}" in
    assemble)    shift; cmd_assemble "$@" ;;
    verify-apk)  shift; cmd_verify_apk "$@" ;;
    *) fail "usage: $0 <assemble|verify-apk> ..." ;;
esac
