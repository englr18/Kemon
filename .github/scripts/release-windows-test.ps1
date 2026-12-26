#Requires -Version 5.1
<#
.SYNOPSIS
  Test harness for release-windows.ps1 (issue #34 / W3).

.DESCRIPTION
  Exercises package + verify-imports against fixture PEs (real PE bytes:
  one import each) and a stub `dumpbin` on PATH whose /DEPENDENTS output
  mimics the real format. The script's CRT proof unions the PE-parsed
  imports with the dumpbin-parsed imports, so cases drive detection from
  either side. Never builds the real agent. Exits 0 when all pass.
#>
$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$Script = Join-Path $ScriptDir 'release-windows.ps1'
$Tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("kemon-win-test-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $Tmp | Out-Null

$Passed = 0; $Failed = 0; $Skipped = 0
function Report([bool]$Ok, [string]$Name) {
    if ($Ok) { $script:Passed++; Write-Host "ok   - $Name" }
    else { $script:Failed++; Write-Host "FAIL - $Name" }
}
function Skip([string]$Name) { $script:Skipped++; Write-Host "SKIP - $Name" }
function Contains([string]$Text, [string]$Needle) { return $Text.Contains($Needle) }

# --- Stub dumpbin (.cmd shim; PowerShell resolves PATH via PATHEXT) -------------
$StubBin = Join-Path $Tmp 'stub-bin'
New-Item -ItemType Directory -Path $StubBin | Out-Null
$StubLines = @(
    '@echo off',
    'if "%STUB_FAIL%"=="1" goto fail',
    'if /I "%~1"=="/DEPENDENTS" goto deps',
    'echo stub dumpbin: unsupported args: %* 1>&2',
    'exit /b 2',
    ':deps',
    'echo Microsoft (R) COFF/PE Dumper Version 14.00.0000.0',
    'echo Copyright (C) Microsoft Corporation.  All rights reserved.',
    'echo.',
    'echo.',
    'echo Dump of file %~2',
    'echo.',
    'echo File Type: EXECUTABLE IMAGE',
    'echo.',
    'echo   Image has the following dependencies:',
    'echo.',
    'if not "%STUB_DEPS%"=="" for %%D in (%STUB_DEPS%) do echo     %%D',
    'echo.',
    'echo   Summary',
    'echo.',
    'exit /b 0',
    ':fail',
    'echo stub dumpbin: forced failure 1>&2',
    'exit /b 1'
)
$StubPath = Join-Path $StubBin 'dumpbin.cmd'
foreach ($Line in $StubLines) { Add-Content -Path $StubPath -Value $Line -Encoding Ascii }

# --- Fixture PE writer (documented layout; PE32+, one section, one import) -----
function Write-FixtureExe([string]$Path, [string]$DllName) {
    $bytes = New-Object byte[] 4096
    $bytes[0] = 0x4D; $bytes[1] = 0x5A                                    # MZ
    [System.BitConverter]::GetBytes([int]0x80).CopyTo($bytes, 0x3C)      # e_lfanew
    $pe = 0x80
    ([byte[]]@(0x50, 0x45, 0x00, 0x00)).CopyTo($bytes, $pe)             # "PE\0\0"
    [System.BitConverter]::GetBytes([uint16]0x8664).CopyTo($bytes, $pe + 4)   # Machine
    [System.BitConverter]::GetBytes([uint16]1).CopyTo($bytes, $pe + 6)        # NumberOfSections
    [System.BitConverter]::GetBytes([uint16]240).CopyTo($bytes, $pe + 20)     # SizeOfOptionalHeader
    $opt = $pe + 24
    [System.BitConverter]::GetBytes([uint16]0x20B).CopyTo($bytes, $opt)       # PE32+
    $dir = $opt + 112 + 8                                                  # import dir (index 1)
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $dir)
    [System.BitConverter]::GetBytes([uint32]40).CopyTo($bytes, $dir + 4)
    $sec = $opt + 240
    ([byte[]]@(0x2E, 0x69, 0x64, 0x61, 0x74, 0x61, 0x00, 0x00)).CopyTo($bytes, $sec)  # ".idata\0\0"
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $sec + 8)   # VirtualSize
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $sec + 12)  # VirtualAddress
    [System.BitConverter]::GetBytes([uint32]4096).CopyTo($bytes, $sec + 16)    # SizeOfRawData
    [System.BitConverter]::GetBytes([uint32]0x200).CopyTo($bytes, $sec + 20)   # PointerToRawData
    $desc = 0x200                                                          # RVA 0x1000
    [System.BitConverter]::GetBytes([uint32]0x1100).CopyTo($bytes, $desc)          # OriginalFirstThunk
    [System.BitConverter]::GetBytes([uint32]0x1050).CopyTo($bytes, $desc + 12)     # Name RVA
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $desc + 16)     # FirstThunk
    # dll name at RVA 0x1050 -> file 0x250
    [System.Text.Encoding]::ASCII.GetBytes($DllName).CopyTo($bytes, 0x250)
    [System.IO.File]::WriteAllBytes($Path, $bytes)
}

