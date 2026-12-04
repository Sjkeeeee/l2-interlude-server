@echo off
setlocal
cd /d "%~dp0"
title L2 start_all
if not exist "runtime\java\bin\java.exe" (
    echo Run install.bat first.
    pause
    exit /b 1
)

echo [1/3] Database ...
call "%~dp0start_db.bat"
if errorlevel 1 exit /b 1

echo [2/3] LoginServer ...
start "L2 LoginServer" "%~dp0start_login.bat"

rem wait until the login server listens for game servers on 9014 (max 120 s)
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "$e=(Get-Date).AddSeconds(120); while((Get-Date) -lt $e){ try{ $c=New-Object Net.Sockets.TcpClient; $c.Connect('127.0.0.1',9014); $c.Close(); exit 0 }catch{ Start-Sleep -Seconds 1 } }; exit 1"
if errorlevel 1 (
    echo LoginServer did not open port 9014. Look at its window / login\log.
    pause
    exit /b 1
)

echo [3/3] GameServer (first start takes 1-3 minutes) ...
start "L2 GameServer" "%~dp0start_game.bat"

echo.
echo All started. Wait until the GameServer window says it is ready.
echo Client: login server 127.0.0.1, port 2106.
timeout /t 5 /nobreak >nul
exit /b 0
