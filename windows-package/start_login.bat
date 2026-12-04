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
:run
"%~dp0runtime\java\bin\java.exe" %JOPTS% -jar ..\libs\LoginServer.jar
set RC=%ERRORLEVEL%
if "%RC%"=="2" (
    echo LoginServer restart requested, restarting in 5 s ...
    timeout /t 5 /nobreak >nul
    goto run
)
if not "%RC%"=="0" (
    echo.
    echo LoginServer stopped with exit code %RC%. See login\log\ and README_RU.txt.
    pause
)
exit /b %RC%
