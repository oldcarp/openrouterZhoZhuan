@echo off
setlocal
if not defined JAVA_HOME if exist "D:\Program Files (x86)\idea-2025.3.4.win\jbr\bin\java.exe" (
  set "JAVA_HOME=D:\Program Files (x86)\idea-2025.3.4.win\jbr"
)
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
set "MVN_PROJECT_DIR=%~dp0"
if "%MVN_PROJECT_DIR:~-1%"=="\" set "MVN_PROJECT_DIR=%MVN_PROJECT_DIR:~0,-1%"
java -Dmaven.multiModuleProjectDirectory="%MVN_PROJECT_DIR%" -classpath "%MVN_PROJECT_DIR%\.mvn\wrapper\maven-wrapper.jar" org.apache.maven.wrapper.MavenWrapperMain %*