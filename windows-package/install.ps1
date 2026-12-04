# L2J Mobius Interlude - one-time installer (Windows 10/11 x64, no admin rights needed)
# Downloads portable Java 27 (Eclipse Temurin) and MariaDB 11.8, prepares the database.
[CmdletBinding()]
param(
    [switch]$ResetDb   # drop and re-import the database (DELETES all accounts/characters)
)

$ErrorActionPreference = 'Stop'
$ProgressPreference    = 'SilentlyContinue'
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch { }

# ---------------------------------------------------------------- pinned versions
$JdkFile   = 'OpenJDK27U-jdk_x64_windows_hotspot_27.0.1.1_4.zip'
$JdkSha256 = 'e3e9ac4d0f9213ae8b79021063bcfe3111aabf42b94b9a28e836fe75e719fd87'
$JdkUrls   = @(
    'https://github.com/adoptium/temurin27-binaries/releases/download/jdk-27.0.1.1%2B4/OpenJDK27U-jdk_x64_windows_hotspot_27.0.1.1_4.zip',
    'https://api.adoptium.net/v3/binary/version/jdk-27.0.1.1%2B4/windows/x64/jdk/hotspot/normal/eclipse'
)
$MdbFile   = 'mariadb-11.8.9-winx64.zip'
$MdbSha256 = '830c46727d9278eae212ae3eca44eeb9e71b2a68704e95f344a64fba7b1963f5'
$MdbUrls   = @(
    'https://archive.mariadb.org/mariadb-11.8.9/winx64-packages/mariadb-11.8.9-winx64.zip',
    'https://downloads.mariadb.org/rest-api/mariadb/11.8.9/mariadb-11.8.9-winx64.zip'
)
$DbName = 'l2jmobiusinterlude'
$DbUser = 'l2j'
$DbPass = 'l2j_local'

# ---------------------------------------------------------------- paths
$Root     = $PSScriptRoot
$Runtime  = Join-Path $Root 'runtime'
$Downl    = Join-Path $Runtime 'downloads'
$JavaDir  = Join-Path $Runtime 'java'
$MdbDir   = Join-Path $Runtime 'mariadb'
$DataDir  = Join-Path $Runtime 'data'
$MyIni    = Join-Path $Runtime 'my.ini'
$PortFile = Join-Path $Runtime 'db.port'
$Tmp      = Join-Path $Runtime 'tmp'

function Step([string]$m) { Write-Host ''; Write-Host "=== $m" -ForegroundColor Cyan }
function Ok([string]$m)   { Write-Host "    $m" -ForegroundColor Green }
function Warn2([string]$m){ Write-Host "    WARNING: $m" -ForegroundColor Yellow }

function Fail([string]$m) { throw $m }

# ---------------------------------------------------------------- sanity checks
Step 'Checking environment'
if (-not [Environment]::Is64BitOperatingSystem) { Fail '64-bit Windows is required.' }
if ($Root -match '[^\u0020-\u007E]' -or $Root -match '\s') {
    Fail "The folder path '$Root' contains spaces or non-English characters. Move the folder to something like C:\L2Server and run install.bat again."
}
foreach ($d in @($Runtime, $Downl, $Tmp)) { if (-not (Test-Path -LiteralPath $d)) { New-Item -ItemType Directory -Path $d | Out-Null } }
foreach ($f in @('libs\GameServer.jar', 'libs\LoginServer.jar', 'db_installer\sql\login', 'db_installer\sql\game')) {
    if (-not (Test-Path -LiteralPath (Join-Path $Root $f))) { Fail "Package is incomplete: '$f' is missing. Re-extract the zip fully." }
}
Ok "Folder: $Root"
$reuseBits = @()
if (Test-Path -LiteralPath (Join-Path $Downl $JdkFile)) { $reuseBits += 'Java zip in runtime\downloads' }
if (Test-Path -LiteralPath (Join-Path $Downl $MdbFile)) { $reuseBits += 'MariaDB zip in runtime\downloads' }
if (Test-Path -LiteralPath (Join-Path $JavaDir 'bin\java.exe')) { $reuseBits += 'runtime\java' }
if (Test-Path -LiteralPath (Join-Path $MdbDir 'bin\mariadbd.exe')) { $reuseBits += 'runtime\mariadb' }
if ($reuseBits.Count -gt 0) { Ok ('Existing runtime found, will reuse: ' + ($reuseBits -join ', ')) }

