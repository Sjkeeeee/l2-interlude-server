@echo off
setlocal
cd /d "%~dp0"
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
"runtime\mariadb\bin\mariadb.exe" --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot l2jmobiusinterlude
pause
