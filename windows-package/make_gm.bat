@echo off
setlocal
cd /d "%~dp0"
set DBPORT=3306
if exist "runtime\db.port" set /p DBPORT=<"runtime\db.port"
set CHAR=%~1
set LVL=%~2
if "%CHAR%"=="" set /p CHAR=Character name (create it in the game first, then log out): 
if "%LVL%"=="" set LVL=100
set "DBAUTH=--no-defaults"
if exist "runtime\db-admin.cnf" set "DBAUTH=--defaults-file=runtime\db-admin.cnf"
"runtime\mariadb\bin\mariadb.exe" %DBAUTH% --protocol=tcp -h127.0.0.1 -P%DBPORT% -uroot l2jmobiusinterlude -e "UPDATE characters SET accesslevel=%LVL% WHERE char_name='%CHAR%'; SELECT ROW_COUNT() AS updated_rows;"
echo.
echo If updated_rows = 1 then log in with this character again - it is now GM (access level %LVL%).
echo If 0: wrong name, or MariaDB is not running (start_db.bat).
pause
