# Stops GameServer, LoginServer and MariaDB that belong to THIS folder.
param([int]$SignalJvmPid)

$ErrorActionPreference = 'Continue'
$Root = $PSScriptRoot

if ($SignalJvmPid) {
    $process = Get-CimInstance Win32_Process -Filter "ProcessId=$SignalJvmPid"
    $java = Join-Path $Root 'runtime\java\bin\java.exe'
    if (!$process -or $process.ExecutablePath -ine $java -or $process.CommandLine -notmatch '\b(GameServer|LoginServer)\.jar\b') { exit 1 }

    # Only the short-lived helper attaches to the JVM console. Never signal a shared console.
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Threading;

public static class JvmConsoleInterrupt
{
    [DllImport("kernel32.dll")] private static extern bool FreeConsole();
    [DllImport("kernel32.dll")] private static extern bool AttachConsole(uint pid);
    [DllImport("kernel32.dll")] private static extern uint GetConsoleProcessList(uint[] pids, uint size);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentProcessId();
    [DllImport("kernel32.dll")] private static extern bool SetConsoleCtrlHandler(IntPtr handler, bool add);
    [DllImport("kernel32.dll")] private static extern bool GenerateConsoleCtrlEvent(uint signal, uint group);

    public static bool Send(uint target)
    {
        FreeConsole();
        if (!AttachConsole(target))
        {
            return false;
        }

        try
        {
            uint[] attached = new uint[2];
            uint self = GetCurrentProcessId();
            if (GetConsoleProcessList(attached, 2) != 2 ||
                Array.IndexOf(attached, target) < 0 || Array.IndexOf(attached, self) < 0 ||
                !SetConsoleCtrlHandler(IntPtr.Zero, true) || !GenerateConsoleCtrlEvent(0, 0))
            {
                return false;
            }

            Thread.Sleep(250);
            return true;
        }
        finally
        {
            FreeConsole();
        }
    }
}
'@
    if ([JvmConsoleInterrupt]::Send($SignalJvmPid)) { exit 0 }
    exit 1
}

$port = 3306
$pf = Join-Path $Root 'runtime\db.port'
if (Test-Path -LiteralPath $pf) { $port = [int]([IO.File]::ReadAllText($pf).Trim()) }

# 1) close the helper cmd windows first, so they do not wait for a key press
Get-CimInstance Win32_Process -Filter "Name='cmd.exe'" | Where-Object {
    $_.CommandLine -and ($_.CommandLine.IndexOf((Join-Path $Root 'start_login.bat'), [StringComparison]::OrdinalIgnoreCase) -ge 0 -or
        $_.CommandLine.IndexOf((Join-Path $Root 'start_game.bat'), [StringComparison]::OrdinalIgnoreCase) -ge 0)
} | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }

# 2) Give each JVM a chance to run its shutdown hooks before forcing a stop.
foreach ($jar in @('GameServer.jar', 'LoginServer.jar')) {
    $procs = @(Get-CimInstance Win32_Process | Where-Object {
        $_.ExecutablePath -ieq (Join-Path $Root 'runtime\java\bin\java.exe') -and $_.CommandLine -like "*$jar*"
    })
    foreach ($pi in $procs) {
        Write-Host "Stopping $jar (pid $($pi.ProcessId)) ..."
        $p = Get-Process -Id $pi.ProcessId -ErrorAction SilentlyContinue
        if ($p) {
            $opts = @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', ('"{0}"' -f $PSCommandPath), '-SignalJvmPid', [string]$p.Id)
            $signal = Start-Process -FilePath powershell.exe -ArgumentList $opts -WindowStyle Hidden -PassThru -Wait
            if ($signal.ExitCode -ne 0 -and !$p.HasExited) { [void]$p.CloseMainWindow() }
            if (-not $p.WaitForExit(30000)) { Write-Host '  not responding, forcing'; Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
        }
    }
}

# 3) database: clean shutdown
$adm = Join-Path $Root 'runtime\mariadb\bin\mariadb-admin.exe'
$listener = Get-NetTCPConnection -State Listen -LocalAddress '127.0.0.1' -LocalPort $port -ErrorAction SilentlyContinue
if ($listener) {
    $mariadbd = Join-Path $Root 'runtime\mariadb\bin\mariadbd.exe'
    $running = Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue
    if (!$running -or $running.Path -ine $mariadbd -or !(Test-Path -LiteralPath $adm)) {
        Write-Error "MariaDB listener on port $port does not belong to this installation."
        exit 1
    }
    Write-Host 'Stopping MariaDB ...'
    $admin = Join-Path $Root 'runtime\db-admin.cnf'
    $defaults = if (Test-Path -LiteralPath $admin -PathType Leaf) { "--defaults-file=$admin" } else { '--no-defaults' }
    & $adm $defaults --protocol=tcp '--host=127.0.0.1' "--port=$port" '--user=root' shutdown 2>$null
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Could not shut down MariaDB on 127.0.0.1:$port."
        exit 1
    }
}
Write-Host 'Done.'
