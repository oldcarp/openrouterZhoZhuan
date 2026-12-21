param(
    [switch]$Setup,
    [switch]$SetupOnly,
    [string]$Config = ""
)

$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$jar = Get-ChildItem -LiteralPath (Join-Path $root "target") -Filter "openrouter-relay-*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jar) {
    $jar = Get-ChildItem -LiteralPath $root -Filter "openrouter-relay-*.jar" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
}
if (-not $jar) {
    throw "未找到 openrouter-relay-*.jar，请先在项目目录运行 mvnw.cmd package 或使用 release 包。"
}
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$configPath = if ($Config) { $Config } elseif ($env:OPENROUTER_RELAY_CONFIG) { $env:OPENROUTER_RELAY_CONFIG } else {
    $homeDir = if ($env:OPENROUTER_RELAY_HOME) { $env:OPENROUTER_RELAY_HOME } else { Join-Path $env:USERPROFILE ".openrouter-relay" }
    Join-Path $homeDir "config.properties"
}
$arguments = @("-jar", $jar.FullName)
if ($Config) { $arguments += "--config=$Config" }
if ($Setup -or (-not (Test-Path -LiteralPath $configPath))) { $arguments += "--setup" }
if ($SetupOnly) { $arguments += "--setup-only" }
Set-Location -LiteralPath $root
& $java @arguments
exit $LASTEXITCODE
