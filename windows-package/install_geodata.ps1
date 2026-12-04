# L2J Mobius Interlude - geodata installer (Windows 10/11 x64, no admin rights needed)
# Puts the region files (X_Y.l2j) into game\data\geodata and turns pathfinding on.
#
# Two sources, tried in this order:
#   1. The geodata zip parts  L2Mobius-Geodata-Interlude-partNN-of-MM.zip  lying in this folder,
#      in .\geodata-parts, in .\geodata or in the parent folder (works without internet).
#   2. Download of the single region files from the open L2J geodata repository at a pinned
#      commit, every file is checked against the SHA256 in geodata-manifest.txt.
# Every installed file is verified against geodata-manifest.txt.
[CmdletBinding()]
param(
    [string]$PartsDir = '',     # extra folder with the zip parts
    [switch]$Download,          # skip the parts search and download
    [switch]$Force              # reinstall even if all files are already present and correct
)

$ErrorActionPreference = 'Stop'
$ProgressPreference    = 'SilentlyContinue'
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch { }

$Root     = $PSScriptRoot
$GeoDir   = Join-Path $Root 'game\data\geodata'
$Manifest = Join-Path $Root 'geodata-manifest.txt'
$GeoIni   = Join-Path $Root 'game\config\GeoEngine.ini'
$Commit   = '2e1fd8d8c0e2db4d4a7d81786aa97d1c717198ea'
$RepoRaw  = 'https://raw.githubusercontent.com/Zyno/L2J_Geodata_Hi5/' + $Commit + '/geodata/'
$RepoAlt  = 'https://github.com/Zyno/L2J_Geodata_Hi5/raw/' + $Commit + '/geodata/'

function Step([string]$m) { Write-Host ''; Write-Host "=== $m" -ForegroundColor Cyan }
function Ok([string]$m)   { Write-Host "    $m" -ForegroundColor Green }
function Warn2([string]$m){ Write-Host "    WARNING: $m" -ForegroundColor Yellow }
function Fail([string]$m) { throw $m }

Step 'Checking environment'
if (-not (Test-Path -LiteralPath $Manifest)) { Fail 'geodata-manifest.txt is missing. Re-extract the server zip fully.' }
if (-not (Test-Path -LiteralPath (Join-Path $Root 'game\config'))) { Fail 'game\config not found. Run this script from the server folder.' }
if ($Root -match '[^\u0020-\u007E]' -or $Root -match '\s') {
    Fail "The folder path '$Root' contains spaces or non-English characters. Move the folder to something like C:\L2Server."
}
if (-not (Test-Path -LiteralPath $GeoDir)) { New-Item -ItemType Directory -Path $GeoDir | Out-Null }

# manifest: file<TAB>size<TAB>sha256
$files = @()
foreach ($line in [IO.File]::ReadAllLines($Manifest)) {
    if ($line.StartsWith('#') -or $line.Trim() -eq '') { continue }
    $c = $line.Split("`t")
    $files += [pscustomobject]@{ Name = $c[0]; Size = [int64]$c[1]; Sha = $c[2].ToLowerInvariant() }
}
if ($files.Count -eq 0) { Fail 'geodata-manifest.txt is empty.' }
Ok ("Manifest: {0} regions, {1:N0} MB unpacked" -f $files.Count, (($files | Measure-Object Size -Sum).Sum / 1MB))

try {
    $ram = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB, 1)
    if ($ram -lt 7) { Warn2 "This PC has $ram GB RAM. With geodata the game server needs about 3 GB for Java plus the system; 8 GB or more is recommended." }
    else { Ok "RAM: $ram GB" }
} catch { }
$free = (Get-PSDrive -Name ($Root.Substring(0, 1))).Free
if ($free -lt 1500MB) { Fail "Not enough free disk space: need about 1.5 GB, have $([math]::Round($free / 1MB)) MB." }

