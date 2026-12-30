@echo off
setlocal
cd /d "%~dp0"
chcp 65001 >nul
set "PANEL_JAVA=runtime\java\bin\java.exe"
if not exist "%PANEL_JAVA%" set "PANEL_JAVA=java.exe"
"%PANEL_JAVA%" -jar "libs\ControlPanel.jar" %*
if errorlevel 1 pause
