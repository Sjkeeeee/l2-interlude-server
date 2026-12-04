@echo off
setlocal
cd /d "%~dp0"
title L2 Mobius Interlude - Geodata installer
echo ============================================================
echo  Geodata installer: puts 163 region files (about 840 MB)
echo  into game\data\geodata and turns on pathfinding.
echo  Uses the L2Mobius-Geodata-Interlude-part*.zip files if they
echo  lie next to this script, otherwise downloads them.
echo ============================================================
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0install_geodata.ps1" %*
if errorlevel 1 (
    echo.
    echo ************************************************************
    echo  GEODATA INSTALLATION FAILED - read the red text above.
    echo  See README_RU.txt, section "GEODATA".
    echo ************************************************************
    pause
    exit /b 1
)
echo.
pause
exit /b 0
