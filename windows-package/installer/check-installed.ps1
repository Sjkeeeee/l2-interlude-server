param([Parameter(Mandatory=$true)][string]$Directory)

$ErrorActionPreference = 'Stop'
$Directory = [IO.Path]::GetFullPath($Directory)
$port = [int](Get-Content -LiteralPath (Join-Path $Directory 'runtime\db.port') -Raw)
$binary = Join-Path $Directory 'runtime\mariadb\bin'
$cfg = Join-Path $Directory 'runtime\db-admin.cnf'
$server = Join-Path $binary 'mariadbd.exe'
$connection = @("--defaults-file=$cfg", '--protocol=tcp', '-h127.0.0.1', "-P$port", '-uroot', '-BN')
$process = $null
$expected = $null

function Check-Query([string]$Sql) {
    $result = & (Join-Path $binary 'mariadb.exe') @connection -e $Sql 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Failed to query the isolated installer database.' }
    return ($result -join "`n").Trim()
}

try {
    if (!(Test-Path -LiteralPath (Join-Path $Directory 'libs\ControlPanel.jar')) -or
        !(Test-Path -LiteralPath (Join-Path $Directory 'control_panel.bat'))) { throw 'Missing control panel.' }
    if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) { throw 'Isolated test port is already in use.' }
    $process = Start-Process -FilePath $server -ArgumentList "--defaults-file=$Directory\runtime\my.ini" -WindowStyle Hidden -PassThru
    $ready = $false
    for ($i = 0; $i -lt 45; $i++) {
        try {
            if ((Check-Query 'SELECT 1') -eq '1') { $ready = $true; break }
        } catch {}
        Start-Sleep -Seconds 1
    }
    if (!$ready) { throw 'The isolated MariaDB did not start.' }
    if ([IO.Path]::GetFullPath((Check-Query 'SELECT @@datadir')).TrimEnd('\', '/') -ine "$Directory\runtime\data") {
        throw 'Unexpected data directory.'
    }
    if ((Check-Query 'SELECT COUNT(*) FROM l2jmobiusinterlude.gameservers') -ne '0') { throw 'Gameservers must be empty.' }
    if ([int](Check-Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='l2jmobiusinterlude'") -lt 20) {
        throw 'SQL schema was not installed.'
    }
    foreach ($file in @('game\config\Database.ini', 'login\config\Database.ini')) {
        $value = [regex]::Match([IO.File]::ReadAllText((Join-Path $Directory $file)), '(?m)^Password\s*=\s*([a-f0-9]{64})\r?$')
        if (!$value.Success) { throw 'Game account password was not generated.' }
        if ($null -eq $expected) { $expected = $value.Groups[1].Value }
        if ($expected -cne $value.Groups[1].Value) { throw 'JVM database passwords differ.' }
    }
    $root = [regex]::Match([IO.File]::ReadAllText($cfg), '(?m)^password=([a-f0-9]{64})\r?$')
    if (!$root.Success -or $root.Groups[1].Value -ceq $expected) { throw 'Administrator password is missing or reused.' }
    $gameOptions = Join-Path $Directory 'runtime\client-check.cnf'
    try {
        [IO.File]::WriteAllText($gameOptions, "[client]`r`nuser=l2j`r`npassword=$expected`r`n", [Text.Encoding]::ASCII)
        & (Join-Path $binary 'mariadb.exe') "--defaults-file=$gameOptions" --protocol=tcp -h127.0.0.1 "-P$port" -BN -e 'SELECT COUNT(*) FROM l2jmobiusinterlude.gameservers' | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Game SQL account cannot use the installed schema.' }
    } finally {
        if (Test-Path -LiteralPath $gameOptions) { Remove-Item -LiteralPath $gameOptions -Force }
    }
    $errorMode = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & (Join-Path $binary 'mariadb.exe') --no-defaults --protocol=tcp -h127.0.0.1 "-P$port" -uroot -BN -e 'SELECT 1' 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { throw 'Administrator accepted a passwordless connection.' }
    } finally { $ErrorActionPreference = $errorMode }
    & (Join-Path $Directory 'backup_db.ps1')
    if ($LASTEXITCODE -ne 0 -or !(Get-ChildItem -LiteralPath (Join-Path $Directory 'backup') -Filter '*.sql')) {
        throw 'The generated credentials do not work with backup_db.ps1.'
    }
} finally {
    if ($process -and !$process.HasExited) {
        & (Join-Path $binary 'mariadb-admin.exe') "--defaults-file=$cfg" --protocol=tcp -h127.0.0.1 "-P$port" -uroot shutdown 2>$null
        if (!$process.WaitForExit(20000)) { Stop-Process -Id $process.Id -Force }
    }
}
Write-Output 'Изолированная установка MariaDB, два разных пароля, пустая gameservers и бэкап проверены.'
