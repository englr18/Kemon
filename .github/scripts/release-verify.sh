#!/usr/bin/env bash
# release-verify.sh - version/notes gate and signing-secret probe for the
# release workflow (.github/workflows/release.yml, issue #32 / W1).
#
# Modes:
#   verify  Tag/manifest equality plus the release-notes gate. Run by the
#           verify job, which declares no environment and reads no secret.
#           Emits `version=` and `mode=` job outputs.
#   probe   Signing-secret presence check. Run only by the placeholder
#           Android job, which declares the `release` environment. Prints
#           names only - never a value, never a length.
#
# Version shapes: strict X.Y.Z, no leading zeros, minor and patch below 100
# (the Android versionCode scheme major*10000 + minor*100 + patch, A4/#41).
set -uo pipefail

fail() { echo "release-verify: error: $*" >&2; exit 1; }

is_valid_version() { # X.Y.Z, no leading zeros, minor/patch < 100
    local v="$1"
    [[ "$v" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]] || return 1
    local minor="${v#*.}"; minor="${minor%%.*}"
    local patch="${v##*.}"
    (( 10#$minor < 100 && 10#$patch < 100 ))
}

cargo_version() { # first `version = "..."` after the [package] header
    awk '
        /^\[package\]/ { in_pkg = 1; next }
        /^\[/ { if (in_pkg) exit }
        in_pkg && /^[[:space:]]*version[[:space:]]*=/ {
            line = $0
            sub(/^[^"]*"/, "", line); sub(/".*$/, "", line)
            print line; exit
        }
    ' "$1"
}

gradle_version() { # first uncommented versionName assignment
    grep -E '^[[:space:]]*versionName[[:space:]]*=' "$1" | head -n 1 \
        | sed -E 's/.*"([^"]*)".*/\1/'
}

cmd_verify() {
    local tag="" cargo="" gradle="" notes_dir=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --tag)       tag="$2"; shift 2 ;;
            --cargo)     cargo="$2"; shift 2 ;;
            --gradle)    gradle="$2"; shift 2 ;;
            --notes-dir) notes_dir="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$cargo" ]]     || fail "--cargo is required"
    [[ -n "$gradle" ]]    || fail "--gradle is required"
    [[ -n "$notes_dir" ]] || fail "--notes-dir is required"
    [[ -f "$cargo" ]]     || fail "agent manifest not found: $cargo"
    [[ -f "$gradle" ]]    || fail "app build file not found: $gradle"

    local cargo_v gradle_v
    cargo_v="$(cargo_version "$cargo")"
    gradle_v="$(gradle_version "$gradle")"
    [[ -n "$cargo_v" ]]  || fail "no version found in [package] of $cargo"
    [[ -n "$gradle_v" ]] || fail "no versionName found in $gradle"
    is_valid_version "$cargo_v" \
        || fail "agent/Cargo.toml version '$cargo_v' is not a valid X.Y.Z version (no leading zeros; minor/patch < 100)"
    is_valid_version "$gradle_v" \
        || fail "app versionName '$gradle_v' is not a valid X.Y.Z version (no leading zeros; minor/patch < 100)"

    local mode version
    if [[ -n "$tag" ]]; then
        # Tag shape first, so a malformed tag is named as such rather than
        # surfacing as a confusing equality mismatch.
        [[ "$tag" =~ ^v ]] || fail "tag '$tag' is not a vX.Y.Z tag"
        version="${tag#v}"
        is_valid_version "$version" \
            || fail "tag '$tag' is not a strict vX.Y.Z tag (no leading zeros; no suffixes like -rc1)"
        mode="release"
        [[ "$version" == "$cargo_v" ]] \
            || fail "tag version '$version' != agent/Cargo.toml version '$cargo_v'"
        [[ "$cargo_v" == "$gradle_v" ]] \
            || fail "agent/Cargo.toml version '$cargo_v' != app versionName '$gradle_v'"
    else
        mode="dry-run"
        version="$cargo_v"
        [[ "$cargo_v" == "$gradle_v" ]] \
            || fail "agent/Cargo.toml version '$cargo_v' != app versionName '$gradle_v'"
    fi

    local notes_file="$notes_dir/v$version.md" notes_state
    if [[ -f "$notes_file" ]]; then
        notes_state="present"
    else
        notes_state="absent"
    fi
    if [[ "$mode" == "release" && "$notes_state" == "absent" ]]; then
        fail "release notes file missing: $notes_file (required for a tag release; dry-run mode only reports it)"
    fi

    {
        echo "### Release verify ($mode)"
        echo ""
        echo "- Version: \`$version\`"
        echo "- agent/Cargo.toml: \`$cargo_v\`"
        echo "- app versionName: \`$gradle_v\`"
        echo "- Release notes \`docs/releases/v$version.md\`: **$notes_state**"
    } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"

    if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
        {
            echo "version=$version"
            echo "mode=$mode"
        } >> "$GITHUB_OUTPUT"
    fi
    echo "release-verify: $mode OK - version $version ($cargo_v == $gradle_v), notes $notes_state"
}

cmd_probe() {
    local missing=()
    [[ -n "${KEMON_RELEASE_KEYSTORE_BASE64:-}" ]] \
        || missing+=("KEMON_RELEASE_KEYSTORE_BASE64")
    [[ -n "${KEMON_RELEASE_KEYSTORE_PASSWORD:-}" ]] \
        || missing+=("KEMON_RELEASE_KEYSTORE_PASSWORD")
    if [[ "${#missing[@]}" -gt 0 ]]; then
        local name
        for name in "${missing[@]}"; do
            echo "release-verify: error: required signing secret $name is missing or empty in the 'release' environment (see issue #30)" >&2
        done
        exit 1
    fi
    echo "release-verify: signing secrets present in the 'release' environment"
}

case "${1:-}" in
    verify) shift; cmd_verify "$@" ;;
    probe)  shift; cmd_probe "$@" ;;
    *) fail "usage: $0 <verify|probe> ..." ;;
esac
