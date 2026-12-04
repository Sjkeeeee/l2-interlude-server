@echo off
setlocal
title L2 GameServer
cd /d "%~dp0game"
if not exist "%~dp0runtime\java\bin\java.exe" (
    echo Run install.bat first.
    pause
    exit /b 1
)
if not exist log mkdir log
set /p JOPTS=<java.cfg
:run
"%~dp0runtime\java\bin\java.exe" %JOPTS% -jar ..\libs\GameServer.jar
set RC=%ERRORLEVEL%
if "%RC%"=="2" (
    echo GameServer restart requested, restarting in 10 s ...
    timeout /t 10 /nobreak >nul
    goto run
)
if not "%RC%"=="0" (
    echo.
    echo GameServer stopped with exit code %RC%. See game\log\ and README_RU.txt.
    pause
)
exit /b %RC%
