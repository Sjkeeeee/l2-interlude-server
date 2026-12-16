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
} finally {
    if ($isOwnDb) {
        $shutdownConnection = @('--protocol=tcp', '-h127.0.0.1', "-P$port", '-uroot', 'shutdown')
        & $admin @shutdownConnection
        $shutdownCode = $LASTEXITCODE
    }
    if (-not $db.WaitForExit(15000)) { Stop-Process -Id $db.Id -Force }
    if ($isOwnDb -and $shutdownCode -ne 0) { throw "MariaDB shutdown exited with code $shutdownCode." }
}
