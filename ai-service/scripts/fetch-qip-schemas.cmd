@echo off
setlocal EnableExtensions
REM Windows launcher for fetch-qip-schemas.sh (Maven cannot CreateProcess a .sh file).
REM Prefers Git Bash over WSL bash.exe (WSL mishandles Windows paths from Maven).

set "SCRIPT=%~1"
if "%SCRIPT%"=="" set "SCRIPT=%~dp0fetch-qip-schemas.sh"

if defined QIP_SCHEMAS_BASH (
  "%QIP_SCHEMAS_BASH%" "%SCRIPT%"
  exit /b %ERRORLEVEL%
)

if exist "%ProgramFiles%\Git\bin\bash.exe" (
  "%ProgramFiles%\Git\bin\bash.exe" "%SCRIPT%"
  exit /b %ERRORLEVEL%
)
if exist "%ProgramFiles(x86)%\Git\bin\bash.exe" (
  "%ProgramFiles(x86)%\Git\bin\bash.exe" "%SCRIPT%"
  exit /b %ERRORLEVEL%
)
if exist "%LOCALAPPDATA%\Programs\Git\bin\bash.exe" (
  "%LOCALAPPDATA%\Programs\Git\bin\bash.exe" "%SCRIPT%"
  exit /b %ERRORLEVEL%
)

echo fetch-qip-schemas: Git Bash not found. Install Git for Windows or set QIP_SCHEMAS_BASH to bash.exe >&2
exit /b 1
