#!/usr/bin/env bash
# Test harness for release-linux.sh (issue #33 / W2).
#
# Exercises package + verify-tarball against fixture sources and a stubbed
# objdump (on PATH ahead of the real one) whose -T/-p output mimics the real
# formats. Never builds the real agent and never reads the real sources.
#
# Exit 0 when every case passes, 1 otherwise.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/release-linux.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

PASSED=0
FAILED=0
SKIPPED=0
report() { # report <ok:0|1> <name>
    if [[ "$1" -eq 0 ]]; then
        PASSED=$((PASSED + 1)); echo "ok   - $2"
    else
        FAILED=$((FAILED + 1)); echo "FAIL - $2"
    fi
}
# skip <name>: host cannot exercise a case (see the exec-bit probe below).
skip() {
    SKIPPED=$((SKIPPED + 1)); echo "SKIP - $1"
}

# Exec-bit capability probe: Git-Bash on NTFS cannot represent POSIX exec
# bits for arbitrary files (only the read-only bit), so `chmod 0755` is a
# no-op there and tar archives 0644 - the exec-bit proof correctly refuses
# such tarballs, but the happy-path cases cannot be exercised. Detect that
# here and skip just those assertions; on Linux (CI) they all run.
EXEC_BITS_OK=1
PROBE_FILE="$TMP/.exec-probe"
printf 'probe\n' > "$PROBE_FILE"
chmod 0755 "$PROBE_FILE" 2>/dev/null || EXEC_BITS_OK=0
[[ -x "$PROBE_FILE" ]] || EXEC_BITS_OK=0
if [[ "$EXEC_BITS_OK" -ne 1 ]]; then
    echo "release-linux-test: host cannot set POSIX exec bits (NTFS/Git-Bash); exec-bit cases will SKIP"
fi

expect_rc() { # expect_rc <name> <wanted:0|nonzero>
    local name="$1" want="$2" ok=1
    if [[ "$want" -eq 0 && "$RC" -eq 0 ]]; then ok=0; fi
    if [[ "$want" -ne 0 && "$RC" -ne 0 ]]; then ok=0; fi
    report "$ok" "$name (rc=$RC)"
}

contains() { grep -qF -- "$2" "$1"; }

# --- Stub objdump -------------------------------------------------------------
# STUB_GLIBC: highest GLIBC_x.y token in the -T output ("none" for no tokens).
# STUB_NEEDED: space-separated DT_NEEDED list for -p (empty = no NEEDED lines).
# STUB_FAIL=1: every invocation exits 1.
STUBBIN="$TMP/stub-bin"
mkdir -p "$STUBBIN"
cat > "$STUBBIN/objdump" <<'EOF'
#!/usr/bin/env bash
if [[ "${STUB_FAIL:-0}" == "1" ]]; then
    echo "stub objdump: forced failure" >&2
    exit 1
fi
case "${1:-}" in
    -T)
        echo "$2:     file format elf64-x86-64"
        echo ""
        echo "DYNAMIC SYMBOL TABLE:"
        if [[ "${STUB_GLIBC:-2.34}" == "none" ]]; then
            # No GLIBC_x.y token at all: the floor must fail closed, never
            # pass vacuously on an empty parse.
            echo "0000000000000000      DF *UND* 0000000000000000 puts"
        else
            echo "0000000000000000      DF *UND* 0000000000000000 GLIBC_2.14  memcpy@GLIBC_2.14"
            echo "0000000000000000      DF *UND* 0000000000000000 GLIBC_${STUB_GLIBC}  __libc_start_main@GLIBC_${STUB_GLIBC}"
        fi
        ;;
    -p)
        echo "$2:     file format elf64-x86-64"
        echo ""
        echo "Dynamic Section:"
        # ${var-default} (no colon): only an UNSET STUB_NEEDED gets the
        # default list; an explicit empty value means "no NEEDED lines",
        # which is exactly the case under test below.
        for lib in ${STUB_NEEDED-libc.so.6 libm.so.6 libgcc_s.so.1 ld-linux-x86-64.so.2 libxkbcommon.so.0}; do
            printf '  NEEDED               %s\n' "$lib"
        done
        echo "  XXXXXX               0x000000000000000e (SONAME) [stub]"
        ;;
    *)
        echo "stub objdump: unsupported args: $*" >&2
        exit 2
        ;;
esac
EOF
chmod +x "$STUBBIN/objdump"

