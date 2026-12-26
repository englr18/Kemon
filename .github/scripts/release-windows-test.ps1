#Requires -Version 5.1
<#
.SYNOPSIS
  Test harness for release-windows.ps1 (issue #34 / W3, exe prep #38).

.DESCRIPTION
  Exercises package + verify-imports + verify against fixture PEs (real
  PE bytes: one import each, plus a real .rsrc with RT_ICON/RT_GROUP_ICON/
  RT_VERSION for the #38 cases) and a stub `dumpbin` on PATH whose
  /DEPENDENTS output mimics the real format. The script's CRT proof unions
  the PE-parsed imports with the dumpbin-parsed imports, so cases drive
  detection from either side; the #38 reader unit cases dot-source the
  script and read subsystem/version/icon back from the fixture bytes.
  Never builds the real agent. Exits 0 when all pass.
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

# --- Fixture PE writer (#38: real .rsrc with RT_ICON/RT_GROUP_ICON/RT_VERSION) --
# PowerShell traps avoided by building into caller-owned List[byte]s: returning
# byte[] through the pipeline unrolls it, and a byte[] passed to an untyped
# parameter spreads into per-byte arguments. Typed List[byte] parameters and
# ArrayList child collections keep every payload intact.
function Add-U16ToList([System.Collections.Generic.List[byte]]$List, [uint16]$Value) {
    $List.AddRange([System.BitConverter]::GetBytes($Value))
}
function Add-U32ToList([System.Collections.Generic.List[byte]]$List, [uint32]$Value) {
    $List.AddRange([System.BitConverter]::GetBytes($Value))
}
function Add-Pad4ToList([System.Collections.Generic.List[byte]]$List) {
    while ($List.Count % 4 -ne 0) { $List.Add([byte]0) }
}
function Add-WideStringToList([System.Collections.Generic.List[byte]]$List, [string]$Value) {
    $List.AddRange([System.Text.Encoding]::Unicode.GetBytes($Value))
    Add-U16ToList $List ([uint16]0)
}
function Set-U16At([System.Collections.Generic.List[byte]]$List, [int]$Offset, [uint16]$Value) {
    $b = [System.BitConverter]::GetBytes($Value)
    $List[$Offset] = $b[0]; $List[$Offset + 1] = $b[1]
}
function Set-U32At([System.Collections.Generic.List[byte]]$List, [int]$Offset, [uint32]$Value) {
    $b = [System.BitConverter]::GetBytes($Value)
    for ($i = 0; $i -lt 4; $i++) { $List[$Offset + $i] = $b[$i] }
}

function Add-VersionStringEntry([System.Collections.Generic.List[byte]]$List, [string]$Key, [string]$Value) {
    $start = $List.Count
    Add-U16ToList $List ([uint16]0)
    Add-U16ToList $List ([uint16]($Value.Length + 1))
    Add-U16ToList $List ([uint16]1)
    Add-WideStringToList $List $Key
    Add-Pad4ToList $List
    Add-WideStringToList $List $Value
    Set-U16At $List $start ([uint16]($List.Count - $start))
}

function Add-VersionStringTable([System.Collections.Generic.List[byte]]$List, [string]$LangCp, [hashtable]$Strings) {
    $start = $List.Count
    Add-U16ToList $List ([uint16]0)
    Add-U16ToList $List ([uint16]0)
    Add-U16ToList $List ([uint16]1)
    Add-WideStringToList $List $LangCp
    Add-Pad4ToList $List
    foreach ($k in $Strings.Keys) {
        Add-Pad4ToList $List
        Add-VersionStringEntry $List $k $Strings[$k]
    }
    Set-U16At $List $start ([uint16]($List.Count - $start))
}

function Add-VersionBlock([System.Collections.Generic.List[byte]]$List, [string]$Key,
                         [uint16]$ValueLength, [uint16]$Type, [byte[]]$ValueBytes,
                         [System.Collections.ArrayList]$Children) {
    $start = $List.Count
    Add-U16ToList $List ([uint16]0)
    Add-U16ToList $List $ValueLength
    Add-U16ToList $List $Type
    Add-WideStringToList $List $Key
    Add-Pad4ToList $List
    if ($null -ne $ValueBytes) { $List.AddRange([byte[]]$ValueBytes) }
    if ($null -ne $Children) {
        foreach ($child in $Children) {
            Add-Pad4ToList $List
            $List.AddRange([byte[]]$child)
        }
    }
    Set-U16At $List $start ([uint16]($List.Count - $start))
}

function Add-VersionBlob([System.Collections.Generic.List[byte]]$List, [string]$Version) {
    $p = $Version -split '\.'
    $major = [int]$p[0]; $minor = [int]$p[1]; $patch = [int]$p[2]
    $ms = [uint32](($major -shl 16) -bor $minor)
    $ls = [uint32](($patch -shl 16) -bor 0)

    $ffi = New-Object System.Collections.Generic.List[byte]
    Add-U32ToList $ffi ([Convert]::ToUInt32('FEEF04BD', 16))  # dwSignature
    Add-U32ToList $ffi ([uint32]0x00010000)                   # dwStrucVersion 1.0
    Add-U32ToList $ffi $ms; Add-U32ToList $ffi $ls            # dwFileVersion
    Add-U32ToList $ffi $ms; Add-U32ToList $ffi $ls            # dwProductVersion
    Add-U32ToList $ffi ([uint32]0x3F)                         # dwFileFlagsMask
    Add-U32ToList $ffi ([uint32]0)                            # dwFileFlags
    Add-U32ToList $ffi ([uint32]4)                            # dwFileOS = NT Windows32
    Add-U32ToList $ffi ([uint32]1)                            # dwFileType = VFT_APP
    Add-U32ToList $ffi ([uint32]0)                            # dwFileSubtype
    Add-U32ToList $ffi ([uint32]0); Add-U32ToList $ffi ([uint32]0)  # dwFileDate

    $strings = @{
        'FileVersion'      = "$Version.0"
        'ProductVersion'   = "$Version.0"
        'ProductName'      = 'Kemon'
        'FileDescription'  = 'Kemon desktop agent'
        'OriginalFilename' = 'kemon-agent.exe'
        'InternalName'     = 'kemon-agent'
    }
    $tableList = New-Object System.Collections.Generic.List[byte]
    Add-VersionStringTable $tableList '040904B0' $strings
    $sfiChildren = New-Object System.Collections.ArrayList
    [void]$sfiChildren.Add($tableList.ToArray())
    $sfiList = New-Object System.Collections.Generic.List[byte]
    Add-VersionBlock $sfiList 'StringFileInfo' ([uint16]0) ([uint16]1) $null $sfiChildren

    $varVal = New-Object System.Collections.Generic.List[byte]
    Add-U16ToList $varVal ([uint16]0x0409)
    Add-U16ToList $varVal ([uint16]0x04B0)
    $emptyChildren = New-Object System.Collections.ArrayList
    $transList = New-Object System.Collections.Generic.List[byte]
    Add-VersionBlock $transList 'Translation' ([uint16]4) ([uint16]0) $varVal.ToArray() $emptyChildren
    $vfiChildren = New-Object System.Collections.ArrayList
    [void]$vfiChildren.Add($transList.ToArray())
    $vfiList = New-Object System.Collections.Generic.List[byte]
    Add-VersionBlock $vfiList 'VarFileInfo' ([uint16]0) ([uint16]1) $null $vfiChildren

    $rootChildren = New-Object System.Collections.ArrayList
    [void]$rootChildren.Add($sfiList.ToArray())
    [void]$rootChildren.Add($vfiList.ToArray())
    Add-VersionBlock $List 'VS_VERSION_INFO' ([uint16]52) ([uint16]0) $ffi.ToArray() $rootChildren
}

# Fixture PE (PE32+): .idata (one import) and, unless -HasResource $false, a
# .rsrc carrying one RT_ICON (fake PNG payload), RT_GROUP_ICON and RT_VERSION
# (version blob for $Version). $Subsystem is the optional-header subsystem.
function Write-FixtureExe([string]$Path, [string]$DllName,
                          [uint16]$Subsystem = [uint16]2,
                          [string]$Version = '0.1.0',
                          [bool]$HasResource = $true) {
    $rsrcBytes = $null
    if ($HasResource) {
        $iconPayload = New-Object 'System.Collections.Generic.List[byte]'
        $iconPayload.AddRange([byte[]](137, 80, 78, 71, 13, 10, 26, 10))
        for ($i = 0; $i -lt 32; $i++) { $iconPayload.Add([byte]0) }
        $iconArray = $iconPayload.ToArray()

        $group = New-Object System.Collections.Generic.List[byte]
        Add-U16ToList $group ([uint16]0); Add-U16ToList $group ([uint16]1); Add-U16ToList $group ([uint16]1)
        $group.Add([byte]0); $group.Add([byte]0); $group.Add([byte]0); $group.Add([byte]0)
        Add-U16ToList $group ([uint16]1); Add-U16ToList $group ([uint16]32)
        Add-U32ToList $group ([uint32]$iconArray.Length)
        Add-U16ToList $group ([uint16]1)
        $groupArray = $group.ToArray()

        $verList = New-Object System.Collections.Generic.List[byte]
        Add-VersionBlob $verList $Version
        $verArray = $verList.ToArray()

        $payloads = @{ 3 = $iconArray; 14 = $groupArray; 16 = $verArray }
        $types = @(3, 14, 16)
        $rsrc = New-Object System.Collections.Generic.List[byte]
        $secVA = 0x2000
        Add-U32ToList $rsrc ([uint32]0); Add-U32ToList $rsrc ([uint32]0)
        Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]0)
        Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]$types.Count)
        $l1EntriesOff = $rsrc.Count
        foreach ($t in $types) { Add-U32ToList $rsrc ([uint32]$t); Add-U32ToList $rsrc ([uint32]0) }
        $l2DirOffs = @{}; $l2EntryOffs = @{}
        foreach ($t in $types) {
            $l2DirOffs[$t] = $rsrc.Count
            Add-U32ToList $rsrc ([uint32]0); Add-U32ToList $rsrc ([uint32]0)
            Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]0)
            Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]1)
            $l2EntryOffs[$t] = $rsrc.Count
            Add-U32ToList $rsrc ([uint32]1); Add-U32ToList $rsrc ([uint32]0)
        }
        $l3DirOffs = @{}; $l3EntryOffs = @{}; $dataEntryOffs = @{}
        foreach ($t in $types) {
            $l3DirOffs[$t] = $rsrc.Count
            Add-U32ToList $rsrc ([uint32]0); Add-U32ToList $rsrc ([uint32]0)
            Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]0)
            Add-U16ToList $rsrc ([uint16]0); Add-U16ToList $rsrc ([uint16]1)
            $l3EntryOffs[$t] = $rsrc.Count
            Add-U32ToList $rsrc ([uint32]0x409); Add-U32ToList $rsrc ([uint32]0)
        }
        foreach ($t in $types) { $dataEntryOffs[$t] = $rsrc.Count; $rsrc.AddRange((New-Object byte[] 16)) }
        $payloadOffs = @{}
        foreach ($t in $types) {
            while ($rsrc.Count % 4 -ne 0) { $rsrc.Add([byte]0) }
            $payloadOffs[$t] = $rsrc.Count
            $rsrc.AddRange([byte[]]$payloads[$t])
        }
        for ($i = 0; $i -lt $types.Count; $i++) {
            $t = $types[$i]
            Set-U32At $rsrc ($l1EntriesOff + $i * 8 + 4) ([uint32](0x80000000 -bor [uint32]$l2DirOffs[$t]))
            Set-U32At $rsrc ($l2EntryOffs[$t] + 4) ([uint32](0x80000000 -bor [uint32]$l3DirOffs[$t]))
            Set-U32At $rsrc ($l3EntryOffs[$t] + 4) ([uint32]$dataEntryOffs[$t])
            $de = $dataEntryOffs[$t]
            Set-U32At $rsrc $de ([uint32]($secVA + $payloadOffs[$t]))
            Set-U32At $rsrc ($de + 4) ([uint32]$payloads[$t].Length)
        }
        $rsrcBytes = $rsrc.ToArray()
    }

    $numSections = if ($HasResource) { 2 } else { 1 }
    $rsrcRawSize = 0
    if ($HasResource) { $rsrcRawSize = [int][Math]::Ceiling($rsrcBytes.Length / 512.0) * 512 }
    $fileLen = if ($HasResource) { 0x1200 + $rsrcRawSize } else { 0x1200 }
    $bytes = New-Object byte[] $fileLen
    $bytes[0] = 0x4D; $bytes[1] = 0x5A                                    # MZ
    [System.BitConverter]::GetBytes([int]0x80).CopyTo($bytes, 0x3C)      # e_lfanew
    $pe = 0x80
    ([byte[]]@(0x50, 0x45, 0x00, 0x00)).CopyTo($bytes, $pe)             # "PE\0\0"
    [System.BitConverter]::GetBytes([uint16]0x8664).CopyTo($bytes, $pe + 4)   # Machine
    [System.BitConverter]::GetBytes([uint16]$numSections).CopyTo($bytes, $pe + 6)
    [System.BitConverter]::GetBytes([uint16]240).CopyTo($bytes, $pe + 20)     # SizeOfOptionalHeader
    [System.BitConverter]::GetBytes([uint16]0x23).CopyTo($bytes, $pe + 22)    # EXECUTABLE|LARGE_ADDRESS
    $opt = $pe + 24
    [System.BitConverter]::GetBytes([uint16]0x20B).CopyTo($bytes, $opt)       # PE32+
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $opt + 16) # AddressOfEntryPoint
    [System.BitConverter]::GetBytes([uint32]0x200).CopyTo($bytes, $opt + 20)  # BaseOfCode
    [System.BitConverter]::GetBytes([uint64]0x140000000).CopyTo($bytes, $opt + 24) # ImageBase
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $opt + 32) # SectionAlignment
    [System.BitConverter]::GetBytes([uint32]0x200).CopyTo($bytes, $opt + 36)  # FileAlignment
    [System.BitConverter]::GetBytes([uint16]6).CopyTo($bytes, $opt + 40)      # OS major
    [System.BitConverter]::GetBytes([uint16]6).CopyTo($bytes, $opt + 48)      # subsystem version major
    [System.BitConverter]::GetBytes([uint32]0x3000).CopyTo($bytes, $opt + 56) # SizeOfImage
    [System.BitConverter]::GetBytes([uint32]0x400).CopyTo($bytes, $opt + 60)  # SizeOfHeaders
    [System.BitConverter]::GetBytes($Subsystem).CopyTo($bytes, $opt + 68)     # Subsystem
    [System.BitConverter]::GetBytes([uint64]0x100000).CopyTo($bytes, $opt + 72)
    [System.BitConverter]::GetBytes([uint64]0x1000).CopyTo($bytes, $opt + 80)
    [System.BitConverter]::GetBytes([uint64]0x100000).CopyTo($bytes, $opt + 88)
    [System.BitConverter]::GetBytes([uint64]0x1000).CopyTo($bytes, $opt + 96)
    [System.BitConverter]::GetBytes([uint32]16).CopyTo($bytes, $opt + 108)    # NumberOfRvaAndSizes
    $dir = $opt + 112 + 8                                                  # import dir (index 1)
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $dir)
    [System.BitConverter]::GetBytes([uint32]40).CopyTo($bytes, $dir + 4)
    if ($HasResource) {
        $resDir = $opt + 112 + 16                                          # resource dir (index 2)
        [System.BitConverter]::GetBytes([uint32]0x2000).CopyTo($bytes, $resDir)
        [System.BitConverter]::GetBytes([uint32]$rsrcBytes.Length).CopyTo($bytes, $resDir + 4)
    }
    $sec = $opt + 240
    ([byte[]]@(0x2E, 0x69, 0x64, 0x61, 0x74, 0x61, 0x00, 0x00)).CopyTo($bytes, $sec)  # ".idata\0\0"
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $sec + 8)   # VirtualSize
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $sec + 12)  # VirtualAddress
    [System.BitConverter]::GetBytes([uint32]4096).CopyTo($bytes, $sec + 16)    # SizeOfRawData
    [System.BitConverter]::GetBytes([uint32]0x200).CopyTo($bytes, $sec + 20)   # PointerToRawData
    [System.BitConverter]::GetBytes([uint32]0x40000040).CopyTo($bytes, $sec + 36)
    if ($HasResource) {
        $sec2 = $sec + 40
        ([byte[]]@(0x2E, 0x72, 0x73, 0x72, 0x63, 0x00, 0x00, 0x00)).CopyTo($bytes, $sec2)  # ".rsrc\0\0\0"
        [System.BitConverter]::GetBytes([uint32]$rsrcBytes.Length).CopyTo($bytes, $sec2 + 8)
        [System.BitConverter]::GetBytes([uint32]0x2000).CopyTo($bytes, $sec2 + 12)
        [System.BitConverter]::GetBytes([uint32]$rsrcRawSize).CopyTo($bytes, $sec2 + 16)
        [System.BitConverter]::GetBytes([uint32]0x1200).CopyTo($bytes, $sec2 + 20)
        [System.BitConverter]::GetBytes([uint32]0x40000040).CopyTo($bytes, $sec2 + 36)
    }
    $desc = 0x200                                                          # RVA 0x1000
    [System.BitConverter]::GetBytes([uint32]0x1100).CopyTo($bytes, $desc)          # OriginalFirstThunk
    [System.BitConverter]::GetBytes([uint32]0x1050).CopyTo($bytes, $desc + 12)     # Name RVA
    [System.BitConverter]::GetBytes([uint32]0x1000).CopyTo($bytes, $desc + 16)     # FirstThunk
    # dll name at RVA 0x1050 -> file 0x250
    [System.Text.Encoding]::ASCII.GetBytes($DllName).CopyTo($bytes, 0x250)
    if ($HasResource) { $rsrcBytes.CopyTo($bytes, 0x1200) }
    [System.IO.File]::WriteAllBytes($Path, $bytes)
}

