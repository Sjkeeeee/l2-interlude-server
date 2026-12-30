param(
    [Parameter(Mandatory=$true, Position=0)][ValidateSet('list','start')][string]$Action,
    [Parameter(Mandatory=$true, Position=1)][ValidateSet('login','game')][string]$Role,
    [Parameter(Position=2)][string]$Result
)
$ErrorActionPreference = 'Stop'
$jar = if ($Role -eq 'login') { 'LoginServer.jar' } else { 'GameServer.jar' }
$java = Join-Path $PSScriptRoot 'runtime\java\bin\java.exe'
$launcher = Join-Path $PSScriptRoot "start_$Role.bat"
if ($Action -eq 'list') {
    Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'" |
        Where-Object {
            $_.ExecutablePath -eq $java -and
            $_.CommandLine -match ('(?:[\\/]|\s)' + [regex]::Escape($jar) + '(?:"|\s|$)')
        } | Sort-Object ProcessId | ForEach-Object { $_.ProcessId }
    exit
}

if (-not (Test-Path -LiteralPath $java -PathType Leaf)) {
    exit 1
}
$resultDir = Join-Path $PSScriptRoot 'runtime\control-panel'
if (-not $Result -or (Split-Path -Parent $Result) -ne $resultDir -or (Split-Path -Leaf $Result) -notmatch '^launch-\d+\.pid$') {
    exit 1
}
$db = Start-Process -FilePath $env:ComSpec -WorkingDirectory $PSScriptRoot -ArgumentList '/d /c start_db.bat' -WindowStyle Hidden -PassThru
if (-not $db.WaitForExit(105000)) {
    exit 1
}
if ($db.ExitCode -ne 0) {
    exit $db.ExitCode
}
$arguments = '/d /s /c ""' + $launcher + '""'
$server = Start-Process -FilePath $env:ComSpec -WorkingDirectory $PSScriptRoot -ArgumentList $arguments -WindowStyle Hidden -PassThru
[IO.File]::WriteAllText($Result, [string]$server.Id, [Text.Encoding]::ASCII)
