# A fresh-install probe for a disposable Windows CI runner only.
param([Parameter(Mandatory = $true)][string]$Archive)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or -not $env:RUNNER_TEMP) {
    throw 'This probe must run in a disposable Windows GitHub Actions worker.'
}

$root = Join-Path $env:RUNNER_TEMP ('l2dex_' + [guid]::NewGuid().ToString('N').Substring(0, 8))
Expand-Archive -LiteralPath $Archive -DestinationPath $root
$runtime = Join-Path $root 'runtime'
if (Test-Path -LiteralPath $runtime) { throw 'Archive unexpectedly contains a runtime directory.' }
$installer = Join-Path $root 'install.ps1'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $installer
if ($LASTEXITCODE -ne 0) { throw "Installer exited with code $LASTEXITCODE." }

$expectedData = Join-Path $runtime 'data'
if (-not (Test-Path -LiteralPath (Join-Path $expectedData 'mysql') -PathType Container)) {
    throw 'MariaDB system schema was not initialized.'
}
$port = [int](Get-Content -LiteralPath (Join-Path $runtime 'db.port') -Raw)
if ($port -lt 1 -or $port -gt 65535) { throw 'Installer wrote an invalid MariaDB port.' }
function Test-PortOccupied {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    return [bool](@($listeners | Where-Object { $_.Port -eq $port }).Count)
}
if (Test-PortOccupied) { throw 'The install did not shut down its temporary database.' }
$settings = Join-Path $runtime 'my.ini'
$server = Join-Path $runtime 'mariadb/bin/mariadbd.exe'
$client = Join-Path $runtime 'mariadb/bin/mariadb.exe'
$admin = Join-Path $runtime 'mariadb/bin/mariadb-admin.exe'
$connection = @('--protocol=tcp', '-h127.0.0.1', "-P$port", '-uroot', '-N', '-B')

foreach ($serverDir in @('game', 'login')) {
    $ini = Get-Content -LiteralPath (Join-Path $root "$serverDir/config/Database.ini") -Raw
    $expectedUrl = [regex]::Escape("jdbc:mysql://127.0.0.1:$port/l2jmobiusinterlude")
    if ($ini -notmatch "(?m)^\s*URL\s*=\s*$expectedUrl(?:\?|\s|$)") {
        throw "$serverDir did not receive the installed database endpoint."
    }
}

