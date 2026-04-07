@echo off
set "RQ_NATIVE_ROOT=%~sdp0"
cd /d "%~dp0"
if exist ".runtime\jdk\bin\java.exe" set "JAVA_HOME=%CD%\.runtime\jdk"
"%JAVA_HOME%\bin\java.exe" -Djava.io.tmpdir="%CD%\.runtime" -jar target\queue-1.0.jar
exit /b %errorlevel%
