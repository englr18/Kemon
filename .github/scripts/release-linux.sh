#!/usr/bin/env bash
# release-linux.sh - Linux asset packaging for the release workflow
# (.github/workflows/release.yml, issue #33 / W2).
#
# Modes:
#   package         Floor checks, staging, tarball creation and the listing
#                   proof, in one step. Runs inside the pinned ubuntu:22.04
#                   container, after `cargo build --release`.
#   verify-tarball  Re-proves an existing tarball standalone: exact file set
#                   under a single top-level directory, exec bits on
#                   kemon-agent and kemon-launch. `package` runs the same
#                   proof on the archive it just wrote.
#
# Floor checks (proven from the binary, never asserted):
#   - glibc: the highest GLIBC_x.y symbol version in `objdump -T` output
#     must be <= 2.35, compared numerically (2.9 < 2.35).
#   - DT_NEEDED allowlist (`objdump -p`): libc.so.6, libm.so.6,
#     libgcc_s.so.1, ld-linux-x86-64.so.2 (the glibc family - the loader is
#     emitted as a NEEDED entry by the linker on this toolchain; proven by
#     dry run 51871862464) plus exactly libxkbcommon.so.0.
#     Anything else - and an empty NEEDED list - fails.
# Any objdump failure, missing source or malformed version fails before a
# tarball is written.
#
# Tarball: kemon-agent-{version}-linux-x86_64.tar.gz holding a single
# top-level directory of the same name with exactly kemon-agent,
# kemon-launch, kemon.desktop, kemon.png (from ic_launcher-playstore.png),
# LICENSE, README.txt and THIRD_PARTY_NOTICES.md (issue #49). Exec bits are
# normalized at staging and then proven from `tar -tvf` of the finished
# archive.
set -uo pipefail

fail() { echo "release-linux: error: $*" >&2; exit 1; }

GLIBC_FLOOR_MAJOR=2
GLIBC_FLOOR_MINOR=35
ALLOWED_NEEDED=(libc.so.6 libm.so.6 libgcc_s.so.1 ld-linux-x86-64.so.2 libxkbcommon.so.0)
EXEC_FILES=(kemon-agent kemon-launch)

