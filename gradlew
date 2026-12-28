#!/bin/sh
set -eu
root=$(CDPATH='' cd -P "$(dirname "$0")" && pwd)
java=java
if [ -n "${JAVA_HOME:-}" ]; then
    java=$JAVA_HOME/bin/java
fi
exec "$java" -Djava.awt.headless=true -Dorg.gradle.appname=gradlew -jar "$root/gradle/wrapper/gradle-wrapper.jar" "$@"
