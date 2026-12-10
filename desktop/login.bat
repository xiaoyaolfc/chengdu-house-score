@echo off
setlocal
cd /d "%~dp0"

if not exist ".venv\Scripts\python.exe" (
    echo Please run start.bat first to set up the environment.
    pause
    goto end
)

echo Opening Chrome for Beike login...
echo Log in with your phone number, then press Enter here.
echo.
".venv\Scripts\python.exe" login.py
echo.
pause

:end
endlocal
