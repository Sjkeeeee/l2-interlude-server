@echo off
setlocal
title L2 LoginServer
cd /d "%~dp0login"
if not exist "%~dp0runtime\java\bin\java.exe" (
    echo Run install.bat first.
    pause
    exit /b 1
)
if not exist log mkdir log
set /p JOPTS=<java.cfg
set CRASHES=0
:run
"%~dp0runtime\java\bin\java.exe" %JOPTS% -jar ..\libs\LoginServer.jar
set RC=%ERRORLEVEL%
rem exit code 0 = normal stop (admin shutdown), 2 = restart requested, anything else = crash -> auto-restart
if "%RC%"=="0" exit /b 0
if "%RC%"=="2" (
    echo LoginServer restart requested, restarting in 5 s ...
    timeout /t 5 /nobreak >nul
    goto run
)
set /a CRASHES+=1
echo.
echo LoginServer stopped with exit code %RC% (crash %CRASHES% of 10). See login\log\ and README_RU.txt.
if %CRASHES% GEQ 10 (
    echo Too many crashes, auto-restart disabled.
    pause
    exit /b %RC%
)
echo Auto-restart in 15 s (close this window to cancel) ...
timeout /t 15 /nobreak >nul
goto run
