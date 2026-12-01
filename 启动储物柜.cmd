@echo off
setlocal
cd /d "%~dp0"
where py.exe >nul 2>nul
if errorlevel 1 (
    python.exe "%~dp0local_run.py" start --open
) else (
    py.exe -3 "%~dp0local_run.py" start --open
)
if errorlevel 1 (
    pause
    exit /b 1
)