function Write-Sources([string]$Dir) {
    New-Item -ItemType Directory -Path $Dir -Force | Out-Null
    Write-FixtureExe (Join-Path $Dir 'kemon-agent.exe') 'KERNEL32.dll'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-vcruntime.exe') 'VCRUNTIME140.dll'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-api-ms.exe') 'api-ms-win-crt-runtime-l1-1-0.dll'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-console.exe') 'KERNEL32.dll' -Subsystem ([uint16]3)
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-vermismatch.exe') 'KERNEL32.dll' -Version '9.9.9'
    Write-FixtureExe (Join-Path $Dir 'kemon-agent-noresource.exe') 'KERNEL32.dll' -HasResource $false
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

    # --- #38 exe-prep reader unit cases (dot-sourced, no main) -----------------
    # Subsystem readback from real fixture bytes; version strings + fixed-info
    # versions parsed from the fixture's RT_VERSION blob.
    $D = Join-Path $Tmp 'reader'
    Write-Sources $D
    $sub = Get-PeSubsystem (Join-Path $D 'kemon-agent.exe')
    Report ($sub -eq 2) "pe: subsystem 2 (WINDOWS_GUI) read"
    $subC = Get-PeSubsystem (Join-Path $D 'kemon-agent-console.exe')
    Report ($subC -eq 3) 'pe: subsystem 3 (WINDOWS_CUI) read'
    $vi = Get-PeVersionInfo (Join-Path $D 'kemon-agent.exe')
    Report ($vi.FileVersion -eq '0.1.0.0') "pe: FileVersion read (got '$($vi.FileVersion)')"
    Report ($vi.ProductVersion -eq '0.1.0.0') "pe: ProductVersion read (got '$($vi.ProductVersion)')"
    Report ($vi.ProductName -eq 'Kemon') "pe: ProductName read (got '$($vi.ProductName)')"
    Report ($vi.FileDescription -eq 'Kemon desktop agent') "pe: FileDescription read (got '$($vi.FileDescription)')"
    Report ($vi.FileVersionRaw -eq '0.1.0.0') "pe: fixed FileVersion read (got '$($vi.FileVersionRaw)')"
    Report ($vi.ProductVersionRaw -eq '0.1.0.0') "pe: fixed ProductVersion read (got '$($vi.ProductVersionRaw)')"
    $icon = Get-PeIcon (Join-Path $D 'kemon-agent.exe')
    Report ($null -ne $icon -and $icon.Length -gt 0) 'pe: RT_ICON payload read'
    Report ($icon.Length -ge 8 -and $icon[0] -eq 137 -and $icon[1] -eq 80 -and $icon[2] -eq 78 -and $icon[3] -eq 71) 'pe: RT_ICON payload is PNG data'
    $groupIcon = Get-PeIconGroup (Join-Path $D 'kemon-agent.exe')
    Report ($groupIcon.Length -ge 14) 'pe: RT_GROUP_ICON header read'
    $group = Get-PeIconGroup (Join-Path $D 'kemon-agent.exe')
    Report ($null -ne $group -and $group.Length -gt 0) 'pe: RT_GROUP_ICON payload read'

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

    # --- #38 package: exe-prep proof (subsystem, version, icon) ------------------
    # The package step now proves all three #38 properties from the binary
    # before copying; each failure names its evidence and produces no asset.
    $D = Join-Path $Tmp 'pkg-subsystem'; Write-Sources $D
    $OutDir = Join-Path $D 'out'
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent-console.exe'), '--out-dir', $OutDir) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) "package: console subsystem (3) fails (rc=$RC)"
    Report (Contains $OUT 'subsystem') 'package: subsystem failure names the subsystem'
    Report (-not (Test-Path (Join-Path $OutDir 'kemon-agent-0.1.0-windows-x86_64.exe'))) 'package: subsystem failure produces no asset'

    $D = Join-Path $Tmp 'pkg-vermismatch'; Write-Sources $D
    $OutDir = Join-Path $D 'out'
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent-vermismatch.exe'), '--out-dir', $OutDir) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) "package: version mismatch (9.9.9 vs 0.1.0) fails (rc=$RC)"
    Report ((-not (Test-Path (Join-Path $OutDir 'kemon-agent-0.1.0-windows-x86_64.exe')))) 'package: version failure produces no asset'

    $D = Join-Path $Tmp 'pkg-noresource'; Write-Sources $D
    $OutDir = Join-Path $D 'out'
    Invoke-Script @('package', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent-noresource.exe'), '--out-dir', $OutDir) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) "package: missing resource directory fails (rc=$RC)"
    Report ((-not (Test-Path (Join-Path $OutDir 'kemon-agent-0.1.0-windows-x86_64.exe')))) 'package: missing-resource failure produces no asset'

    $D = Join-Path $Tmp 'vi-subsystem'; Write-Sources $D
    Invoke-Script @('verify-imports', '--binary', (Join-Path $D 'kemon-agent-console.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'verify-imports: console subsystem fails'

    # verify (canonical #38 entry point) against the good fixture, and a
    # version-mismatched binary that must fail the version match.
    $D = Join-Path $Tmp 'verify-good'; Write-Sources $D
    Invoke-Script @('verify', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -eq 0) "verify: matching binary passes (rc=$RC)"
    Report (Contains $OUT 'verify OK') 'verify: logs the verify proof'

    $D = Join-Path $Tmp 'verify-mismatch'; Write-Sources $D
    Invoke-Script @('verify', '--version', '0.1.0', '--binary', (Join-Path $D 'kemon-agent-vermismatch.exe')) @{ STUB_DEPS = $StaticDeps }
    Report ($RC -ne 0) 'verify: version mismatch fails'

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