# --- Fixture sources ----------------------------------------------------------
# write_sources <dir>: fake inputs with the repo's layout. Sources carry the
# exec bits the real ones have (cargo output + git index 100755): packaging
# must preserve them, and a fixture stripped of its exec bit must fail.
write_sources() {
    local dir="$1"
    mkdir -p "$dir"
    printf '#!/bin/sh\necho fake agent\n' > "$dir/kemon-agent"
    printf '#!/bin/sh\necho fake launcher\n' > "$dir/kemon-launch"
    printf '[Desktop Entry]\nName=Kemon\n' > "$dir/kemon.desktop"
    printf 'fake README\n' > "$dir/README.txt"
    printf 'fake icon bytes\n' > "$dir/ic_launcher-playstore.png"
    printf 'MIT License (fake)\n' > "$dir/LICENSE"
    printf 'Third-party notices (fake)\n' > "$dir/THIRD_PARTY_NOTICES.md"
    chmod 0755 "$dir/kemon-agent" "$dir/kemon-launch"
}

# run_package <dir> <version> <glibc> <needed>
# Sources live in <dir>/src, tarball (if any) in <dir>/out. Sets RC, OUT.
run_package() {
    local dir="$1" version="$2" glibc="$3" needed="$4"
    OUT="$dir/out.txt"; GHOUT="$dir/github-output.txt"
    : > "$GHOUT"
    mkdir -p "$dir/out"
    PATH="$STUBBIN:$PATH" STUB_GLIBC="$glibc" STUB_NEEDED="$needed" \
        GITHUB_OUTPUT="$GHOUT" \
        bash "$SCRIPT" package \
            --version "$version" \
            --binary "$dir/src/kemon-agent" \
            --launch "$dir/src/kemon-launch" \
            --desktop "$dir/src/kemon.desktop" \
            --readme "$dir/src/README.txt" \
            --icon "$dir/src/ic_launcher-playstore.png" \
            --license "$dir/src/LICENSE" \
            --notices "$dir/src/THIRD_PARTY_NOTICES.md" \
            --out-dir "$dir/out" > "$OUT" 2>&1
    RC=$?
}

ALLOWED_NEEDED="libc.so.6 libm.so.6 libgcc_s.so.1 ld-linux-x86-64.so.2 libxkbcommon.so.0"

# --- Happy path: exact seven-file tarball, exec bits, contents renamed. ------
D="$TMP/happy"; write_sources "$D/src"
run_package "$D" "0.1.0" "2.34" "$ALLOWED_NEEDED"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "package: compliant binary passes" 0
    contains "$GHOUT" "asset_name=kemon-agent-0.1.0-linux-x86_64.tar.gz"
    report $? "package: asset_name emitted as job output"
else
    skip "package: compliant binary passes (host cannot set exec bits)"
    skip "package: asset_name emitted as job output"
fi
TARBALL="$D/out/kemon-agent-0.1.0-linux-x86_64.tar.gz"
if [[ ! -f "$TARBALL" && "$EXEC_BITS_OK" -eq 1 ]]; then
    report 1 "package: tarball has the versioned name"
elif [[ -f "$TARBALL" ]]; then
    report 0 "package: tarball has the versioned name"
else
    skip "package: tarball has the versioned name"
fi

