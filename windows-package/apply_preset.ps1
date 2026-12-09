# Merges a rate preset (game\config\presets\<name>\*.ini) into game\config.
# Only the keys listed in the preset are changed, the rest of every ini file stays as it is.
param([Parameter(Mandatory = $true)][string]$Preset)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$config = Join-Path $root 'game\config'
$src = Join-Path $config ('presets\' + $Preset)
if (-not (Test-Path $src)) {
    $names = (Get-ChildItem (Join-Path $config 'presets') -Directory | ForEach-Object { $_.Name }) -join ', '
    Write-Host "Preset '$Preset' not found. Available: $names"
    exit 1
}
$utf8 = New-Object System.Text.UTF8Encoding($false)
foreach ($file in Get-ChildItem $src -Recurse -Filter *.ini) {
    $rel = $file.FullName.Substring($src.Length).TrimStart('\')
    $target = Join-Path $config $rel
    if (-not (Test-Path $target)) { Write-Host "Skip $rel (no such config file)"; continue }
    $text = [System.IO.File]::ReadAllText($target)
    $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $changed = 0
    foreach ($line in [System.IO.File]::ReadAllLines($file.FullName)) {
        if ($line -match '^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$') {
            $key = $Matches[1]; $value = $Matches[2]
            $pattern = '(?m)^' + [regex]::Escape($key) + '[ \t]*=[ \t]*[^\r\n]*'
            if ([regex]::IsMatch($text, $pattern)) {
                $text = [regex]::Replace($text, $pattern, ($key + ' = ' + $value.Replace('$', '$$')))
            } else {
                if (-not $text.EndsWith($nl)) { $text += $nl }
                $text += "$key = $value$nl"
            }
            $changed++
        }
    }
    [System.IO.File]::WriteAllText($target, $text, $utf8)
    Write-Host "$rel : $changed keys set from preset $Preset"
}
[System.IO.File]::WriteAllText((Join-Path $config 'presets\active.txt'), $Preset + "`r`n")
Write-Host "Preset $Preset applied. Restart the game server (stop_all.bat, start_all.bat)."
