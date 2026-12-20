[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Backup,
    [string]$Database = "data/relay.db",
    [string]$Snapshot = "data/model-snapshot.json",
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$backupPath = [IO.Path]::GetFullPath($Backup)
if (-not [IO.File]::Exists($backupPath)) { throw "Backup not found: $backupPath" }
if (-not $Force -and $env:CONFIRM_RESTORE -ne "yes") {
    throw "Stop all relay instances, then pass -Force or set CONFIRM_RESTORE=yes."
}

$checksumFile = "$backupPath.sha256"
if ([IO.File]::Exists($checksumFile)) {
    $expected = ((Get-Content -LiteralPath $checksumFile -Raw).Trim() -split '\s+')[0].ToLowerInvariant()
    $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $backupPath).Hash.ToLowerInvariant()
    if ($expected -ne $actual) { throw "Backup checksum mismatch" }
}

$dbPath = [IO.Path]::GetFullPath($Database)
$dbDir = [IO.Path]::GetDirectoryName($dbPath)
if ($dbDir) { [IO.Directory]::CreateDirectory($dbDir) | Out-Null }
$tempRestore = "$dbPath.restore.tmp"
[IO.File]::Copy($backupPath, $tempRestore, $true)
if ([IO.File]::Exists("$dbPath-wal")) { [IO.File]::Delete("$dbPath-wal") }
if ([IO.File]::Exists("$dbPath-shm")) { [IO.File]::Delete("$dbPath-shm") }
Move-Item -LiteralPath $tempRestore -Destination $dbPath -Force

$snapshotBackup = "$backupPath.model-snapshot.json"
$snapshotPath = [IO.Path]::GetFullPath($Snapshot)
if ([IO.File]::Exists($snapshotBackup)) {
    $snapshotDir = [IO.Path]::GetDirectoryName($snapshotPath)
    if ($snapshotDir) { [IO.Directory]::CreateDirectory($snapshotDir) | Out-Null }
    [IO.File]::Copy($snapshotBackup, $snapshotPath, $true)
}

[pscustomobject]@{
    restored = $dbPath
    snapshot = if ([IO.File]::Exists($snapshotBackup)) { $snapshotPath } else { $null }
}