EXPECTED_LISTING="$TMP/expected-listing.txt"
cat > "$EXPECTED_LISTING" <<'EOF'
kemon-agent-0.1.0-linux-x86_64
kemon-agent-0.1.0-linux-x86_64/LICENSE
kemon-agent-0.1.0-linux-x86_64/README.txt
kemon-agent-0.1.0-linux-x86_64/THIRD_PARTY_NOTICES.md
kemon-agent-0.1.0-linux-x86_64/kemon-agent
kemon-agent-0.1.0-linux-x86_64/kemon-launch
kemon-agent-0.1.0-linux-x86_64/kemon.desktop
kemon-agent-0.1.0-linux-x86_64/kemon.png
EOF
if [[ -f "$TARBALL" ]]; then
    tar -tzf "$TARBALL" | sed 's:/$::' | LC_ALL=C sort > "$D/listing.txt"
    if cmp -s "$EXPECTED_LISTING" "$D/listing.txt"; then
        report 0 "package: tarball holds exactly the top dir plus seven files"
    else
        report 1 "package: tarball holds exactly the top dir plus seven files"
        diff "$EXPECTED_LISTING" "$D/listing.txt" || true
    fi
    # Exec bits are proven from the archive listing itself.
    if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
        LISTING_VERBOSE="$D/listing-verbose.txt"
        tar -tvf "$TARBALL" > "$LISTING_VERBOSE"
        for f in kemon-agent kemon-launch; do
            if awk -v f="$f" '$NF ~ ("/" f "$") { exit !(substr($1,4,1) == "x" || substr($1,4,1) == "s") }' "$LISTING_VERBOSE"; then
                report 0 "package: $f carries the exec bit in the tarball"
            else
                report 1 "package: $f carries the exec bit in the tarball"
            fi
        done
    else
        skip "package: kemon-agent carries the exec bit in the tarball"
        skip "package: kemon-launch carries the exec bit in the tarball"
    fi
    # Contents: sources land under their shipped names (icon -> kemon.png).
    mkdir -p "$D/extract"
    tar -xzf "$TARBALL" -C "$D/extract"
    TOP="$D/extract/kemon-agent-0.1.0-linux-x86_64"
    for pair in "kemon-agent:kemon-agent" "kemon-launch:kemon-launch" \
                "kemon.desktop:kemon.desktop" "README.txt:README.txt" \
                "ic_launcher-playstore.png:kemon.png" "LICENSE:LICENSE" \
                "THIRD_PARTY_NOTICES.md:THIRD_PARTY_NOTICES.md"; do
        src="${pair%%:*}"; shipped="${pair##*:}"
        if cmp -s "$D/src/$src" "$TOP/$shipped"; then
            report 0 "package: $src ships as $shipped with identical contents"
        else
            report 1 "package: $src ships as $shipped with identical contents"
        fi
    done
    if [[ "$EXEC_BITS_OK" -ne 1 ]]; then
        skip "package: extracted executables are executable"
    elif [[ -x "$TOP/kemon-agent" && -x "$TOP/kemon-launch" ]]; then
        report 0 "package: extracted executables are executable"
    else
        report 1 "package: extracted executables are executable"
    fi
else
    if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
        report 1 "package: tarball holds exactly the top dir plus seven files"
        report 1 "package: kemon-agent carries the exec bit in the tarball"
        report 1 "package: kemon-launch carries the exec bit in the tarball"
        report 1 "package: extracted executables are executable"
    else
        skip "package: tarball holds exactly the top dir plus seven files"
        skip "package: kemon-agent carries the exec bit in the tarball"
        skip "package: kemon-launch carries the exec bit in the tarball"
        skip "package: extracted executables are executable"
    fi
fi

# --- glibc floor: boundary passes, above fails, comparison is numeric. -------
# On a host without POSIX exec bits `package` still fails at the tarball
# proof, so boundary passes are asserted via the floor's own log line plus
# the output file there; the rc=0 form runs on Linux.
D="$TMP/glibc-boundary"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.35" "$ALLOWED_NEEDED"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "glibc: exactly 2.35 passes" 0
else
    contains "$OUT" "glibc floor OK"; report $? "glibc: exactly 2.35 passes the floor check"
    skip "glibc: exactly 2.35 full package rc"
fi

D="$TMP/glibc-above"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.36" "$ALLOWED_NEEDED"
expect_rc "glibc: 2.36 fails" 1
contains "$OUT" "GLIBC_2.36"; report $? "glibc: failure names the offending version"
if [[ -e "$D/out/kemon-agent-1.0.0-linux-x86_64.tar.gz" ]]; then
    report 1 "glibc: no tarball is produced on failure"
else
    report 0 "glibc: no tarball is produced on failure"
fi

# 2.9 < 2.35 numerically, but "2.9" > "2.35" lexicographically: a string
# comparison would wrongly fail this.
D="$TMP/glibc-numeric"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.9" "$ALLOWED_NEEDED"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "glibc: 2.9 passes (numeric, not lexicographic, compare)" 0
else
    contains "$OUT" "glibc floor OK"; report $? "glibc: 2.9 passes the floor check (numeric, not lexicographic)"
    skip "glibc: 2.9 full package rc"
fi

D="$TMP/glibc-none"; write_sources "$D/src"
run_package "$D" "1.0.0" "none" "$ALLOWED_NEEDED"
expect_rc "glibc: no GLIBC version symbols fails (never silently passes)" 1

