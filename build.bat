@echo off
rem Requires JDK 25 and Gradle 9.6 on PATH (e.g. winget install Gradle.Gradle)
gradle build
echo.
echo Jar is in build\libs\  (use the one WITHOUT -sources)
pause
