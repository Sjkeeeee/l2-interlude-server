$ErrorActionPreference = 'Stop'
$backupDir = Join-Path $PSScriptRoot 'backup'
$lock = $null
$partial = $null
$status = 0

try {
    [IO.Directory]::CreateDirectory($backupDir) | Out-Null
    # Keep the lock file: on every run, exclusivity depends on the open handle.
    $lock = [IO.File]::Open((Join-Path $backupDir '.backup.lock'),
        [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)

    $port = 3306
    $portFile = Join-Path $PSScriptRoot 'runtime/db.port'
    if (Test-Path -LiteralPath $portFile -PathType Leaf) {
        $rawPort = (Get-Content -LiteralPath $portFile -Raw).Trim()
        if (-not [int]::TryParse($rawPort, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
            throw 'Invalid MariaDB port in runtime/db.port.'
        }
    }

    $stamp = Get-Date -Format 'yyyyMMdd_HHmmss'
    $suffix = [guid]::NewGuid().ToString('N')
    $final = Join-Path $backupDir "l2jmobiusinterlude_${stamp}_${suffix}.sql"
    $partial = "$final.partial"
    $dump = Join-Path $PSScriptRoot 'runtime/mariadb/bin/mariadb-dump.exe'
    $admin = Join-Path $PSScriptRoot 'runtime/db-admin.cnf'
    $defaults = if (Test-Path -LiteralPath $admin -PathType Leaf) { "--defaults-file=$admin" } else { '--no-defaults' }
    & $dump $defaults '--protocol=tcp' '-h127.0.0.1' "-P$port" '-uroot' '--single-transaction' `
        '--default-character-set=utf8mb4' "--result-file=$partial" 'l2jmobiusinterlude'
    if ($LASTEXITCODE -ne 0) {
        throw "MariaDB dump returned exit code $LASTEXITCODE."
    }
    if ((Get-Item -LiteralPath $partial).Length -le 0) {
        throw 'MariaDB returned an empty dump.'
    }
    [IO.File]::Move($partial, $final)
    $partial = $null
    Write-Output "Backup saved to $final"

    # Rotation considers only completed dumps, including names from older packages.
    try {
        $committed = Get-ChildItem -LiteralPath $backupDir -File |
            Where-Object { $_.Name -match '^l2jmobiusinterlude_\d{8}_\d{6}(?:_[0-9a-f]{32})?\.sql$' } |
            Sort-Object LastWriteTimeUtc, Name -Descending
        $committed | Select-Object -Skip 7 | ForEach-Object {
            Remove-Item -LiteralPath $_.FullName
        }
    } catch {
        Write-Warning "Backup saved, but old copies could not be rotated: $($_.Exception.Message)"
    }
} catch {
    [Console]::Error.WriteLine("Backup FAILED: $($_.Exception.Message)")
    $status = 1
} finally {
    if ($null -ne $partial -and [IO.File]::Exists($partial)) {
        try {
            [IO.File]::Delete($partial)
        } catch {
            Write-Warning "Incomplete dump could not be removed: $partial"
        }
    }
    if ($null -ne $lock) {
        $lock.Dispose()
    }
}
exit $status
