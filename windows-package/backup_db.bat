@echo off
setlocal
cd /d "%~dp0"
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
for /f %%t in ('powershell.exe -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"') do set STAMP=%%t
if not exist backup mkdir backup
"runtime\mariadb\bin\mariadb-dump.exe" --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot --single-transaction --default-character-set=utf8mb4 --result-file="%~dp0backup\l2jmobiusinterlude_%STAMP%.sql" l2jmobiusinterlude
if errorlevel 1 (echo Backup FAILED. Is the database running? ) else (echo Backup saved to backup\l2jmobiusinterlude_%STAMP%.sql)
pause
