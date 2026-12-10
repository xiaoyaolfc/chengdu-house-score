@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

if exist ".venv\Scripts\python.exe" (
    echo [1/3] Virtual environment found, skipping setup.
    goto run
)

echo [1/3] Creating virtual environment...
call :findpython
if errorlevel 1 goto nopython
!PYEXE! -m venv .venv
if errorlevel 1 goto fail

echo [2/3] Installing dependencies...
".venv\Scripts\python.exe" -m pip install -q -r requirements.txt
if errorlevel 1 goto fail

:run
echo [3/3] Starting server...
echo.
echo   Open in browser: http://127.0.0.1:8848
echo   First time? Run login.bat first.
echo.
".venv\Scripts\python.exe" app.py
goto end

:findpython
REM The "python" on PATH may be a Microsoft Store stub that fails silently.
REM Try py launcher first, then python, then python3.
set "PYEXE="
py -3 --version >nul 2>&1 && set "PYEXE=py -3"
if not defined PYEXE python --version >nul 2>&1 && set "PYEXE=python"
if not defined PYEXE python3 --version >nul 2>&1 && set "PYEXE=python3"
if not defined PYEXE exit /b 1
echo   Using: !PYEXE!
exit /b 0

:nopython
echo.
echo Python not found. Please install Python 3.11+ from https://www.python.org/downloads/
echo IMPORTANT: check "Add python.exe to PATH" during installation.
echo.
pause
goto end

:fail
echo.
echo Setup failed. Try deleting the .venv folder and running start.bat again.
pause

:end
endlocal
