# Stops GameServer, LoginServer and MariaDB that belong to THIS folder.
$ErrorActionPreference = 'Continue'
$Root = $PSScriptRoot
$port = 3306
$pf = Join-Path $Root 'runtime\db.port'
if (Test-Path -LiteralPath $pf) { $port = [int]([IO.File]::ReadAllText($pf).Trim()) }

# 1) close the helper cmd windows first, so they do not wait for a key press
Get-CimInstance Win32_Process -Filter "Name='cmd.exe'" | Where-Object {
    $_.CommandLine -and ($_.CommandLine -like '*start_login.bat*' -or $_.CommandLine -like '*start_game.bat*') -and $_.CommandLine -like "*$Root*"
} | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }

# 2) java processes: GameServer first, then LoginServer. Ask politely, then force after 30 s.
foreach ($jar in @('GameServer.jar', 'LoginServer.jar')) {
    $procs = @(Get-CimInstance Win32_Process | Where-Object {
        $_.Name -like 'java*.exe' -and $_.CommandLine -like "*$jar*" -and $_.ExecutablePath -like "$Root*"
    })
    foreach ($pi in $procs) {
        Write-Host "Stopping $jar (pid $($pi.ProcessId)) ..."
        $p = Get-Process -Id $pi.ProcessId -ErrorAction SilentlyContinue
        if ($p) {
            [void]$p.CloseMainWindow()
            if (-not $p.WaitForExit(30000)) { Write-Host '  not responding, forcing'; Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
        }
    }
}

# 3) database: clean shutdown
$adm = Join-Path $Root 'runtime\mariadb\bin\mariadb-admin.exe'
if (Test-Path -LiteralPath $adm) {
    Write-Host 'Stopping MariaDB ...'
    & $adm --protocol=tcp -h127.0.0.1 "-P$port" -uroot shutdown 2>$null
}
Write-Host 'Done.'
