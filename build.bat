@echo off
setlocal

REM --- toolchain paths (edit here if you move them) ---
set "GRADLE_USER_HOME=D:\Minecraft\模组开发目录\gradle-home"
set "JAVA_HOME=D:\Minecraft\mcdev\jdk\jdk-25"

REM --- go to the folder that contains this script ---
cd /d "%~dp0"

echo.
echo ============================================
echo   Building HiFi Player
echo ============================================
echo.

call gradlew.bat build --no-configuration-cache

if errorlevel 1 goto failed

echo.
echo ============================================
echo   BUILD SUCCESSFUL
echo ============================================
echo.
echo Output:
for %%f in (build\libs\*.jar) do echo   %%~nxf   %%~zf bytes
echo.
echo Copy the jar from build\libs\ into .minecraft\mods\ to use it.
echo.
goto end

:failed
echo.
echo ============================================
echo   BUILD FAILED
echo ============================================
echo.
echo Scroll up and read the error messages above.
echo.

:end
pause