function Write-Sources([string]$Dir) {
    New-Item -ItemType Directory -Path $Dir -Force | Out-Null
    Write-FixtureExe (Join-Path $Dir 'kemon-agent.exe') 'KERNEL32.dll'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-vcruntime.exe') 'VCRUNTIME140.dll'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-api-ms.exe') 'api-ms-win-crt-runtime-l1-1-0.dll'
}

# Invoke-Script <args> <env hashtable> [-NoStub] -> sets $script:RC, $script:OUT,
# $script:GHOUT (the GITHUB_OUTPUT file for this invocation; empty file when
# the script wrote nothing there).
# Always (re)sets STUB_DEPS/STUB_FAIL so cases cannot leak into each other.
function Invoke-Script {
    param([string[]]$ArgsList, [hashtable]$Env, [switch]$NoStub)
    $outFile = Join-Path $Tmp ("out-{0}.txt" -f [guid]::NewGuid().ToString('N'))
    $script:GHOUT = Join-Path $Tmp ("ghout-{0}.txt" -f [guid]::NewGuid().ToString('N'))
    New-Item -ItemType File -Path $script:GHOUT -Force | Out-Null
    $savedPath = $env:Path
    if ($NoStub) {
        $env:Path = (($savedPath -split ';' | Where-Object { $_ -ne $StubBin }) -join ';')
    } else {
        $env:Path = "$StubBin;$savedPath"
    }
    Remove-Item Env:STUB_FAIL -ErrorAction SilentlyContinue
    Remove-Item Env:STUB_DEPS -ErrorAction SilentlyContinue
    $env:STUB_DEPS = 'KERNEL32.dll'
    $env:GITHUB_OUTPUT = $script:GHOUT
    foreach ($kv in $Env.GetEnumerator()) { Set-Item -Path ("Env:" + $kv.Key) -Value $kv.Value }
    $ErrorActionPreference = 'Continue'
    & powershell -NoProfile -ExecutionPolicy Bypass -File $Script @ArgsList *>&1 | Out-File -FilePath $outFile -Encoding utf8
    $script:RC = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    $script:OUT = Get-Content -Raw $outFile
    Remove-Item $outFile -ErrorAction SilentlyContinue
    $env:Path = $savedPath
}

