@echo off
setlocal
cd /d "%~dp0"
title L2 Mobius Interlude - Installer
echo ============================================================
echo  L2J Mobius Interlude - one-time installer
echo  Downloads Java 27 and MariaDB 11.8 (about 250 MB) into
echo  the "runtime" folder. Admin rights are NOT required.
echo ============================================================
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0install.ps1" %*
if errorlevel 1 (
    echo.
    echo ************************************************************
    echo  INSTALLATION FAILED - read the red text above.
    echo  See README_RU.txt, section "Troubleshooting".
    echo ************************************************************
    pause
    exit /b 1
)
echo.
pause
exit /b 0
