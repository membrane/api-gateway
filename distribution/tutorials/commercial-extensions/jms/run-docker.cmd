@echo off
setlocal EnableExtensions DisableDelayedExpansion

set "DIR=%~dp0"
if "%DIR:~-1%"=="\" set "DIR=%DIR:~0,-1%"
set "IMAGE=predic8/membrane:7.10.1"

rem Without an explicit -c the container falls back to its own baked-in
rem conf/apis.yaml and silently ignores the one in this directory.
set ARGS=%*
if not defined ARGS if exist "%DIR%\conf\apis.yaml" set "ARGS=-c conf/apis.yaml"

rem The image does not contain the extension and the JMS client: mount them from the lib folder of Membrane
set "JARS="
for %%f in ("%DIR%\..\..\..\lib\membrane-jms-extension-*.jar" "%DIR%\..\..\..\lib\artemis-jakarta-client-all-*.jar") do call :addjar "%%~ff"

rem Ports 2000-2010, 8443 (TLS) and 9000 (admin console) are published.
rem For a configuration listening elsewhere, publish it additionally, e.g.:
rem   set "MEMBRANE_DOCKER_OPTS=-p 3128:3128"
rem JAVA_OPTS from the host environment is passed on to the JVM in the container.
rem Paths in it must be valid inside the container, relative ones resolve against /opt/membrane.

rem Bind-mount this directory so config edits on the host are picked up live.
rem Mounted at /opt/membrane/work, not /opt/membrane/conf: the image ships its own
rem console-only conf/log4j2.xml that must not be shadowed.
set "CID="
for /f "delims=" %%i in ('docker create -p 2000-2010:2000-2010 -p 8443:8443 -p 9000:9000 -e JAVA_OPTS %MEMBRANE_DOCKER_OPTS% %JARS% --add-host=host.docker.internal:host-gateway -e BROKER_HOST=host.docker.internal -v "%DIR%:/opt/membrane/work" -w /opt/membrane/work --entrypoint /opt/membrane/membrane.sh %IMAGE% %ARGS%') do set "CID=%%i"
if not defined CID endlocal & exit /b 1

set "CLEANUP_CMD=docker rm -f %CID% >nul 2>nul"

docker start -a "%CID%"
set "STATUS=%ERRORLEVEL%"

%CLEANUP_CMD%
endlocal & exit /b %STATUS%

:addjar
set JARS=%JARS% -v "%~1:/opt/membrane/lib/%~nx1"
exit /b 0
