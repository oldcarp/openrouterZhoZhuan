#!/bin/sh
set -e
exec "java" -Dmaven.multiModuleProjectDirectory="$(dirname "$0")" -classpath ".mvn-wrapper.jar" org.apache.maven.wrapper.MavenWrapperMain "$@"
