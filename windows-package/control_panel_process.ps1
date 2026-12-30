param(
    [Parameter(Mandatory=$true, Position=0)][ValidateSet('list','start')][string]$Action,
    [Parameter(Mandatory=$true, Position=1)][ValidateSet('login','game')][string]$Role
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
$db = Start-Process -FilePath $env:ComSpec -WorkingDirectory $PSScriptRoot -ArgumentList '/d /c start_db.bat' -WindowStyle Hidden -PassThru -Wait
if ($db.ExitCode -ne 0) {
    exit $db.ExitCode
}
$arguments = '/d /s /c ""' + $launcher + '""'
$server = Start-Process -FilePath $env:ComSpec -WorkingDirectory $PSScriptRoot -ArgumentList $arguments -WindowStyle Hidden -PassThru
$server.Id
