#Requires -Version 5.1
<#
.SYNOPSIS
  Windows asset packaging for the release workflow
  (.github/workflows/release.yml, issue #34 / W3).

.DESCRIPTION
  Modes:
    package         Static-CRT proof, then copy the built exe to
                    dist/kemon-agent-{version}-windows-x86_64.exe.
    verify-imports  The static-CRT proof standalone.

  Static-CRT proof (proven from the binary, never asserted):
    The exe was built with `+crt-static` (RUSTFLAGS in the workflow), so it
    must carry no dynamic C runtime. The imported-DLL set is read twice -
    parsed from the PE import directory, and from `dumpbin /DEPENDENTS` -
    and their union is checked: any VCRUNTIME140*.dll, MSVCP*.dll, api-ms-win-crt-*.dll
    or ucrtbase.dll fails the job. A PE that cannot be parsed, a dumpbin
    that is missing or exits non-zero, or an empty import list all fail
    closed - the proof never passes vacuously.

  Usage:
    release-windows.ps1 package --version <X.Y.Z> --binary <exe> --out-dir <dir>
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

# Reads the imported DLL names from a PE file's import directory.
# Throws on anything malformed (bad signature, truncated, unmapped RVA,
# empty import list) so callers fail closed.
function Get-PeImportedDlls([string]$Path) {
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

    $rva2off = {
        param([uint32]$Rva)
        foreach ($sec in $sections) {
            $span = [Math]::Max($sec.VSize, $sec.RawSize)
            if ($Rva -ge $sec.VA -and $Rva -lt $sec.VA + $span) {
                return [int]($sec.RawPtr + ($Rva - $sec.VA))
            }
        }
        return -1
    }

    $impRva = [System.BitConverter]::ToUInt32($bytes, $dirOff + 8)
    if ($impRva -eq 0) { throw "no import directory (no imports to check): $Path" }
    $impOff = & $rva2off $impRva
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
        $nameOff = & $rva2off $nameRva
        if ($nameOff -lt 0) { throw "import name RVA 0x{0:X} maps to no section: $Path" -f $nameRva }
        $end = $nameOff
        while ($end -lt $bytes.Length -and $bytes[$end] -ne 0) { $end++ }
        if ($end -ge $bytes.Length) { throw "unterminated import name: $Path" }
        $names.Add([System.Text.Encoding]::ASCII.GetString($bytes, $nameOff, $end - $nameOff))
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
    Write-Host "release-windows: verify-imports OK - $binary has no dynamic CRT imports"
}

if ($UnitTest) { return }

switch ($Mode) {
    'package'        { Cmd-Package }
    'verify-imports' { Cmd-VerifyImports }
    default          { Fail "usage: $PSCommandPath <package|verify-imports> ..." }
}
