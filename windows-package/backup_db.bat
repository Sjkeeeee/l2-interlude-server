@echo off
setlocal
rem backup_db.bat        - one backup, waits for a key at the end
rem backup_db.bat auto   - for Task Scheduler: no pause, keeps the last 7 backups
cd /d "%~dp0"
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
for /f %%t in ('powershell.exe -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"') do set STAMP=%%t
if not exist backup mkdir backup
"runtime\mariadb\bin\mariadb-dump.exe" --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot --single-transaction --default-character-set=utf8mb4 --result-file="%~dp0backup\l2jmobiusinterlude_%STAMP%.sql" l2jmobiusinterlude
if errorlevel 1 (
    echo Backup FAILED. Is the database running?
    del "%~dp0backup\l2jmobiusinterlude_%STAMP%.sql" >nul 2>nul
    if /i not "%~1"=="auto" pause
    exit /b 1
)
echo Backup saved to backup\l2jmobiusinterlude_%STAMP%.sql
rem keep only the 7 newest backups
powershell.exe -NoProfile -Command "Get-ChildItem -LiteralPath '%~dp0backup' -Filter 'l2jmobiusinterlude_*.sql' | Sort-Object Name -Descending | Select-Object -Skip 7 | Remove-Item -Force"
if /i not "%~1"=="auto" pause
exit /b 0
