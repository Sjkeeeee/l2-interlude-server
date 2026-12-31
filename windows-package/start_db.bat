@echo off
setlocal
cd /d "%~dp0"
if not exist "runtime\mariadb\bin\mariadbd.exe" (
    echo Run install.bat first.
    pause
    exit /b 1
)
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
set "DBAUTH=--no-defaults"
if exist "runtime\db-admin.cnf" set "DBAUTH=--defaults-file=runtime\db-admin.cnf"

"runtime\mariadb\bin\mariadb-admin.exe" %DBAUTH% --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot ping >nul 2>&1
if not errorlevel 1 (
    echo MariaDB is already running on port %DBPORT%.
    exit /b 0
)

echo Starting MariaDB on 127.0.0.1:%DBPORT% ...
start "L2 MariaDB - do not close" /min "%~dp0runtime\mariadb\bin\mariadbd.exe" --defaults-file="%~dp0runtime\my.ini" --console

set /a TRIES=0
:wait
timeout /t 1 /nobreak >nul
"runtime\mariadb\bin\mariadb-admin.exe" %DBAUTH% --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot ping >nul 2>&1
if not errorlevel 1 goto up
set /a TRIES+=1
if %TRIES% lss 90 goto wait
echo MariaDB did not start in 90 seconds. Port %DBPORT% busy? See README_RU.txt.
pause
exit /b 1
:up
echo MariaDB is up.
exit /b 0