try {
    if (-not (Test-Path $Script)) {
        Write-Host "release-windows-test: script not found: $Script"
        exit 1
    }

    # --- PE-reader unit cases (dot-source: defines functions, runs no main) -----
    . $Script -UnitTest
    foreach ($c in @(
        @{ F = 'kemon-agent.exe';            Want = 'KERNEL32.dll';                 Name = 'pe: KERNEL32 read' },
        @{ F = 'kemon-agent-vcruntime.exe';  Want = 'VCRUNTIME140.dll';             Name = 'pe: VCRUNTIME140 read' },
        @{ F = 'kemon-agent-api-ms.exe';     Want = 'api-ms-win-crt-runtime-l1-1-0.dll'; Name = 'pe: api-ms dll read' }
    )) {
        $dir = Join-Path $Tmp ('unit-' + $c.F)
        Write-Sources $dir
        $got = @(Get-PeImportedDlls (Join-Path $dir $c.F))
        Report (($got.Count -eq 1) -and ($got[0] -eq $c.Want)) $c.Name
    }

    $StaticDeps = 'KERNEL32.dll USER32.dll WS2_32.dll bcrypt.dll'
    $DynamicDeps = 'KERNEL32.dll VCRUNTIME140.dll api-ms-win-crt-runtime-l1-1-0.dll'

    # --- package: static passes (dumpbin side clean, PE side clean) -------------
    $D = Join-Path $Tmp 'pkg-static'; Write-Sources $D
    $Exe = Join-Path $D 'kemon-agent.exe'; $OutDir = Join-Path $D 'out'
    Invoke-Script @('package', '--version', '0.1.0', '--binary', $Exe, '--out-dir', $OutDir) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -eq 0) "package: static-CRT binary passes (rc=$RC)"
    Report (Contains $OUT 'static CRT OK') 'package: logs the static-CRT proof'
    $Asset = Join-Path $OutDir 'kemon-agent-0.1.0-windows-x86_64.exe'
    Report (Test-Path $Asset) 'package: asset has the versioned Windows name'
    if (Test-Path $Asset) {
        Report ((Get-FileHash $Asset).Hash -eq (Get-FileHash $Exe).Hash) 'package: asset bytes identical to the build output'
        $ghoutText = Get-Content -Raw $GHOUT
        Report (Contains $ghoutText 'asset_name=kemon-agent-0.1.0-windows-x86_64.exe') 'package: asset_name written to GITHUB_OUTPUT'
    }

    # --- package: dynamic CRT fails, detected from the dumpbin side -------------
    $D = Join-Path $Tmp 'pkg-dynamic'; Write-Sources $D
    $OutDir = Join-Path $D 'out'
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', $OutDir) @{ STUB_DEPS = $DynamicDeps }
    Report ($RC -ne 0) "package: VCRUNTIME140+api-ms (dumpbin) fails (rc=$RC)"
    Report ((Contains $OUT 'VCRUNTIME140.dll') -and (Contains $OUT 'api-ms-win-crt-runtime-l1-1-0.dll')) 'package: failure names both offending DLLs'
    Report (-not (Test-Path (Join-Path $OutDir 'kemon-agent-0.1.0-windows-x86_64.exe'))) 'package: no asset is produced on failure'

    # --- verify-imports: dynamic CRT fails, detected from the PE side -----------
    $D = Join-Path $Tmp 'vi-pe-dynamic'; Write-Sources $D
    Invoke-Script @('verify-imports', '--binary', (Join-Path $D 'kemon-agent-vcruntime.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'verify-imports: VCRUNTIME140 in PE imports fails even with clean dumpbin'

    $D = Join-Path $Tmp 'vi-pe-api'; Write-Sources $D
    Invoke-Script @('verify-imports', '--binary', (Join-Path $D 'kemon-agent-api-ms.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'verify-imports: api-ms-win-crt in PE imports fails even with clean dumpbin'

    # --- Case variants ------------------------------------------------------------
    $D = Join-Path $Tmp 'pkg-lower'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = 'vcruntime140.dll' }
    Report ($RC -ne 0) 'package: lowercase vcruntime140.dll fails'

    $D = Join-Path $Tmp 'pkg-prefix'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = 'api-ms-win-crt-time-l1-1-0.dll' }
    Report ($RC -ne 0) 'package: api-ms-win-crt-* fails'

    $D = Join-Path $Tmp 'pkg-vcruntime1'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = 'VCRUNTIME140_1.dll' }
    Report ($RC -ne 0) 'package: VCRUNTIME140_1.dll fails'

    $D = Join-Path $Tmp 'pkg-msvcp'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = 'MSVCP140.dll' }
    Report ($RC -ne 0) 'package: MSVCP140.dll fails'

    $D = Join-Path $Tmp 'pkg-apiother'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = 'api-ms-win-core-file-l1-1-0.dll KERNEL32.dll' }
    Report ($RC -eq 0) 'package: non-crt api-ms dll passes'

    # --- Fail-closed: dumpbin failing, dumpbin empty, dumpbin missing ------------
    $D = Join-Path $Tmp 'pkg-dumpbinfail'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_FAIL = '1'; STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'fail-closed: dumpbin exit != 0 fails'

    $D = Join-Path $Tmp 'pkg-emptystub'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = '' }
    Report ($RC -ne 0) 'fail-closed: dumpbin with no dependencies parsed fails (never vacuous pass)'

    # True "dumpbin not on PATH" case only when this host has no real dumpbin
    # reachable without the stub (CI runners keep it off PATH; a dev box with
    # VS can have it on PATH - there the case would exercise real dumpbin).
    $savedPath = $env:Path
    $env:Path = (($savedPath -split ';' | Where-Object { $_ -ne $StubBin }) -join ';')
    $realDumpbin = Get-Command dumpbin -ErrorAction SilentlyContinue
    $env:Path = $savedPath
    if (-not $realDumpbin) {
        $D = Join-Path $Tmp 'pkg-nodumpbin'; Write-Sources $D
        Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = $StaticDeps } -NoStub
        Report ($RC -ne 0) 'fail-closed: dumpbin not found fails'
    } else {
        Skip 'fail-closed: dumpbin not found fails (real dumpbin on PATH here)'
    }

    # --- Malformed inputs fail before copying -------------------------------------
    $D = Join-Path $Tmp 'pkg-missing'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'does-not-exist.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'inputs: missing binary fails'

    foreach ($V in @('', '1.0', 'v1.0.0', '01.0.0', '1.0.0.0', '../evil', '1.100.0', '1.0.100')) {
        $D = Join-Path $Tmp ("badver-" + ($V -replace '[^A-Za-z0-9]', '_'))
        Write-Sources $D
        Invoke-Script @('package', '--version', $V, '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = $StaticDeps }
        Report ($RC -ne 0) ("inputs: malformed version '{0}' fails" -f $V)
    }

    # --- verify-imports happy paths -------------------------------------------------
    $D = Join-Path $Tmp 'vi-static'; Write-Sources $D
    Invoke-Script @('verify-imports', '--binary', (Join-Path $D 'kemon-agent.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -eq 0) 'verify-imports: static binary passes'
    Report (Contains $OUT 'KERNEL32.dll') 'verify-imports: lists the imports it saw'

    # --- Unknown mode / unknown or duplicate option fails loudly ----------------------
    Invoke-Script @('frobnicate') @{}
    Report ($RC -ne 0) 'cli: unknown mode fails'

    $D = Join-Path $Tmp 'cli-unknown-opt'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out'), '--bogus', 'x') @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'cli: unknown option to package fails'
    Report (Contains $OUT 'unknown argument') 'cli: failure names the unknown argument'

    $D = Join-Path $Tmp 'cli-dup-opt'; Write-Sources $D
    Invoke-Script @('package', '--version', '0.1.0', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe'), '--out-dir', (Join-Path $D 'out')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'cli: duplicate option fails'
}
finally {
    Remove-Item -Recurse -Force $Tmp -ErrorAction SilentlyContinue
}

Write-Host "release-windows-test: $Passed passed, $Failed failed, $Skipped skipped"
if ($Failed -gt 0) { exit 1 }
# Success must exit 0 explicitly: the last native command the harness ran
# (a stub dumpbin case) leaves $LASTEXITCODE=1 behind, and pwsh propagates
# it as the step's exit code - all 31 cases passed yet CI failed the step
# (dry-run 51874400398).
$global:LASTEXITCODE = 0
exit 0
