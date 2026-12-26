#Requires -Version 5.1
<#
.SYNOPSIS
  Windows asset packaging for the release workflow
  (.github/workflows/release.yml, issue #34 / W3, exe prep #38 / A1).

.DESCRIPTION
  Modes:
    package         Static-CRT proof + exe-prep proof (below), then copy
                    the built exe to
                    dist/kemon-agent-{version}-windows-x86_64.exe.
    verify          All proofs standalone (static CRT, subsystem, version
                    metadata, icon) against an already-built exe.
    verify-imports  Deprecated alias of verify without --version: static-CRT
                    proof plus subsystem/icon proof; version values reported
                    but not matched. Prefer verify.

  Static-CRT proof (proven from the binary, never asserted):
    The exe was built with `+crt-static` (RUSTFLAGS in the workflow), so it
    must carry no dynamic C runtime. The imported-DLL set is read twice -
    parsed from the PE import directory, and from `dumpbin /DEPENDENTS` -
    and their union is checked: any VCRUNTIME140*.dll, MSVCP*.dll, api-ms-win-crt-*.dll
    or ucrtbase.dll fails the job. A PE that cannot be parsed, a dumpbin
    that is missing or exits non-zero, or an empty import list all fail
    closed - the proof never passes vacuously.

  Exe-prep proof (issue #38; proven from the binary, never asserted). The
  resource compiler is the Windows SDK rc.exe the MSVC build searches for
  (agent/build.rs):
    - Subsystem: the PE optional header's Subsystem must be 2
      (IMAGE_SUBSYSTEM_WINDOWS_GUI) - the release exe is a tray app and
      must not spawn a console window on double-click. (3, WINDOWS_CUI,
      or anything else fails.)
    - Version metadata: the RT_VERSION resource's VS_VERSIONINFO must
      report FileVersion and ProductVersion (string table and fixed
      file info alike) matching --version + ".0", ProductName "Kemon"
      and FileDescription "Kemon desktop agent". The version comes from
      the Cargo package version at build time (agent/build.rs), so a
      dry run carries the manifest version's metadata - never a hardcoded
      release version.
    - Icon: an RT_ICON PNG payload (the launcher artwork) and an
      RT_GROUP_ICON must be embedded.
    - Strip: [profile.release] strip = true in agent/Cargo.toml (config
      control, not a binary observable: on MSVC the flag changes no PE
      field - the exe still references its PDB - so a binary assertion
      would pass vacuously. The build must keep strip = true; the Linux
      binary's symbols are the observable there, checked by W2.)

  Usage:
    release-windows.ps1 package --version <X.Y.Z> --binary <exe> --out-dir <dir>
    release-windows.ps1 verify --version <X.Y.Z> --binary <exe>
    release-windows.ps1 verify-imports --binary <exe>
    release-windows.ps1 -UnitTest   (define the functions only; test harness)

  package emits `asset_name=<name>` to GITHUB_OUTPUT when set (and logs it).
#>
param(
    [string]$Mode,
    [switch]$UnitTest,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Rest
)

$ErrorActionPreference = 'Stop'

function Fail([string]$Message) {
    [Console]::Error.WriteLine("release-windows: error: $Message")
    exit 1
}

# X.Y.Z, no leading zeros, minor/patch < 100 (same as release-verify.sh)
function Test-ValidVersion([string]$Version) {
    if ($Version -notmatch '^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { return $false }
    $parts = $Version -split '\.'
    return ([int]$parts[1] -lt 100) -and ([int]$parts[2] -lt 100)
}

# Parses a PE file's headers once: returns a hashtable with the raw bytes,
# the optional-header offset, the data-directory offset, and the section
# table (VA/VSize/RawSize/RawPtr per section). Throws on anything malformed
# so every reader built on it fails closed.
function Get-PeLayout([string]$Path) {
    $bytes = [System.IO.File]::ReadAllBytes($Path)
    if ($bytes.Length -lt 0x40) { throw "file too small to be a PE: $Path" }
    if ($bytes[0] -ne 0x4D -or $bytes[1] -ne 0x5A) { throw "missing MZ signature: $Path" }

    $peOff = [System.BitConverter]::ToInt32($bytes, 0x3C)
    if ($peOff -lt 0 -or $peOff + 24 -gt $bytes.Length) { throw "e_lfanew out of range ($peOff): $Path" }
    if ($bytes[$peOff] -ne 0x50 -or $bytes[$peOff + 1] -ne 0x45 -or
        $bytes[$peOff + 2] -ne 0 -or $bytes[$peOff + 3] -ne 0) {
        throw "PE signature not found at offset $peOff`: $Path"
    }

    $coff = $peOff + 4
    $numSections = [System.BitConverter]::ToUInt16($bytes, $coff + 2)
    $optSize = [System.BitConverter]::ToUInt16($bytes, $coff + 16)
    $opt = $coff + 20
    if ($opt + $optSize -gt $bytes.Length) { throw "optional header truncated: $Path" }

    $magic = [System.BitConverter]::ToUInt16($bytes, $opt)
    if ($magic -eq 0x20B) { $dirOff = $opt + 112 }        # PE32+
    elseif ($magic -eq 0x10B) { $dirOff = $opt + 96 }     # PE32
    else { throw "unknown optional-header magic 0x{0:X}: $Path" -f $magic }

    $secOff = $opt + $optSize
    $sections = @()
    for ($i = 0; $i -lt $numSections; $i++) {
        $s = $secOff + $i * 40
        if ($s + 40 -gt $bytes.Length) { throw "section header truncated: $Path" }
        $sections += @{
            VA      = [System.BitConverter]::ToUInt32($bytes, $s + 12)
            VSize   = [System.BitConverter]::ToUInt32($bytes, $s + 8)
            RawSize = [System.BitConverter]::ToUInt32($bytes, $s + 16)
            RawPtr  = [System.BitConverter]::ToUInt32($bytes, $s + 20)
        }
    }

    return @{
        Bytes    = $bytes
        Opt      = $opt
        DirOff   = $dirOff
        Sections = $sections
        Path     = $Path
    }
}

# Maps an RVA to a file offset through the section table; -1 when unmapped.
function Convert-RvaToOffset($Layout, [uint32]$Rva) {
    foreach ($sec in $Layout.Sections) {
        $span = [Math]::Max($sec.VSize, $sec.RawSize)
        if ($Rva -ge $sec.VA -and $Rva -lt $sec.VA + $span) {
            return [int]($sec.RawPtr + ($Rva - $sec.VA))
        }
    }
    return -1
}

# Reads a null-terminated ASCII string at a file offset.
function Get-AsciiStringAt($Layout, [int]$Offset) {
    $bytes = $Layout.Bytes
    $end = $Offset
    while ($end -lt $bytes.Length -and $bytes[$end] -ne 0) { $end++ }
    if ($end -ge $bytes.Length) { throw "unterminated string at offset $Offset`: $($Layout.Path)" }
    return [System.Text.Encoding]::ASCII.GetString($bytes, $Offset, $end - $Offset)
}

# Reads the imported DLL names from a PE file's import directory.
# Throws on anything malformed (bad signature, truncated, unmapped RVA,
# empty import list) so callers fail closed.
function Get-PeImportedDlls([string]$Path) {
    $layout = Get-PeLayout $Path
    $bytes = $layout.Bytes
    $dirOff = $layout.DirOff

    $impRva = [System.BitConverter]::ToUInt32($bytes, $dirOff + 8)
    if ($impRva -eq 0) { throw "no import directory (no imports to check): $Path" }
    $impOff = Convert-RvaToOffset $layout $impRva
    if ($impOff -lt 0) { throw "import directory RVA 0x{0:X} maps to no section: $Path" -f $impRva }

    $names = New-Object System.Collections.Generic.List[string]
    for ($idx = 0; $idx -lt 1024; $idx++) {
        $d = $impOff + $idx * 20
        if ($d + 20 -gt $bytes.Length) { throw "import descriptor truncated: $Path" }
        $oft = [System.BitConverter]::ToUInt32($bytes, $d)
        $nameRva = [System.BitConverter]::ToUInt32($bytes, $d + 12)
        $ft = [System.BitConverter]::ToUInt32($bytes, $d + 16)
        if ($oft -eq 0 -and $nameRva -eq 0 -and $ft -eq 0) { break }   # null terminator
        if ($nameRva -eq 0) { throw "import descriptor with no name RVA: $Path" }
        $nameOff = Convert-RvaToOffset $layout $nameRva
        if ($nameOff -lt 0) { throw "import name RVA 0x{0:X} maps to no section: $Path" -f $nameRva }
        $names.Add((Get-AsciiStringAt $layout $nameOff))
    }
    if ($idx -ge 1024) { throw "import descriptor terminator not found: $Path" }
    if ($names.Count -eq 0) { throw "no imported DLLs parsed: $Path" }
    return $names.ToArray()
}

# Reads the dependency DLL names from `dumpbin /DEPENDENTS`. Fails the
# script (exit 1) when dumpbin is missing, exits non-zero, or reports no
# dependencies - never returns an empty list for the caller to pass.
function Get-DumpbinDlls([string]$Path) {
    if (-not (Get-Command dumpbin -ErrorAction SilentlyContinue)) {
        Fail "dumpbin not found on PATH; refusing to skip the dependents check ($Path)"
    }
    $output = & dumpbin /DEPENDENTS $Path 2>&1 | ForEach-Object { $_.ToString() }
    if ($LASTEXITCODE -ne 0) { Fail "dumpbin /DEPENDENTS exited $LASTEXITCODE on $Path" }

    $deps = New-Object System.Collections.Generic.List[string]
    $inDeps = $false
    foreach ($line in $output) {
        $t = $line.Trim()
        if (-not $inDeps) {
            if ($t -eq 'Image has the following dependencies:') { $inDeps = $true }
            continue
        }
        if ($t -eq '') {
            if ($deps.Count -gt 0) { $inDeps = $false }
            continue
        }
        if ($t -eq 'Summary') { break }
        $deps.Add($t)
    }
    if ($deps.Count -eq 0) { Fail "dumpbin reported no dependencies for $Path; refusing to pass vacuously" }
    return $deps.ToArray()
}

# --- Exe prep (issue #38): subsystem, version metadata, icon -------------------
# All three proven from the binary's own PE/resource bytes; every malformed
# or missing piece throws so the asserts below fail the job closed.

# Reads the Subsystem field (optional header +68 in both PE32 and PE32+).
function Get-PeSubsystem([string]$Path) {
    $layout = Get-PeLayout $Path
    return [System.BitConverter]::ToUInt16($layout.Bytes, $layout.Opt + 68)
}

# Walks the .rsrc tree (data directory index 2): type -> id -> language ->
# IMAGE_RESOURCE_DATA_ENTRY. Returns the data entries for one resource type
# ID as an ArrayList of hashtables {Rva, Size, Offset}. Throws on any
# malformed directory (unmapped RVA, truncated entry, empty level).
function Get-PeResourceEntries($Layout, [uint32]$TypeId) {
    $bytes = $Layout.Bytes
    $path = $Layout.Path
    $resRva = [System.BitConverter]::ToUInt32($bytes, $Layout.DirOff + 16)
    if ($resRva -eq 0) { throw "no resource directory: $path" }
    $resOff = Convert-RvaToOffset $Layout $resRva
    if ($resOff -lt 0) { throw "resource directory RVA 0x{0:X} maps to no section: $path" -f $resRva }

    $readDir = {
        param([int]$Off, [string]$Level)
        if ($Off + 16 -gt $bytes.Length) { throw "resource $Level directory truncated at offset $Off`: $path" }
        $named = [System.BitConverter]::ToUInt16($bytes, $Off + 12)
        $ids = [System.BitConverter]::ToUInt16($bytes, $Off + 14)
        if ($named -ne 0) { throw "resource $Level directory has named entries (unsupported): $path" }
        if ($ids -eq 0) { throw "resource $Level directory has no entries: $path" }
        if ($Off + 16 + $ids * 8 -gt $bytes.Length) { throw "resource $Level entries truncated: $path" }
        $entries = New-Object System.Collections.ArrayList
        for ($i = 0; $i -lt $ids; $i++) {
            $e = $Off + 16 + $i * 8
            [void]$entries.Add(@{
                Id     = [System.BitConverter]::ToUInt32($bytes, $e)
                Offset = [System.BitConverter]::ToUInt32($bytes, $e + 4)
            })
        }
        return ,$entries
    }

    $result = New-Object System.Collections.ArrayList
    $typeEntries = & $readDir $resOff 'type'
    $node = $null
    foreach ($entry in $typeEntries) {
        if ($entry.Id -eq $TypeId) { $node = $entry; break }
    }
    if ($null -eq $node) { throw "resource type $TypeId not found: $path" }
    if (($node.Offset -band 0x80000000) -eq 0) { throw "resource type $TypeId is not a directory: $path" }

    $idOff = $resOff + ($node.Offset -band 0x7FFFFFFF)
    $idEntries = & $readDir $idOff 'name'
    foreach ($idEntry in $idEntries) {
        if (($idEntry.Offset -band 0x80000000) -eq 0) { throw "resource name $($idEntry.Id) is not a directory: $path" }
        $langOff = $resOff + ($idEntry.Offset -band 0x7FFFFFFF)
        $langEntries = & $readDir $langOff 'language'
        foreach ($langEntry in $langEntries) {
            if (($langEntry.Offset -band 0x80000000) -ne 0) { throw "resource language entry is a directory, expected a data entry: $path" }
            $de = $resOff + $langEntry.Offset
            if ($de + 16 -gt $bytes.Length) { throw "resource data entry truncated: $path" }
            $dataRva = [System.BitConverter]::ToUInt32($bytes, $de)
            $size = [System.BitConverter]::ToUInt32($bytes, $de + 4)
            $dataOff = Convert-RvaToOffset $Layout $dataRva
            if ($dataOff -lt 0 -or $size -eq 0 -or $dataOff + $size -gt $bytes.Length) {
                throw "resource data (type $TypeId, id $($idEntry.Id)) out of range: $path"
            }
            [void]$result.Add(@{ Id = $idEntry.Id; Rva = $dataRva; Size = $size; Offset = $dataOff })
        }
    }
    if ($result.Count -eq 0) { throw "resource type $TypeId has no data entries: $path" }
    return ,$result
}

# Copies one resource payload out of the PE bytes.
function Get-PeResourceData($Layout, $Entry) {
    $payload = New-Object byte[] ([int]$Entry.Size)
    [Array]::Copy($Layout.Bytes, [int]$Entry.Offset, $payload, 0, [int]$Entry.Size)
    return ,$payload
}

# Reads the first RT_ICON (type 3) payload - the PNG embedded by build.rs.
function Get-PeIcon([string]$Path) {
    $layout = Get-PeLayout $Path
    $entries = Get-PeResourceEntries $layout ([uint32]3)
    return (Get-PeResourceData $layout $entries[0])
}

# Reads the first RT_GROUP_ICON (type 14) payload.
function Get-PeIconGroup([string]$Path) {
    $layout = Get-PeLayout $Path
    $entries = Get-PeResourceEntries $layout ([uint32]14)
    return (Get-PeResourceData $layout $entries[0])
}

# Parses one VS_VERSIONINFO block header at $Offset within $Blob (0-based):
# wLength/wValueLength/wType, the wide key, and the offset of the value.
# Throws on truncation.
function Get-VersionBlockHeader([byte[]]$Blob, [int]$Offset, [string]$Path) {
    if ($Offset + 6 -gt $Blob.Length) { throw "version block header truncated at offset $Offset`: $Path" }
    $len = [System.BitConverter]::ToUInt16($Blob, $Offset)
    $vlen = [System.BitConverter]::ToUInt16($Blob, $Offset + 2)
    $type = [System.BitConverter]::ToUInt16($Blob, $Offset + 4)
    if ($len -eq 0 -or $Offset + $len -gt $Blob.Length) { throw "version block length $len out of range at offset $Offset`: $Path" }
    $p = $Offset + 6
    $keyChars = New-Object System.Text.StringBuilder
    while ($true) {
        if ($p + 2 -gt $Offset + $len) { throw "version block key unterminated at offset $Offset`: $Path" }
        $ch = [System.BitConverter]::ToUInt16($Blob, $p)
        $p += 2
        if ($ch -eq 0) { break }
        [void]$keyChars.Append([char]$ch)
    }
    while (($p - $Offset) % 4 -ne 0) { $p++ }
    return @{
        Length      = $len
        ValueLength = $vlen
        Type        = $type
        Key         = $keyChars.ToString()
        ValueOffset = $p
        End         = $Offset + $len
    }
}

# Aligns to the next 4-byte boundary relative to the blob start.
function Align4([int]$Offset) {
    return ([int][Math]::Ceiling($Offset / 4.0) * 4)
}

# Reads one version string value from a StringTable block: children of the
# table are String entries ({key -> value}); every walk is bounds-checked.
function Get-VersionStringValue([byte[]]$Blob, [int]$TableOffset, [string]$Key, [string]$Path) {
    $table = Get-VersionBlockHeader $Blob $TableOffset $Path
    $pos = Align4 $table.ValueOffset
    while ($pos -lt $table.End) {
        $entry = Get-VersionBlockHeader $Blob $pos $Path
        if ($entry.Key -eq $Key) {
            $valOff = Align4 $entry.ValueOffset
            $valLen = $entry.ValueLength
            if ($valLen -eq 0 -or $valOff + $valLen * 2 -gt $entry.End) {
                throw "version string '$Key' value out of range: $Path"
            }
            $value = [System.Text.Encoding]::Unicode.GetString($Blob, $valOff, $valLen * 2)
            # Values are stored NUL-terminated; strip one terminal NUL.
            if ($value.EndsWith("`0")) { $value = $value.Substring(0, $value.Length - 1) }
            return $value
        }
        $pos = Align4 ($pos + $entry.Length)
    }
    return $null
}

# Parses the RT_VERSION blob of a PE into the version strings the assert
# checks (FileVersion/ProductVersion/ProductName/FileDescription) plus the
# fixed-info versions rendered "MAJOR.MINOR.PATCH.BUILD". Throws on any
# malformed structure so the caller fails closed.
function Get-PeVersionInfo([string]$Path) {
    $layout = Get-PeLayout $Path
    $entries = Get-PeResourceEntries $layout ([uint32]16)
    $blob = Get-PeResourceData $layout $entries[0]

    $root = Get-VersionBlockHeader $blob 0 $Path
    if ($root.Key -ne 'VS_VERSION_INFO') {
        throw "unexpected version resource root key '$($root.Key)': $Path"
    }
    if ($root.ValueLength -ne 52 -or $root.ValueOffset + 52 -gt $root.End) {
        throw "VS_VERSIONINFO fixed file info is not 52 bytes: $Path"
    }
    $ffiOff = $root.ValueOffset
    if ([System.BitConverter]::ToUInt32($blob, $ffiOff) -ne ([Convert]::ToUInt32('FEEF04BD', 16))) {
        throw ("VS_FIXEDFILEINFO signature wrong (0x{0:X8}): $Path" -f [System.BitConverter]::ToUInt32($blob, $ffiOff))
    }
    $fvMs = [System.BitConverter]::ToUInt32($blob, $ffiOff + 8)
    $fvLs = [System.BitConverter]::ToUInt32($blob, $ffiOff + 12)
    $pvMs = [System.BitConverter]::ToUInt32($blob, $ffiOff + 16)
    $pvLs = [System.BitConverter]::ToUInt32($blob, $ffiOff + 20)
    $fileVersionRaw = "$($fvMs -shr 16).$($fvMs -band 0xFFFF).$($fvLs -shr 16).$($fvLs -band 0xFFFF)"
    $productVersionRaw = "$($pvMs -shr 16).$($pvMs -band 0xFFFF).$($pvLs -shr 16).$($pvLs -band 0xFFFF)"

    $strings = @{ FileVersion = $null; ProductVersion = $null; ProductName = $null; FileDescription = $null }
    $pos = Align4 ($ffiOff + 52)
    while ($pos -lt $root.End) {
        $child = Get-VersionBlockHeader $blob $pos $Path
        if ($child.Key -eq 'StringFileInfo') {
            $tablePos = Align4 $child.ValueOffset
            while ($tablePos -lt $child.End) {
                $table = Get-VersionBlockHeader $blob $tablePos $Path
                foreach ($k in @($strings.Keys)) {
                    if ($null -eq $strings[$k]) {
                        $strings[$k] = Get-VersionStringValue $blob $tablePos $k $Path
                    }
                }
                $tablePos = Align4 ($tablePos + $table.Length)
            }
        }
        $pos = Align4 ($pos + $child.Length)
    }

    return @{
        FileVersion      = $strings.FileVersion
        ProductVersion   = $strings.ProductVersion
        ProductName      = $strings.ProductName
        FileDescription  = $strings.FileDescription
        FileVersionRaw   = $fileVersionRaw
        ProductVersionRaw = $productVersionRaw
    }
}

# The exe-prep proof itself: subsystem must be WINDOWS_GUI (2), the
# RT_VERSION strings and fixed versions must match the expected version
# (Cargo package version at build time + ".0"), and an icon + icon group
# must be embedded. Every check reads the binary; any miss fails closed.
function Assert-ExePrep([string]$Path, [string]$Version) {
    if ($null -eq $Version -or $Version -eq '') {
        $expected = $null
    }
    else {
        $expected = "$Version.0"
    }

    try {
        $subsystem = Get-PeSubsystem $Path
    } catch {
        Fail "exe-prep proof failed for ${Path}: cannot read PE subsystem: $($_.Exception.Message)"
    }
    if ($subsystem -ne 2) {
        $name = switch ($subsystem) { 3 { 'WINDOWS_CUI' } default { "unknown($subsystem)" } }
        Fail "exe is not a GUI-subsystem binary: subsystem $subsystem ($name) in $Path; the release exe must be subsystem 2 (WINDOWS_GUI) so double-clicking it opens no console window"
    }
    Write-Host "release-windows: subsystem OK - $Path is WINDOWS_GUI (2)"

    try {
        $vi = Get-PeVersionInfo $Path
    } catch {
        Fail "exe-prep proof failed for ${Path}: cannot read version metadata: $($_.Exception.Message)"
    }
    if ($null -ne $expected) {
        foreach ($field in @('FileVersion', 'ProductVersion', 'FileVersionRaw', 'ProductVersionRaw')) {
            if ($vi[$field] -ne $expected) {
                Fail "version metadata mismatch in $Path`: $field is '$($vi[$field])', expected '$expected' (the Cargo package version from agent/build.rs, never a hardcoded release version)"
            }
        }
    }
    if ($vi.ProductName -ne 'Kemon') {
        Fail "version metadata mismatch in $Path`: ProductName is '$($vi.ProductName)', expected 'Kemon'"
    }
    if ($vi.FileDescription -ne 'Kemon desktop agent') {
        Fail "version metadata mismatch in $Path`: FileDescription is '$($vi.FileDescription)', expected 'Kemon desktop agent'"
    }
    $shown = if ($null -ne $expected) { $expected } else { $vi.FileVersion }
    Write-Host "release-windows: version metadata OK - $Path carries $shown, ProductName 'Kemon'"

    try {
        $icon = Get-PeIcon $Path
        $group = Get-PeIconGroup $Path
    } catch {
        Fail "exe-prep proof failed for ${Path}: cannot read embedded icon: $($_.Exception.Message)"
    }
    if ($null -eq $icon -or $icon.Length -eq 0) { Fail "no RT_ICON payload embedded in $Path" }
    if ($null -eq $group -or $group.Length -eq 0) { Fail "no RT_GROUP_ICON payload embedded in $Path" }
    # The embedded icon must be the launcher PNG (agent/resources/kemon.ico,
    # derived from app/src/main/ic_launcher-playstore.png), not any payload:
    # check the PNG magic and the group header's entry count/size.
    if ($icon.Length -lt 8 -or $icon[0] -ne 137 -or $icon[1] -ne 80 -or $icon[2] -ne 78 -or $icon[3] -ne 71) {
        Fail "embedded RT_ICON in $Path is not PNG data; expected the launcher PNG from resources/kemon.ico"
    }
    if ($group.Length -lt 6) { Fail "embedded RT_GROUP_ICON in $Path is truncated" }
    $groupCount = [System.BitConverter]::ToUInt16($group, 4)
    if ($groupCount -lt 1) { Fail "embedded RT_GROUP_ICON in $Path declares no icons" }
    Write-Host "release-windows: icon OK - $Path embeds a PNG launcher icon ($($icon.Length) bytes, group declares $groupCount images, group $($group.Length) bytes)"
    return $vi
}

# DLLs that betray a dynamically linked CRT. With +crt-static the UCRT and
# VC runtime are linked in, so any of these in the import table means the
# binary still needs the Visual C++ Redistributable at runtime.
function Get-DynamicCrtDlls([string[]]$Dlls) {
    $bad = @()
    foreach ($dll in $Dlls) {
        $l = $dll.Trim().ToLowerInvariant()
        if ($l -like 'vcruntime140*.dll' -or $l -like 'msvcp*.dll' -or $l -eq 'ucrtbase.dll' -or $l -like 'api-ms-win-crt-*.dll') {
            $bad += $dll
        }
    }
    return $bad
}

# The static-CRT proof itself: PE-parsed and dumpbin-parsed imports are
# unioned, so a CRT DLL hidden from either view still fails the job.
function Assert-StaticCrt([string]$Path) {
    try {
        $peDlls = @(Get-PeImportedDlls $Path)
    } catch {
        Fail "PE import parse failed for ${Path}: $($_.Exception.Message)"
    }
    $dumpbinDlls = @(Get-DumpbinDlls $Path)
    $all = @($peDlls + $dumpbinDlls | Select-Object -Unique)

    $offenders = @(Get-DynamicCrtDlls $all)
    if ($offenders.Count -gt 0) {
        Fail ("dynamic CRT detected in {0}: {1}. The release exe is built with +crt-static and must not import VCRUNTIME140*.dll, MSVCP*.dll, api-ms-win-crt-*.dll or ucrtbase.dll (no Visual C++ Redistributable prerequisite)." -f $Path, ($offenders -join ', '))
    }
    Write-Host ("release-windows: static CRT OK - {0} imports ({1} unique): {2}" -f $Path, $all.Count, ($all -join ', '))
    return $all
}

# Parses "--name <value>" pairs from $Rest (script scope) into a hashtable.
# Fails closed like the bash neighbours (release-linux.sh / release-verify.sh):
# unknown, duplicate, or value-less arguments are errors, never silently
# dropped.
function Get-ParsedOptions([string[]]$Allowed) {
    $opts = @{}
    for ($i = 0; $i -lt $Rest.Count; $i++) {
        $tok = $Rest[$i]
        if ($Allowed -notcontains $tok) { Fail "unknown argument: $tok" }
        if ($opts.ContainsKey($tok)) { Fail "duplicate argument: $tok" }
        if ($i + 1 -ge $Rest.Count) { Fail "$tok requires a value" }
        $opts[$tok] = $Rest[++$i]
    }
    return $opts
}

function Cmd-Package {
    $o = Get-ParsedOptions @('--version', '--binary', '--out-dir')
    $version = $o['--version']
    $binary = $o['--binary']
    $outDir = $o['--out-dir']
    if (-not $version) { Fail '--version is required' }
    if (-not $binary) { Fail '--binary is required' }
    if (-not $outDir) { Fail '--out-dir is required' }
    if (-not (Test-ValidVersion $version)) {
        Fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    }
    if (-not (Test-Path $binary -PathType Leaf)) { Fail "binary not found: $binary" }

    Assert-StaticCrt $binary | Out-Null
    Assert-ExePrep $binary $version | Out-Null

    $asset = "kemon-agent-$version-windows-x86_64.exe"
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    $dest = Join-Path $outDir $asset
    try {
        Copy-Item $binary $dest -Force -ErrorAction Stop
    } catch {
        Remove-Item $dest -Force -ErrorAction SilentlyContinue
        Fail "copy failed: $($_.Exception.Message)"
    }
    if ((Get-FileHash $dest).Hash -ne (Get-FileHash $binary).Hash) {
        Remove-Item $dest -Force -ErrorAction SilentlyContinue
        Fail "copied asset does not match the build output: $dest"
    }

    $line = "asset_name=$asset"
    Write-Host $line
    if ($env:GITHUB_OUTPUT) { Add-Content -Path $env:GITHUB_OUTPUT -Value $line }
    Write-Host "release-windows: package OK - $asset"
}

function Cmd-VerifyImports {
    $o = Get-ParsedOptions @('--binary')
    $binary = $o['--binary']
    if (-not $binary) { Fail '--binary is required' }
    if (-not (Test-Path $binary -PathType Leaf)) { Fail "binary not found: $binary" }
    Assert-StaticCrt $binary | Out-Null
    Assert-ExePrep $binary $null | Out-Null
    Write-Host "release-windows: verify-imports OK - $binary has no dynamic CRT imports"
}

function Cmd-Verify {
    $o = Get-ParsedOptions @('--version', '--binary')
    $version = $o['--version']
    $binary = $o['--binary']
    if (-not $version) { Fail '--version is required' }
    if (-not $binary) { Fail '--binary is required' }
    if (-not (Test-ValidVersion $version)) {
        Fail "version '$version' is not a strict X.Y.Z version (no leading zeros)"
    }
    if (-not (Test-Path $binary -PathType Leaf)) { Fail "binary not found: $binary" }
    Assert-StaticCrt $binary | Out-Null
    Assert-ExePrep $binary $version | Out-Null
    Write-Host "release-windows: verify OK - $binary is statically linked, GUI subsystem, version $version metadata, icon embedded"
}

if ($UnitTest) { return }

switch ($Mode) {
    'package'        { Cmd-Package }
    'verify'         { Cmd-Verify }
    'verify-imports' { Cmd-VerifyImports }
    default          { Fail "usage: $PSCommandPath <package|verify|verify-imports> ..." }
}
