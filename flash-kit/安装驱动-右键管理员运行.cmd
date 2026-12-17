@echo off
chcp 65001 >nul
cd /d "%~dp0"
net session >nul 2>&1
if not "%errorlevel%"=="0" (
    echo 请右键本文件，选择“以管理员身份运行”。
    echo.
    pause
    exit /b 1
)
pnputil.exe /add-driver "%~dp0drivers\sprdadb.inf" /install
echo.
pause