function Test-Region($f) {
    $p = Join-Path $GeoDir $f.Name
    if (-not (Test-Path -LiteralPath $p)) { return $false }
    if ((Get-Item -LiteralPath $p).Length -ne $f.Size) { return $false }
    return ((Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant() -eq $f.Sha)
}

function Get-Missing {
    $bad = @()
    foreach ($f in $files) { if (-not (Test-Region $f)) { $bad += $f } }
    return $bad
}

Step 'Checking installed geodata'
$missing = @()
if ($Force) { $missing = $files } else { $missing = @(Get-Missing) }
if ($missing.Count -eq 0) { Ok 'All regions are already installed and verified.' }

# ---------------------------------------------------------------- 1. zip parts
if ($missing.Count -gt 0 -and -not $Download) {
    Step 'Looking for geodata zip parts'
    $dirs = @($Root, (Join-Path $Root 'geodata-parts'), (Join-Path $Root 'geodata'), (Split-Path $Root -Parent))
    if ($PartsDir) { $dirs = @($PartsDir) + $dirs }
    $parts = @()
    foreach ($d in $dirs) {
        if ($d -and (Test-Path -LiteralPath $d)) {
            $parts += @(Get-ChildItem -LiteralPath $d -Filter 'L2Mobius-Geodata-Interlude-part*-of-*.zip' -File -ErrorAction SilentlyContinue)
        }
    }
    $parts = @($parts | Sort-Object Name -Unique)
    if ($parts.Count -eq 0) { Write-Host '    no zip parts found, will download.' }
    else {
        Add-Type -AssemblyName System.IO.Compression
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        foreach ($z in $parts) {
            Write-Host "    unpacking $($z.Name)"
            $zip = [IO.Compression.ZipFile]::OpenRead($z.FullName)
            try {
                foreach ($e in $zip.Entries) {
                    if ($e.Name -eq '' -or $e.Name -notmatch '^\d+_\d+\.l2j$') { continue }
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $GeoDir $e.Name), $true)
                }
            } finally { $zip.Dispose() }
        }
        $missing = @(Get-Missing)
        if ($missing.Count -eq 0) { Ok 'All regions unpacked and verified.' }
        else { Warn2 ("{0} regions are still missing or damaged (not all parts found?), will download them." -f $missing.Count) }
    }
}

# ---------------------------------------------------------------- 2. download
function Get-One($f) {
    $dest = Join-Path $GeoDir $f.Name
    $curl = Join-Path $env:SystemRoot 'System32\curl.exe'
    foreach ($base in @($RepoRaw, $RepoAlt)) {
        try {
            $u = $base + $f.Name
            if (Test-Path -LiteralPath $curl) {
                & $curl -L --fail --retry 3 --retry-delay 3 --ssl-no-revoke -s -o $dest $u
                if ($LASTEXITCODE -ne 0) { throw "curl exit code $LASTEXITCODE" }
            } else {
                Invoke-WebRequest -Uri $u -OutFile $dest -UseBasicParsing
            }
            if (Test-Region $f) { return $true }
            throw 'size or SHA256 mismatch'
        } catch {
            Warn2 "$($f.Name): $($_.Exception.Message)"
            if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Force -ErrorAction SilentlyContinue }
        }
    }
    return $false
}

if ($missing.Count -gt 0) {
    Step ("Downloading {0} regions from github.com/Zyno/L2J_Geodata_Hi5 (commit {1})" -f $missing.Count, $Commit.Substring(0, 10))
    Write-Host ("    about {0:N0} MB, this takes several minutes; run the script again if it is interrupted." -f (($missing | Measure-Object Size -Sum).Sum / 1MB))
    $n = 0
    foreach ($f in $missing) {
        $n++
        Write-Host ("    [{0}/{1}] {2}" -f $n, $missing.Count, $f.Name)
        if (-not (Get-One $f)) { Fail "Could not download $($f.Name). Check the internet connection and run install_geodata.bat again, or use the zip parts (see README_RU.txt)." }
    }
    $missing = @(Get-Missing)
    if ($missing.Count -gt 0) { Fail ("{0} regions failed verification." -f $missing.Count) }
    Ok 'All regions downloaded and verified.'
}

# ---------------------------------------------------------------- config
Step 'Enabling geodata and pathfinding'
if (Test-Path -LiteralPath $GeoIni) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    $t = [IO.File]::ReadAllText($GeoIni)
    $re = New-Object System.Text.RegularExpressions.Regex('(?m)^(\s*PathFinding\s*=)[^\r\n]*')
    if ($re.IsMatch($t)) { $t = $re.Replace($t, '${1} 2', 1); [IO.File]::WriteAllText($GeoIni, $t, $enc); Ok 'game\config\GeoEngine.ini: PathFinding = 2' }
    else { Warn2 'PathFinding not found in GeoEngine.ini' }
}
$jc = Join-Path $Root 'game\java.cfg'
if (Test-Path -LiteralPath $jc) {
    $j = [IO.File]::ReadAllText($jc)
    if ($j -match '-Xmx(\d+)([mMgG])') {
        $mb = [int]$Matches[1]; if ($Matches[2] -match '[gG]') { $mb = $mb * 1024 }
        if ($mb -lt 3500) { Warn2 'game\java.cfg has less than 4 GB heap (-Xmx). Geodata needs -Xmx4g, otherwise the server hangs while loading. Set -Xmx4g.' }
        else { Ok 'game\java.cfg heap is large enough for geodata.' }
    }
}

Write-Host ''
Write-Host '============================================================' -ForegroundColor Green
Write-Host (' GEODATA INSTALLED: {0} regions in game\data\geodata' -f $files.Count) -ForegroundColor Green
Write-Host ' Restart the game server (stop_all.bat, start_all.bat).' -ForegroundColor Green
Write-Host ' In game\log\java0.log you should see: GeoEngine: Loaded 163 regions.' -ForegroundColor Green
Write-Host '============================================================' -ForegroundColor Green
