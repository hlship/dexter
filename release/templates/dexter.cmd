@echo off
setlocal

set "SCRIPT_DIR=%~dp0"
rem Remove trailing backslash
if "%SCRIPT_DIR:~-1%"=="\" set "SCRIPT_DIR=%SCRIPT_DIR:~0,-1%"

set "UBER_JAR=%SCRIPT_DIR%\{{uber-jar}}"

if not exist "%UBER_JAR%" (
    echo Error: dexter jar not found at %UBER_JAR% >&2
    exit /b 1
)

where java >nul 2>&1
if errorlevel 1 (
    echo Error: java not found; Dexter requires JDK 19 or newer ^(21+ recommended^) >&2
    exit /b 1
)

set "JAVA_MAJOR="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do (
    if not defined JAVA_MAJOR set "JAVA_MAJOR=%%~v"
)
rem JAVA_MAJOR is now like 21.0.2 or 1.8.0_392
for /f "tokens=1,2 delims=.-+_" %%a in ("%JAVA_MAJOR%") do (
    if "%%a"=="1" (set "JAVA_MAJOR=%%b") else (set "JAVA_MAJOR=%%a")
)

set "JAVA_OPTS="
if defined JAVA_MAJOR (
    if %JAVA_MAJOR% LSS 19 (
        echo Error: Dexter requires JDK 21 or newer ^(19 or 20 with preview features^); found Java %JAVA_MAJOR% >&2
        exit /b 1
    )
    if %JAVA_MAJOR% LSS 21 set "JAVA_OPTS=--enable-preview"
)

java %JAVA_OPTS% --enable-native-access=ALL-UNNAMED ^
  --class-path "%UBER_JAR%" ^
  clojure.main -m net.lewisship.dex.main %*