# ---------------------------------------------------------------- helpers
function Get-Verified([string[]]$Urls, [string]$Dest, [string]$Sha) {
    if (Test-Path -LiteralPath $Dest) {
        if ((Get-FileHash -LiteralPath $Dest -Algorithm SHA256).Hash -eq $Sha) { Ok 'Already downloaded, checksum OK.'; return }
        Remove-Item -LiteralPath $Dest -Force
    }
    $curl = Join-Path $env:SystemRoot 'System32\curl.exe'
    foreach ($u in $Urls) {
        try {
            Write-Host "    downloading $u"
            if (Test-Path -LiteralPath $curl) {
                & $curl -L --fail --retry 3 --retry-delay 3 --ssl-no-revoke -o $Dest $u
                if ($LASTEXITCODE -ne 0) { throw "curl exit code $LASTEXITCODE" }
            } else {
                Invoke-WebRequest -Uri $u -OutFile $Dest -UseBasicParsing
            }
            $h = (Get-FileHash -LiteralPath $Dest -Algorithm SHA256).Hash
            if ($h -ne $Sha) { throw "SHA256 mismatch (got $h, expected $Sha)" }
            Ok 'Download OK, SHA256 verified.'
            return
        } catch {
            Warn2 "download failed: $($_.Exception.Message)"
            if (Test-Path -LiteralPath $Dest) { Remove-Item -LiteralPath $Dest -Force -ErrorAction SilentlyContinue }
        }
    }
    Fail "Could not download $([IO.Path]::GetFileName($Dest)). Check your internet connection / antivirus / proxy and run install.bat again."
}

function Expand-ZipTo([string]$Zip, [string]$Target) {
    $stage = "$Target.extract"
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::ExtractToDirectory($Zip, $stage)
    $inner = @(Get-ChildItem -LiteralPath $stage -Directory)
    if ($inner.Count -ne 1) { Fail "Unexpected archive layout in $Zip" }
    if (Test-Path -LiteralPath $Target) { Remove-Item -LiteralPath $Target -Recurse -Force }
    Move-Item -LiteralPath $inner[0].FullName -Destination $Target
    Remove-Item -LiteralPath $stage -Recurse -Force
}

# Runs a native program, optional stdin file; returns @{Code=..;Out=..;Err=..}
function Run-Native([string]$Exe, [string[]]$ArgList, [string]$StdinFile = '') {
    $o = Join-Path $Tmp 'run_out.txt'; $e = Join-Path $Tmp 'run_err.txt'
    Remove-Item -LiteralPath $o, $e -Force -ErrorAction SilentlyContinue
    $sp = @{ FilePath = $Exe; ArgumentList = $ArgList; Wait = $true; PassThru = $true; NoNewWindow = $true
             RedirectStandardOutput = $o; RedirectStandardError = $e }
    if ($StdinFile) { $sp.RedirectStandardInput = $StdinFile }
    $p = Start-Process @sp
    $out = ''; $err = ''
    if (Test-Path -LiteralPath $o) { $out = [IO.File]::ReadAllText($o) }
    if (Test-Path -LiteralPath $e) { $err = [IO.File]::ReadAllText($e) }
    return @{ Code = $p.ExitCode; Out = $out; Err = $err }
}

function Set-IniValue([string]$File, [string]$Key, [string]$Value) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    $t   = [IO.File]::ReadAllText($File)
    $re  = New-Object System.Text.RegularExpressions.Regex('(?m)^(\s*' + [regex]::Escape($Key) + '\s*=)[^\r\n]*')
    if (-not $re.IsMatch($t)) { Fail "Key '$Key' not found in $File" }
    $t = $re.Replace($t, ('${1} ' + $Value.Replace('$', '$$')), 1)
    [IO.File]::WriteAllText($File, $t, $enc)
}

# ---------------------------------------------------------------- 1. Java
Step 'Java 27 (Eclipse Temurin, portable)'
$javaExe = Join-Path $JavaDir 'bin\java.exe'
$javaOk = $false
if (Test-Path -LiteralPath $javaExe) {
    $r = Run-Native $javaExe @('-version')
    if ($r.Code -eq 0 -and ($r.Err + $r.Out) -match '27\.0\.1') { $javaOk = $true }
}
if ($javaOk) { Ok 'Java already installed in runtime\java' } else {
    $zip = Join-Path $Downl $JdkFile
    Get-Verified $JdkUrls $zip $JdkSha256
    Write-Host '    unpacking (1-2 minutes)...'
    Expand-ZipTo $zip $JavaDir
    $r = Run-Native $javaExe @('-version')
    if ($r.Code -ne 0) { Fail "java.exe does not start: $($r.Err)" }
    Ok (($r.Err + $r.Out).Trim().Split("`n")[0])
}

