@echo off
setlocal
cd /d "%~dp0" || exit /b 1
set "JAVA=java.exe"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if not defined ARCANA_XMS set "ARCANA_XMS=2G"
if not defined ARCANA_XMX set "ARCANA_XMX=4G"
"%JAVA%" "-Xms%ARCANA_XMS%" "-Xmx%ARCANA_XMX%" -jar fabric-server-launch.jar nogui %*
exit /b %ERRORLEVEL%
