@echo off
setlocal
set "HERE=%~dp0"
set "HERE=%HERE:~0,-1%"
set "JAVA=%MINDCRAFT_JAVA%"
if "%JAVA%"=="" if not "%JAVA_HOME%"=="" if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
if "%JAVA%"=="" for /f "delims=" %%j in ('where java 2^>nul') do (set "JAVA=%%j" & goto found)
:found
if "%JAVA%"=="" (
  echo mindcraft: no Java found. Install Java 25 ^(https://adoptium.net^) or set MINDCRAFT_JAVA to java.exe. 1>&2
  exit /b 1
)
"%JAVA%" -Dmindcraft.home="%HERE%" -jar "%HERE%\lib\mindcraft-cli.jar" %*