is_valid_version() { # X.Y.Z, no leading zeros, minor/patch < 100 (same as release-verify.sh)
    local v="$1"
    [[ "$v" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]] || return 1
    local minor="${v#*.}"; minor="${minor%%.*}"
    local patch="${v##*.}"
    (( 10#$minor < 100 && 10#$patch < 100 ))
}

objdump_out() { # objdump_out <flag> <binary> -> stdout; fails the script on error
    local out
    out="$(objdump "$1" "$2" 2>&1)" \
        || fail "objdump $1 failed on $2: $out"
    printf '%s\n' "$out"
}

glibc_max_version() { # glibc_max_version <binary> -> "X.Y" or empty
    local versions max_major=0 max_minor=-1 v major minor
    versions="$(objdump_out -T "$1" | grep -oE 'GLIBC_[0-9]+\.[0-9]+' | cut -d_ -f2 | sort -u)"
    if [[ -z "$versions" ]]; then
        printf ''
        return 0
    fi
    while IFS= read -r v; do
        major="${v%%.*}"; minor="${v##*.}"
        if (( 10#$major > max_major )) \
           || { (( 10#$major == max_major )) && (( 10#$minor > max_minor )); }; then
            max_major=$((10#$major)); max_minor=$((10#$minor))
        fi
    done <<< "$versions"
    printf '%d.%d' "$max_major" "$max_minor"
}

needed_libs() { # needed_libs <binary> -> one DT_NEEDED soname per line
    objdump_out -p "$1" \
        | sed -n 's/^[[:space:]]*NEEDED[[:space:]]\{1,\}\([^[:space:]]*\).*/\1/p'
}

check_glibc_floor() { # check_glibc_floor <binary>
    local max major minor
    max="$(glibc_max_version "$1")"
    [[ -n "$max" ]] || fail "no GLIBC_* symbol versions found in $1 (objdump -T); refusing to pass vacuously"
    major="${max%%.*}"; minor="${max##*.}"
    if (( 10#$major > GLIBC_FLOOR_MAJOR )) \
       || { (( 10#$major == GLIBC_FLOOR_MAJOR )) && (( 10#$minor > GLIBC_FLOOR_MINOR )); }; then
        fail "glibc floor exceeded: $1 requires GLIBC_$max, above the ${GLIBC_FLOOR_MAJOR}.${GLIBC_FLOOR_MINOR} floor"
    fi
    echo "release-linux: glibc floor OK - highest required GLIBC_$max <= GLIBC_${GLIBC_FLOOR_MAJOR}.${GLIBC_FLOOR_MINOR}"
}

check_needed_allowlist() { # check_needed_allowlist <binary>
    local libs count lib ok allowed
    libs="$(needed_libs "$1")"
    [[ -n "$libs" ]] || fail "no DT_NEEDED entries found in $1 (objdump -p); refusing to pass vacuously"
    count="$(printf '%s\n' "$libs" | wc -l)"
    echo "release-linux: DT_NEEDED ($count): $(printf '%s\n' "$libs" | tr '\n' ' ')"
    while IFS= read -r lib; do
        ok=0
        for allowed in "${ALLOWED_NEEDED[@]}"; do
            if [[ "$lib" == "$allowed" ]]; then ok=1; break; fi
        done
        [[ "$ok" -eq 1 ]] || fail "DT_NEEDED entry '$lib' is outside the allowlist (${ALLOWED_NEEDED[*]})"
    done <<< "$libs"
    echo "release-linux: DT_NEEDED allowlist OK"
}

# verify_tarball_file <tarball> <version>: prints the error and returns 1 on
# failure (never exits), so callers decide what a failure leaves behind -
# `package` removes the tarball it just wrote.
verify_tarball_file() {
    local tarball="$1" version="$2"
    local top="kemon-agent-${version}-linux-x86_64"
    if [[ ! -f "$tarball" ]]; then
        echo "release-linux: error: tarball not found: $tarball" >&2
        return 1
    fi

    local listing expected actual
    listing="$(tar -tzf "$tarball" 2>&1)" \
        || { echo "release-linux: error: cannot list tarball $tarball: $listing" >&2; return 1; }
    actual="$(printf '%s\n' "$listing" | sed 's:/$::' | LC_ALL=C sort)"
    expected="$(printf '%s\n' "$top" "$top/LICENSE" "$top/README.txt" \
        "$top/THIRD_PARTY_NOTICES.md" \
        "$top/kemon-agent" "$top/kemon-launch" "$top/kemon.desktop" \
        "$top/kemon.png" | LC_ALL=C sort)"
    if [[ "$actual" != "$expected" ]]; then
        echo "release-linux: error: tarball $tarball does not hold exactly $top/ plus the seven files (kemon-agent, kemon-launch, kemon.desktop, kemon.png, LICENSE, README.txt, THIRD_PARTY_NOTICES.md)" >&2
        echo "release-linux: tarball contents:" >&2
        printf '%s\n' "$actual" >&2
        return 1
    fi

    # Exec-bit proof from the archive listing itself (`tar -tvf`).
    local verbose f
    verbose="$(tar -tvf "$tarball" 2>&1)" \
        || { echo "release-linux: error: cannot list tarball $tarball: $verbose" >&2; return 1; }
    for f in "${EXEC_FILES[@]}"; do
        if ! printf '%s\n' "$verbose" \
             | awk -v path="$top/$f" \
                 '$NF == path { mode = substr($1, 4, 1); found = 1 } END { exit !(found && (mode == "x" || mode == "s")) }'; then
            echo "release-linux: error: $f lacks the exec bit in $tarball (proven by tar -tvf)" >&2
            return 1
        fi
    done
    echo "release-linux: tarball OK - $top/ holds exactly the seven files; kemon-agent and kemon-launch are executable"
    printf '%s\n' "$verbose"
}

cmd_package() {
    local version="" binary="" launch="" desktop="" readme="" icon="" license_file="" notices_file="" out_dir=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --version) version="$2"; shift 2 ;;
            --binary)  binary="$2"; shift 2 ;;
            --launch)  launch="$2"; shift 2 ;;
            --desktop) desktop="$2"; shift 2 ;;
            --readme)  readme="$2"; shift 2 ;;
            --icon)    icon="$2"; shift 2 ;;
            --license) license_file="$2"; shift 2 ;;
            --notices) notices_file="$2"; shift 2 ;;
            --out-dir) out_dir="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$version" ]]      || fail "--version is required"
    [[ -n "$binary" ]]       || fail "--binary is required"
    [[ -n "$launch" ]]       || fail "--launch is required"
    [[ -n "$desktop" ]]      || fail "--desktop is required"
    [[ -n "$readme" ]]       || fail "--readme is required"
    [[ -n "$icon" ]]         || fail "--icon is required"
    [[ -n "$license_file" ]] || fail "--license is required"
    [[ -n "$notices_file" ]] || fail "--notices is required"
    [[ -n "$out_dir" ]]      || fail "--out-dir is required"
    is_valid_version "$version" \
        || fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    local src
    for src in "$binary" "$launch" "$desktop" "$readme" "$icon" "$license_file" "$notices_file"; do
        [[ -f "$src" ]] || fail "source file not found: $src"
    done
    # Exec bits are preserved, not manufactured: the sources must already
    # carry them ($binary from cargo, $launch from the git index 100755),
    # so a lost mode fails loudly here instead of being silently repaired
    # at staging. The listing proof after tar is the second half.
    for src in "$binary" "$launch"; do
        [[ -x "$src" ]] || fail "source lacks the exec bit (must be preserved, not manufactured): $src"
    done

    # Floor checks first: a binary that fails them leaves no tarball behind.
    check_glibc_floor "$binary"
    check_needed_allowlist "$binary"

    local top="kemon-agent-${version}-linux-x86_64"
    # STAGE_DIR is global (not `local`): the EXIT trap fires after
    # cmd_package has returned, when a local would already be unbound
    # under `set -u` and the trap itself would fail the run.
    STAGE_DIR="$(mktemp -d)" || fail "cannot create staging directory"
    local stage="$STAGE_DIR"
    trap 'rm -rf "${STAGE_DIR:-}"' EXIT
    mkdir -p "$stage/$top" "$out_dir" || fail "cannot create staging/out directory"
    cp "$binary"       "$stage/$top/kemon-agent"  || fail "copy failed: $binary"
    cp "$launch"       "$stage/$top/kemon-launch" || fail "copy failed: $launch"
    cp "$desktop"      "$stage/$top/kemon.desktop" || fail "copy failed: $desktop"
    cp "$icon"         "$stage/$top/kemon.png"    || fail "copy failed: $icon"
    cp "$license_file" "$stage/$top/LICENSE"      || fail "copy failed: $license_file"
    cp "$readme"       "$stage/$top/README.txt"   || fail "copy failed: $readme"
    cp "$notices_file" "$stage/$top/THIRD_PARTY_NOTICES.md" || fail "copy failed: $notices_file"
    # Belt and braces only: exec bits were proven on the sources above;
    # this guarantees the staged copies carry them regardless of how cp
    # handled modes on the host filesystem.
    chmod 0755 "$stage/$top/kemon-agent" "$stage/$top/kemon-launch" \
        || fail "chmod failed on staged executables"

    local tarball="$out_dir/$top.tar.gz"
    tar -czf "$tarball" -C "$stage" "$top" \
        || fail "tar failed creating $tarball"
    # On filesystems without POSIX modes (e.g. the Git-Bash/NTFS dev host,
    # where chmod cannot set the exec bit and tar archives 0644), the
    # extracted entries could never be executable either - the listing
    # proof below therefore fails there. That is the proof working as
    # intended: run this script on Linux (the pinned container does).
    echo "release-linux: wrote $tarball"

    if ! verify_tarball_file "$tarball" "$version"; then
        rm -f "$tarball"
        fail "tarball proof failed; removed $tarball"
    fi

    if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
        echo "asset_name=$top.tar.gz" >> "$GITHUB_OUTPUT"
    fi
    echo "release-linux: package OK - $top.tar.gz"
}

cmd_verify_tarball() {
    local tarball="" version=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --tarball) tarball="$2"; shift 2 ;;
            --version) version="$2"; shift 2 ;;
            *) fail "unknown argument: $1" ;;
        esac
    done
    [[ -n "$tarball" ]] || fail "--tarball is required"
    [[ -n "$version" ]] || fail "--version is required"
    is_valid_version "$version" \
        || fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    verify_tarball_file "$tarball" "$version" || exit 1
}

case "${1:-}" in
    package)        shift; cmd_package "$@" ;;
    verify-tarball) shift; cmd_verify_tarball "$@" ;;
    *) fail "usage: $0 <package|verify-tarball> ..." ;;
esac