function Invoke-InstalledBackup {
    # Use the packaged CMD wrapper, including its Windows PowerShell 5.1 child and exit code.
    $proc = Start-Process -FilePath $env:ComSpec -ArgumentList @('/d', '/c', 'backup_db.bat auto') `
        -WorkingDirectory $root -WindowStyle Hidden -PassThru
    if (-not $proc.WaitForExit(60000)) {
        & taskkill.exe '/PID' "$($proc.Id)" '/T' '/F' | Out-Null
        throw 'Packaged backup wrapper timed out.'
    }
    return $proc.ExitCode
}

$db = Start-Process -FilePath $server -ArgumentList @("--defaults-file=$settings") -PassThru -WindowStyle Hidden
$isOwnDb = $false
try {
    for ($i = 0; $i -lt 90 -and -not (Test-PortOccupied); $i++) {
        $db.Refresh()
        if ($db.HasExited) { throw 'The installed MariaDB process exited before it listened.' }
        Start-Sleep -Seconds 1
    }
    if (-not (Test-PortOccupied)) { throw 'MariaDB did not start in 90 seconds.' }

    $reported = & $client @connection '-e' 'SELECT @@datadir'
    if ($LASTEXITCODE -ne 0) { throw 'Could not query the installed MariaDB data directory.' }
    $actualData = [IO.Path]::GetFullPath([string]$reported).TrimEnd('\', '/')
    if ($actualData -ne [IO.Path]::GetFullPath($expectedData)) {
        throw 'Refusing to query a database outside the temporary install.'
    }
    $isOwnDb = $true

    $statement = @"
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='l2jmobiusinterlude';
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='l2jmobiusinterlude' AND table_name IN ('accounts','characters','items');
"@
    $result = @(& $client @connection '-e' $statement)
    if ($LASTEXITCODE -ne 0 -or $result.Count -ne 2 -or [int]$result[0] -lt 90 -or [int]$result[1] -ne 3) {
        throw 'Fresh schema is missing tables required by the login and game servers.'
    }
    Write-Output "Fresh Windows install: $($result[0]) tables; accounts, characters and items present."
    $fixture = @"
CREATE TABLE l2jmobiusinterlude.qa_backup_fixture
(id INT PRIMARY KEY, label VARCHAR(32) NOT NULL, quantity INT NOT NULL);
"@
    $fixture = $fixture +
        " INSERT INTO l2jmobiusinterlude.qa_backup_fixture VALUES (1,'stem',5),(2,'adena',1100);"
    & $client @connection '-e' $fixture
    if ($LASTEXITCODE -ne 0) { throw 'Synthetic backup fixture creation failed.' }
    if ((Invoke-InstalledBackup) -ne 0) { throw 'Packaged backup wrapper failed.' }

    $backupDir = Join-Path $root 'backup'
    $dumps = @(Get-ChildItem -LiteralPath $backupDir -File -Filter '*.sql')
    if ($dumps.Count -ne 1 -or $dumps[0].Length -le 0) { throw 'Expected one nonempty SQL dump.' }
    $dump = $dumps[0].FullName
    $before = (Get-FileHash -LiteralPath $dump -Algorithm SHA256).Hash

    & $client @connection '-e' 'CREATE DATABASE qa_restore'
    if ($LASTEXITCODE -ne 0) { throw 'Fresh restore schema creation failed.' }
    $restore = Start-Process -FilePath $client -ArgumentList ($connection + @('qa_restore')) `
        -RedirectStandardInput $dump -WindowStyle Hidden -PassThru
    if (-not $restore.WaitForExit(60000)) {
        Stop-Process -Id $restore.Id -Force
        throw 'Restore timed out.'
    }
    if ($restore.ExitCode -ne 0) { throw 'Restore into the separate schema failed.' }
    $restored = @(& $client @connection '-e' "SELECT CONCAT(id, ':', label, ':', quantity) FROM qa_restore.qa_backup_fixture ORDER BY id; SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='qa_restore';")
    if ($LASTEXITCODE -ne 0 -or ($restored -join ',') -ne "1:stem:5,2:adena:1100,$([int]$result[0] + 1)") {
        throw 'Restored fixture or schema count differs.'
    }
    Write-Output 'Native Windows backup: full schema restored; both synthetic rows match.'

} finally {
    if ($isOwnDb) {
        $shutdownConnection = @('--protocol=tcp', '-h127.0.0.1', "-P$port", '-uroot', 'shutdown')
        & $admin @shutdownConnection
        $shutdownCode = $LASTEXITCODE
    }
    if (-not $db.WaitForExit(15000)) { Stop-Process -Id $db.Id -Force }
    if ($isOwnDb -and $shutdownCode -ne 0) { throw "MariaDB shutdown exited with code $shutdownCode." }
}

if (Test-PortOccupied) { throw 'Test port is still occupied after native shutdown.' }
if ((Invoke-InstalledBackup) -eq 0) { throw 'Offline backup returned success.' }
$remaining = @(Get-ChildItem -LiteralPath $backupDir -File -Filter '*.sql')
if ($remaining.Count -ne 1 -or $remaining[0].FullName -ne $dump -or
    (Get-FileHash -LiteralPath $dump -Algorithm SHA256).Hash -ne $before -or
    @(Get-ChildItem -LiteralPath $backupDir -File -Filter '*.partial').Count -ne 0) {
    throw 'Failed backup changed published files or left a partial.'
}
Write-Output 'Native Windows backup refusal: nonzero exit, previous dump unchanged, no partial.'
