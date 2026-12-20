@echo off
cd /d "%~dp0"
echo ============================================
echo   Starting LibreTV Server (Port 8080)
echo ============================================
echo.
echo Local URL:   http://localhost:8080
echo LAN URLs (for Honor Projector / Phone):
for /f "tokens=2 delims=:" %%a in ('ipconfig ^| findstr /i "IPv4"') do (
    for /f "tokens=* delims= " %%b in ("%%a") do echo   http://%%b:8080
)
echo.
echo Press Ctrl+C to stop the server.
echo ============================================
echo.
npx next start -H 0.0.0.0 -p 8080
pause