# --- NEEDED allowlist ----------------------------------------------------------
D="$TMP/needed-stray"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.34" "libc.so.6 libfoo.so.1"
expect_rc "needed: stray .so fails" 1
contains "$OUT" "libfoo.so.1"; report $? "needed: failure names the stray library"
if [[ -e "$D/out/kemon-agent-1.0.0-linux-x86_64.tar.gz" ]]; then
    report 1 "needed: no tarball is produced on failure"
else
    report 0 "needed: no tarball is produced on failure"
fi

D="$TMP/needed-libc-only"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.34" "libc.so.6"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "needed: libc alone passes (allowlist, not a required set)" 0
else
    contains "$OUT" "DT_NEEDED allowlist OK"; report $? "needed: libc alone passes the allowlist check"
    skip "needed: libc alone full package rc"
fi

# The exact set the real binary links against (dry run 51871862464): the
# loader is part of the glibc family, so it is allowed.
D="$TMP/needed-real"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.34" "libxkbcommon.so.0 libgcc_s.so.1 libm.so.6 libc.so.6 ld-linux-x86-64.so.2"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "needed: real-binary set (with ld-linux loader) passes" 0
else
    contains "$OUT" "DT_NEEDED allowlist OK"; report $? "needed: real-binary set passes the allowlist check"
    skip "needed: real-binary set full package rc"
fi

D="$TMP/needed-empty"; write_sources "$D/src"
run_package "$D" "1.0.0" "2.34" ""
expect_rc "needed: no NEEDED entries fails" 1

# --- objdump itself failing must fail the job, not pass vacuously. -------------
D="$TMP/objdump-fails"; write_sources "$D/src"
OUT="$D/out.txt"
PATH="$STUBBIN:$PATH" STUB_FAIL=1 bash "$SCRIPT" package \
    --version "1.0.0" \
    --binary "$D/src/kemon-agent" \
    --launch "$D/src/kemon-launch" \
    --desktop "$D/src/kemon.desktop" \
    --readme "$D/src/README.txt" \
    --icon "$D/src/ic_launcher-playstore.png" \
    --license "$D/src/LICENSE" \
    --notices "$D/src/THIRD_PARTY_NOTICES.md" \
    --out-dir "$D/out" > "$OUT" 2>&1
RC=$?
expect_rc "objdump: objdump failure fails the package" 1
if [[ -e "$D/out/kemon-agent-1.0.0-linux-x86_64.tar.gz" ]]; then
    report 1 "objdump: no tarball is produced on failure"
else
    report 0 "objdump: no tarball is produced on failure"
fi

# --- Missing / malformed inputs fail before any tarball. ------------------------
D="$TMP/missing-source"; write_sources "$D/src"; rm "$D/src/LICENSE"
run_package "$D" "1.0.0" "2.34" "$ALLOWED_NEEDED"
expect_rc "inputs: missing source file fails" 1
contains "$OUT" "LICENSE"; report $? "inputs: failure names the missing source"

D="$TMP/missing-notices"; write_sources "$D/src"; rm "$D/src/THIRD_PARTY_NOTICES.md"
run_package "$D" "1.0.0" "2.34" "$ALLOWED_NEEDED"
expect_rc "inputs: missing notices source file fails" 1
contains "$OUT" "THIRD_PARTY_NOTICES.md"; report $? "inputs: failure names the missing notices source"

# --- Exec bits preserved, not manufactured: a source stripped of its exec
# bit fails before staging even when floors pass. ------------------------------
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    D="$TMP/source-noexec-launch"; write_sources "$D/src"
    chmod 0644 "$D/src/kemon-launch"
    run_package "$D" "1.0.0" "2.34" "$ALLOWED_NEEDED"
    expect_rc "exec-source: launcher without exec bit fails" 1
    contains "$OUT" "kemon-launch"; report $? "exec-source: failure names the launcher"

    D="$TMP/source-noexec-binary"; write_sources "$D/src"
    chmod 0644 "$D/src/kemon-agent"
    run_package "$D" "1.0.0" "2.34" "$ALLOWED_NEEDED"
    expect_rc "exec-source: binary without exec bit fails" 1
    contains "$OUT" "kemon-agent"; report $? "exec-source: failure names the binary"
else
    skip "exec-source: launcher without exec bit fails"
    skip "exec-source: failure names the launcher"
    skip "exec-source: binary without exec bit fails"
    skip "exec-source: failure names the binary"
fi