# ---------------------------------------------------------------- 2. MariaDB
Step 'MariaDB 11.8 (portable)'
$mdbd   = Join-Path $MdbDir 'bin\mariadbd.exe'
$mdbCli = Join-Path $MdbDir 'bin\mariadb.exe'
$mdbAdm = Join-Path $MdbDir 'bin\mariadb-admin.exe'
$mdbIns = Join-Path $MdbDir 'bin\mariadb-install-db.exe'
if (Test-Path -LiteralPath $mdbd) { Ok 'MariaDB already unpacked in runtime\mariadb' } else {
    $zip = Join-Path $Downl $MdbFile
    Get-Verified $MdbUrls $zip $MdbSha256
    Write-Host '    unpacking (1-2 minutes)...'
    Expand-ZipTo $zip $MdbDir
    if (-not (Test-Path -LiteralPath $mdbd)) { Fail 'mariadbd.exe not found after unpacking.' }
}

# ---------------------------------------------------------------- 3. port
Step 'Database port'
$busy = @([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() | ForEach-Object { $_.Port })
if (Test-Path -LiteralPath $PortFile) {
    $Port = [int]([IO.File]::ReadAllText($PortFile).Trim())
    Ok "Re-using port $Port (runtime\db.port)"
} else {
    $Port = 3306
    while ($busy -contains $Port) { $Port++ }
    if ($Port -ne 3306) { Warn2 "Port 3306 is busy (another MariaDB/MySQL, e.g. from aCis, is running). Using port $Port for this server's own database." }
    else { Ok 'Port 3306 is free.' }
    [IO.File]::WriteAllText($PortFile, "$Port", (New-Object System.Text.UTF8Encoding($false)))
}
foreach ($gp in @(2106, 9014, 7777)) {
    if ($busy -contains $gp) { Warn2 "TCP port $gp is already in use (an old aCis/L2J server running?). Stop it before start_all.bat." }
}

# ---------------------------------------------------------------- 4. data dir + my.ini
Step 'Initializing database files'
function Fwd([string]$p) { return $p.Replace('\', '/') }
$myIniText = @"
[mysqld]
basedir=$(Fwd $MdbDir)
datadir=$(Fwd $DataDir)
port=$Port
bind-address=127.0.0.1
character-set-server=utf8mb4
collation-server=utf8mb4_unicode_ci
max_connections=300
innodb_buffer_pool_size=256M

[client]
port=$Port
default-character-set=utf8mb4
"@
$firstInit = -not (Test-Path -LiteralPath (Join-Path $DataDir 'mysql'))
if ($firstInit) {
    if (Test-Path -LiteralPath $DataDir) { Remove-Item -LiteralPath $DataDir -Recurse -Force }
    $r = Run-Native $mdbIns @("--datadir=$DataDir", "--port=$Port")
    if ($r.Code -ne 0 -or -not (Test-Path -LiteralPath (Join-Path $DataDir 'mysql'))) {
        Fail "mariadb-install-db failed (code $($r.Code)).`n$($r.Out)`n$($r.Err)"
    }
    Ok 'Data directory created.'
} else { Ok 'Data directory already exists.' }
[IO.File]::WriteAllText($MyIni, $myIniText, (New-Object System.Text.UTF8Encoding($false)))

# ---------------------------------------------------------------- 5. start server
Step 'Starting MariaDB (temporary, for setup)'
$cliBase = @('--protocol=tcp', '-h127.0.0.1', "-P$Port", '-uroot', '--default-character-set=utf8mb4')
function Db-Alive { $r = Run-Native $mdbAdm ($cliBase + @('ping')); return ($r.Code -eq 0) }
$startedHere = $false
if (-not (Db-Alive)) {
    if ($busy -contains $Port) { Fail "Port $Port is occupied by another program. Delete runtime\db.port and run install.bat again to pick another port." }
    $null = Start-Process -FilePath $mdbd -ArgumentList @("--defaults-file=$MyIni") -WindowStyle Hidden
    $startedHere = $true
    $ok = $false
    for ($i = 0; $i -lt 90; $i++) { Start-Sleep -Seconds 1; if (Db-Alive) { $ok = $true; break } }
    if (-not $ok) { Fail "MariaDB did not start within 90 s. See the *.err file in $DataDir" }
}
Ok "MariaDB is up on 127.0.0.1:$Port"

# ---------------------------------------------------------------- 6. database + user
Step 'Creating database and user'
$initSql = Join-Path $Tmp 'init.sql'
$sqlText = @"
CREATE DATABASE IF NOT EXISTS ``$DbName`` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS '$DbUser'@'localhost' IDENTIFIED BY '$DbPass';
CREATE USER IF NOT EXISTS '$DbUser'@'127.0.0.1' IDENTIFIED BY '$DbPass';
ALTER USER '$DbUser'@'localhost' IDENTIFIED BY '$DbPass';
ALTER USER '$DbUser'@'127.0.0.1' IDENTIFIED BY '$DbPass';
GRANT ALL PRIVILEGES ON ``$DbName``.* TO '$DbUser'@'localhost';
GRANT ALL PRIVILEGES ON ``$DbName``.* TO '$DbUser'@'127.0.0.1';
FLUSH PRIVILEGES;
"@
if ($ResetDb) { $sqlText = "DROP DATABASE IF EXISTS ``$DbName``;`r`n" + $sqlText }
[IO.File]::WriteAllText($initSql, $sqlText, (New-Object System.Text.UTF8Encoding($false)))
$r = Run-Native $mdbCli ($cliBase + @('-N', '-B')) $initSql
if ($r.Code -ne 0) { Fail "Could not create database/user: $($r.Err)" }
Ok "Database '$DbName', user '$DbUser' ready."

# ---------------------------------------------------------------- 7. import tables
Step 'Importing Mobius SQL (login, then game)'
$cntSql = Join-Path $Tmp 'count.sql'
[IO.File]::WriteAllText($cntSql, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DbName';", (New-Object System.Text.UTF8Encoding($false)))
$r = Run-Native $mdbCli ($cliBase + @('-N', '-B')) $cntSql
$existing = 0
[void][int]::TryParse($r.Out.Trim(), [ref]$existing)
if ($existing -gt 20 -and -not $ResetDb) {
    Ok "Database already has $existing tables - import skipped (your accounts/characters are kept). Use: install.bat -ResetDb  to wipe and re-import."
} else {
    $total = 0
    foreach ($sub in @('login', 'game')) {
        $files = @(Get-ChildItem -LiteralPath (Join-Path $Root "db_installer\sql\$sub") -Filter '*.sql' | Sort-Object { $_.Name.ToLowerInvariant() })
        Write-Host "    $sub : $($files.Count) files"
        foreach ($f in $files) {
            $r = Run-Native $mdbCli ($cliBase + @('-N', '-B', $DbName)) $f.FullName
            if ($r.Code -ne 0) { Fail "Import of $sub\$($f.Name) failed:`n$($r.Err)" }
            $total++
        }
    }
    Ok "$total SQL files imported."
}

# ---------------------------------------------------------------- 8. server configs
Step 'Writing server configuration'
foreach ($c in @('login\config\Database.ini', 'game\config\Database.ini')) {
    $f = Join-Path $Root $c
    $t = [IO.File]::ReadAllText($f)
    $m = [regex]::Match($t, '(?m)^\s*URL\s*=\s*(?<u>[^\r\n]*)')
    if (-not $m.Success) { Fail "URL not found in $c" }
    $newUrl = [regex]::Replace($m.Groups['u'].Value, '^jdbc:mysql://[^/]+/', "jdbc:mysql://127.0.0.1:$Port/")
    Set-IniValue $f 'URL' $newUrl
    Set-IniValue $f 'Login' $DbUser
    Set-IniValue $f 'Password' $DbPass
    Ok "$c -> 127.0.0.1:$Port, user $DbUser"
}

# ---------------------------------------------------------------- 9. stop temporary DB
if ($startedHere) {
    Step 'Stopping temporary MariaDB'
    $null = Run-Native $mdbAdm ($cliBase + @('shutdown'))
    for ($i = 0; $i -lt 30; $i++) { Start-Sleep -Seconds 1; if (-not (Db-Alive)) { break } }
}
Remove-Item -LiteralPath (Join-Path $Tmp '*') -Force -ErrorAction SilentlyContinue

Write-Host ''
Write-Host '============================================================' -ForegroundColor Green
Write-Host ' INSTALLATION COMPLETE' -ForegroundColor Green
Write-Host ' Next: run  start_all.bat' -ForegroundColor Green
if (Test-Path -LiteralPath (Join-Path $Root 'game\data\geodata\17_25.l2j')) { Write-Host ' Geodata: found in game\data\geodata' -ForegroundColor Green }
else { Write-Host ' Geodata (walls, pathfinding) is optional: run  install_geodata.bat  (see README_RU.txt)' -ForegroundColor Yellow }
Write-Host " Client: Login server 127.0.0.1 port 2106 (Interlude, protocol 746)" -ForegroundColor Green
Write-Host '============================================================' -ForegroundColor Green
