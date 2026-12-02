@echo off
cd /d "%~dp0"
where npm >nul 2>nul
if errorlevel 1 (
 echo Install Node.js LTS from https://nodejs.org/ then reopen this file.
 start https://nodejs.org/
 pause
 exit /b 1
)
call npm install
if errorlevel 1 (pause & exit /b 1)
call npm start
pause
