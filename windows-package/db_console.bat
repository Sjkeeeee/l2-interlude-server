@echo off
setlocal
cd /d "%~dp0"
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
set "DBAUTH=--no-defaults"
if exist "runtime\db-admin.cnf" set "DBAUTH=--defaults-file=runtime\db-admin.cnf"
"runtime\mariadb\bin\mariadb.exe" %DBAUTH% --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot l2jmobiusinterlude
pause
