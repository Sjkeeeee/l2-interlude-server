@echo off
setlocal
rem backup_db.bat        - one backup, waits for a key at the end
rem backup_db.bat auto   - for Task Scheduler: no pause, keeps the last 7 backups
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0backup_db.ps1"
set "BACKUP_RESULT=%ERRORLEVEL%"
if /i not "%~1"=="auto" pause
exit /b %BACKUP_RESULT%
