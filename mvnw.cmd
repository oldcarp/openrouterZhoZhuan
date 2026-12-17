@echo off
setlocal
set "JAVA_HOME=D:\Program Files (x86)\idea-2025.3.4.win\jbr"
set "PATH=%JAVA_HOME%\bin;%PATH%"
set MVN_PROJECT_DIR=%~dp0
java -Dmaven.multiModuleProjectDirectory=%MVN_PROJECT_DIR% -classpath "%MVN_PROJECT_DIR%.mvn-wrapper.jar" org.apache.maven.wrapper.MavenWrapperMain %*