for V in "" "1.0" "v1.0.0" "01.0.0" "1.0.0.0" "../evil" "1.100.0" "1.0.100"; do
    D="$TMP/bad-version-$(echo "${V:-empty}" | tr -c 'a-zA-Z0-9' '_')"
    write_sources "$D/src"
    run_package "$D" "$V" "2.34" "$ALLOWED_NEEDED"
    expect_rc "inputs: malformed version '${V:-<empty>}' fails" 1
done

# --- verify-tarball: exec-bit and contents proof, standalone. -------------------
run_verify_tarball() { # run_verify_tarball <tarball> <version>
    OUT="$TMP/verify-tarball-out.txt"
    bash "$SCRIPT" verify-tarball --tarball "$1" --version "$2" > "$OUT" 2>&1
    RC=$?
}

# Hand-built tarball without exec bits: must be rejected even though the
# file set is right.
D="$TMP/vt-noexec"; mkdir -p "$D/stage/kemon-agent-1.0.0-linux-x86_64"
printf 'x\n' > "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-agent"
printf 'x\n' > "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-launch"
for f in kemon.desktop kemon.png LICENSE README.txt THIRD_PARTY_NOTICES.md; do printf 'x\n' > "$D/stage/kemon-agent-1.0.0-linux-x86_64/$f"; done
chmod 0644 "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-agent" \
           "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-launch"
tar -czf "$D/bad.tar.gz" -C "$D/stage" "kemon-agent-1.0.0-linux-x86_64"
run_verify_tarball "$D/bad.tar.gz" "1.0.0"
expect_rc "verify-tarball: tarball without exec bits fails" 1
contains "$OUT" "kemon-agent"; report $? "verify-tarball: failure names the non-executable file"

chmod 0755 "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-agent" \
           "$D/stage/kemon-agent-1.0.0-linux-x86_64/kemon-launch"
tar -czf "$D/good.tar.gz" -C "$D/stage" "kemon-agent-1.0.0-linux-x86_64"
run_verify_tarball "$D/good.tar.gz" "1.0.0"
if [[ "$EXEC_BITS_OK" -eq 1 ]]; then
    expect_rc "verify-tarball: correct seven-file tarball passes" 0
else
    skip "verify-tarball: correct seven-file tarball passes"
fi

run_verify_tarball "$D/good.tar.gz" "1.0.1"
expect_rc "verify-tarball: wrong version fails" 1

printf 'stray\n' > "$D/stage/kemon-agent-1.0.0-linux-x86_64/stray.txt"
tar -czf "$D/extra.tar.gz" -C "$D/stage" "kemon-agent-1.0.0-linux-x86_64"
run_verify_tarball "$D/extra.tar.gz" "1.0.0"
expect_rc "verify-tarball: extra eighth file fails" 1
rm "$D/stage/kemon-agent-1.0.0-linux-x86_64/stray.txt"

# A six-file tarball (THIRD_PARTY_NOTICES.md missing) must fail: the notices
# file is part of the exact seven-file contract (issue #49).
printf 'x\n' > "$D/stage/kemon-agent-1.0.0-linux-x86_64/stray.txt"
mv "$D/stage/kemon-agent-1.0.0-linux-x86_64/THIRD_PARTY_NOTICES.md" "$D/notices.bak"
tar -czf "$D/six.tar.gz" -C "$D/stage" "kemon-agent-1.0.0-linux-x86_64"
run_verify_tarball "$D/six.tar.gz" "1.0.0"
expect_rc "verify-tarball: six-file tarball without notices fails" 1
contains "$OUT" "seven files"; report $? "verify-tarball: failure names the seven-file contract"
mv "$D/notices.bak" "$D/stage/kemon-agent-1.0.0-linux-x86_64/THIRD_PARTY_NOTICES.md"
rm "$D/stage/kemon-agent-1.0.0-linux-x86_64/stray.txt"

run_verify_tarball "$D/does-not-exist.tar.gz" "1.0.0"
expect_rc "verify-tarball: missing tarball fails" 1

# --- Unknown mode fails loudly. --------------------------------------------------
OUT="$TMP/cli-out.txt"
bash "$SCRIPT" frobnicate > "$OUT" 2>&1
RC=$?; expect_rc "cli: unknown mode fails" 1

echo "release-linux-test: $PASSED passed, $FAILED failed, $SKIPPED skipped"
[[ "$FAILED" -eq 0 ]]
