$ErrorActionPreference = 'Stop'

function Assert-PlainDirectory([string]$Path) {
    $item = Get-Item -LiteralPath $Path -Force
    if (!$item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Refusing to follow a link or junction.'
    }
}

$root = [IO.Path]::GetFullPath($PSScriptRoot).TrimEnd('\')
$marker = Join-Path $root '.l2dex-installer'
if ($root.Length -le 3 -or !(Test-Path -LiteralPath $marker -PathType Leaf) -or
    [IO.File]::ReadAllText($marker) -ne 'L2Dex Windows Setup') {
    throw 'This is not an installation created by the L2Dex setup.'
}
for ($parent = Get-Item -LiteralPath $root; $null -ne $parent; $parent = $parent.Parent) {
    Assert-PlainDirectory $parent.FullName
}
$runtime = Join-Path $root 'runtime'
$data = [IO.Path]::GetFullPath((Join-Path $runtime 'data'))
if ($data -ine "$root\runtime\data") { throw 'Unexpected MariaDB data directory.' }
Assert-PlainDirectory $runtime
Assert-PlainDirectory $data

$binary = Join-Path $runtime 'mariadb\bin\mariadbd.exe'
$running = Get-CimInstance Win32_Process -Filter "Name = 'mariadbd.exe'" | Where-Object { $_.ExecutablePath -ieq $binary }
if ($running) { throw 'The portable MariaDB is still running.' }

$pending = New-Object 'System.Collections.Generic.Queue[string]'
$pending.Enqueue($data)
while ($pending.Count -gt 0) {
    foreach ($entry in Get-ChildItem -LiteralPath ($pending.Dequeue()) -Force) {
        if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected link in the data directory.' }
        if ($entry.PSIsContainer) { $pending.Enqueue($entry.FullName) }
    }
}

$credentials = @('runtime\db-admin.cnf', 'game\config\Database.ini', 'login\config\Database.ini')
foreach ($relative in $credentials) {
    $file = Join-Path $root $relative
    if (Test-Path -LiteralPath $file -PathType Leaf) {
        Assert-PlainDirectory (Split-Path -Parent $file)
        Assert-PlainDirectory (Split-Path -Parent (Split-Path -Parent $file))
        if ((Get-Item -LiteralPath $file -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'Unexpected link in configuration.'
        }
    }
}
Remove-Item -LiteralPath $data -Recurse -Force
foreach ($relative in $credentials) {
    $file = Join-Path $root $relative
    if (Test-Path -LiteralPath $file -PathType Leaf) { Remove-Item -LiteralPath $file -Force }
}
