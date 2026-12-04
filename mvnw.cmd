@echo off
@REM ---------------------------------------------------------------------------
@REM Maven wrapper for Windows: runs Maven without installing it.
@REM The first run downloads the version in .mvn\wrapper\maven-wrapper.properties
@REM to %USERPROFILE%\.m2\wrapper\dists; later runs use that copy. Needs Java 17.
@REM Usage:  .\mvnw.cmd verify        .\mvnw.cmd -f orchestrator\pom.xml test
@REM ---------------------------------------------------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0.mvn\wrapper\mvnw.ps1" %*
exit /b %ERRORLEVEL%
