#!/bin/sh
# Requires JDK 25 and Gradle 9.6 on PATH (e.g. via SDKMAN: sdk install gradle 9.6.0)
gradle build && echo "Jar is in build/libs/ (use the one WITHOUT -sources)"
