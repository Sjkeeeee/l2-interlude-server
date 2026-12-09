@echo off
rem Usage: apply_preset.bat x1|x3|x7   (stop the game server first, then start it again)
setlocal
if "%~1"=="" (
  echo Usage: apply_preset.bat x1^|x3^|x7
  echo   x1 = retail Interlude rates ^(default^), x3, x7
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0apply_preset.ps1" -Preset "%~1"
exit /b %ERRORLEVEL%
