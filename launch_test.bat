@echo off
setlocal enabledelayedexpansion

echo ===========================================================================
echo  MeteorBounce / Frankenstein Client Windows Test Launcher
echo ===========================================================================

set "PROJECT_ROOT=%~dp0"
set "USERNAME=FrankensteinTest"
set "JVM_MEM=4G"

if exist "%PROJECT_ROOT%MeteorBounce-Release\gradlew.bat" (
    cd /d "%PROJECT_ROOT%MeteorBounce-Release"
) else if exist "%PROJECT_ROOT%LiquidBounce\gradlew.bat" (
    cd /d "%PROJECT_ROOT%LiquidBounce"
) else (
    cd /d "%PROJECT_ROOT%"
)

echo [*] Working Directory: %CD%
echo [*] Target Username  : %USERNAME%
echo [*] Max Heap Memory  : %JVM_MEM%
echo [*] Launching Fabric Client via gradlew.bat...
echo ===========================================================================

call gradlew.bat runClient --offline -Dorg.gradle.jvmargs="-Xmx%JVM_MEM% -XX:+UseG1GC" --args="--username %USERNAME%"

if %ERRORLEVEL% NEQ 0 (
    echo.
    echo [-] Offline launch exited with code %ERRORLEVEL%.
    echo [*] Retrying with online dependency resolution...
    call gradlew.bat runClient -Dorg.gradle.jvmargs="-Xmx%JVM_MEM% -XX:+UseG1GC" --args="--username %USERNAME%"
)

pause
