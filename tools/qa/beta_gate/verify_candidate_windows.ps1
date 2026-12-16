[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Archive,
    [Parameter(Mandatory = $true)][string]$Manifest,
    [Parameter(Mandatory = $true)][ValidatePattern('^[0-9a-f]{40}$')][string]$ExpectedCommit,
    [switch]$InstallOnDisposableRunner
)
$ErrorActionPreference = 'Stop'
$archiveItem = Get-Item -LiteralPath $Archive
if ($archiveItem.PSIsContainer) { throw 'Expected an archive file.' }
$data = Get-Content -LiteralPath $Manifest -Raw -Encoding UTF8 | ConvertFrom-Json
if ($data.schema -ne 1) { throw 'Unknown release manifest schema.' }
if ($data.source_commit -cne $ExpectedCommit.ToLowerInvariant()) {
    throw 'Manifest commit does not match the independently selected commit.'
}
if ($data.archive -cne $archiveItem.Name) { throw 'Archive name does not match manifest.' }
if ($data.archive_sha256 -cnotmatch '^[0-9a-f]{64}$') { throw 'Invalid archive SHA-256.' }
$hash = (Get-FileHash -LiteralPath $archiveItem.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
if ($hash -cne $data.archive_sha256) { throw 'Archive content does not match the manifest SHA-256.' }

$result = [ordered]@{
    source_commit = $ExpectedCommit.ToLowerInvariant()
    archive_sha256 = $hash
    native_install = 'not_run'
    native_backup_restore = 'not_run'
    actual_player_login = 'not_run'
}
if ($InstallOnDisposableRunner) {
    if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or -not $env:RUNNER_TEMP) {
        throw 'Installation requires a disposable Windows GitHub Actions worker.'
    }
    $probe = Join-Path (Split-Path -Parent $PSScriptRoot) 'verify_windows_install.ps1'
    if (-not (Test-Path -LiteralPath $probe -PathType Leaf)) {
        throw 'Pinned native installation probe from PR #61 was not staged.'
    }
    & powershell.exe -NoProfile -File $probe -Archive $archiveItem.FullName | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Native probe failed ($LASTEXITCODE)." }
    $result.native_install = 'passed'
}
$result | ConvertTo-Json
