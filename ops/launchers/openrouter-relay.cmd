@echo off
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0openrouter-relay.ps1" %*
exit /b %ERRORLEVEL%
