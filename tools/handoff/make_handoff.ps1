# Builds grok-handoff-YYYYMMDD-HHMM.zip in the repo root with all codex/* work.
# Usage (PowerShell, from anywhere in the repo):  powershell -ExecutionPolicy Bypass -File tools\handoff\make_handoff.ps1
# Zip contents:
#   codex-branches.bundle  git bundle of all codex/* branches (local + origin/) relative to origin/main
#   patches/               format-patch series per branch (always added; used if bundle is not possible)
#   HANDOFF.md             description filled in by Codex before running this script
#   commits.txt            git log --oneline origin/main..<branch> per branch
#   diffstat.txt           git diff --stat origin/main...<branch> per branch
$ErrorActionPreference = 'Continue'

$root = (git rev-parse --show-toplevel 2>$null)
if (-not $root) { Write-Host 'ERROR: not inside a git repository.'; exit 1 }
$root = $root.Trim()
Set-Location $root

git fetch -q origin 2>$null
$base = 'origin/main'
git rev-parse -q --verify $base *> $null
if ($LASTEXITCODE -ne 0) {
  git rev-parse -q --verify main *> $null
  if ($LASTEXITCODE -eq 0) { $base = 'main'; Write-Host 'WARNING: origin/main not found, using local main.' }
  else { Write-Host 'ERROR: neither origin/main nor main exists. Run: git fetch origin'; exit 1 }
}

$handoff = Join-Path $root 'HANDOFF.md'
if (-not (Test-Path $handoff) -or ((Get-Item $handoff).Length -eq 0)) {
  Write-Host 'ERROR: HANDOFF.md is missing or empty in the repo root.'
  Write-Host 'Fill HANDOFF.md first (per item: what changed, files, how tested, unfinished, risks), then run again.'
  exit 1
}

# Collect codex branches: local refs/heads/codex/* and remote refs/remotes/origin/codex/*.
$refs = git for-each-ref --format='%(refname)' 'refs/heads/codex/*' 'refs/remotes/origin/codex/*'
$tips = @{}
foreach ($r in $refs) {
  if (-not $r) { continue }
  $name = $r -replace '^refs/heads/', '' -replace '^refs/remotes/origin/', ''
  $key = $name -replace '/', '__'
  if (-not $tips.ContainsKey($key)) { $tips[$key] = @() }
  $tips[$key] += $r
}
if ($tips.Count -eq 0) { Write-Host 'ERROR: no codex/* branches found (local or origin/codex/*). Nothing to hand off.'; exit 1 }

$stamp = Get-Date -Format 'yyyyMMdd-HHmm'
$out = Join-Path $root ("grok-handoff-$stamp.zip")
$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("grok-handoff-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $tmp 'patches') -Force | Out-Null
$utf8 = New-Object System.Text.UTF8Encoding($false)

$revs = @()
$commits = ''
$diffstat = ''
foreach ($key in ($tips.Keys | Sort-Object)) {
  $best = $null; $bestTime = -1
  foreach ($r in $tips[$key]) {
    $t = [long](git log -1 --format=%ct $r)
    if ($t -gt $bestTime) { $bestTime = $t; $best = $r }
  }
  $ahead = [int](git rev-list --count "$base..$best")
  $label = $key -replace '__', '/'
  if ($ahead -eq 0) { Write-Host "skip $label (no commits ahead of $base)"; continue }
  Write-Host "branch ${label}: $ahead commit(s) ahead of $base"
  $revs += $best
  $commits += "=== $label ($best) ===`n" + ((git log --oneline "$base..$best") -join "`n") + "`n`n"
  $diffstat += "=== $label ($best) ===`n" + ((git diff --stat "$base...$best") -join "`n") + "`n`n"
  $pdir = Join-Path $tmp "patches\$key"
  New-Item -ItemType Directory -Path $pdir -Force | Out-Null
  git format-patch -q -o $pdir "$base..$best" *> $null
}

if ($revs.Count -eq 0) { Write-Host "ERROR: codex/* branches exist but none has commits ahead of $base."; Remove-Item -Recurse -Force $tmp; exit 1 }

$bundle = Join-Path $tmp 'codex-branches.bundle'
$bargs = @('bundle', 'create', '-q', $bundle) + $revs + @('--not', $base)
& git @bargs 2>$null
if (($LASTEXITCODE -eq 0) -and (Test-Path $bundle)) { Write-Host 'bundle: codex-branches.bundle created' }
else { if (Test-Path $bundle) { Remove-Item -Force $bundle }; Write-Host 'bundle: not possible here, the patches/ folder is the fallback' }

Copy-Item $handoff (Join-Path $tmp 'HANDOFF.md')
[System.IO.File]::WriteAllText((Join-Path $tmp 'commits.txt'), $commits, $utf8)
[System.IO.File]::WriteAllText((Join-Path $tmp 'diffstat.txt'), $diffstat, $utf8)
$baseShort = git rev-parse --short $base
$readme = "Grok handoff built $(Get-Date -Format 'yyyy-MM-dd HH:mm')`nBase: $base = $baseShort`n`nApply on the Grok side:`n  git bundle verify codex-branches.bundle`n  git bundle list-heads codex-branches.bundle`n  git fetch codex-branches.bundle 'refs/heads/codex/*:refs/remotes/codex/*'`n  (fallback) git am patches/<branch>/*.patch   on a new branch from $base`n"
[System.IO.File]::WriteAllText((Join-Path $tmp 'README_HANDOFF.txt'), $readme, $utf8)

if (Test-Path $out) { Remove-Item -Force $out }
Compress-Archive -Path (Join-Path $tmp '*') -DestinationPath $out
Remove-Item -Recurse -Force $tmp

Write-Host ''
Write-Host "Created: $out"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($out)
$zip.Entries | ForEach-Object { '{0,10}  {1}' -f $_.Length, $_.FullName }
$zip.Dispose()
