[CmdletBinding()]
param(
    [string]$Database = "data/relay.db",
    [string]$Snapshot = "data/model-snapshot.json",
    [string]$BackupDir = "backups",
    [int]$RetentionDays = 14,
    [switch]$AllowRunningCopy
)

$ErrorActionPreference = "Stop"
$dbPath = [IO.Path]::GetFullPath($Database)
if (-not [IO.File]::Exists($dbPath)) { throw "SQLite database not found: $dbPath" }

$backupRoot = [IO.Path]::GetFullPath($BackupDir)
[IO.Directory]::CreateDirectory($backupRoot) | Out-Null
$timestamp = [DateTime]::UtcNow.ToString("yyyyMMddTHHmmssZ")
$backupFile = Join-Path $backupRoot "relay-sqlite-$timestamp.db"
$sqlite = Get-Command sqlite3 -ErrorAction SilentlyContinue
if ($sqlite) {
    & $sqlite.Source $dbPath ".backup '$($backupFile.Replace("'", "''"))'"
    if ($LASTEXITCODE -ne 0) { throw "sqlite3 backup failed" }
} else {
    $wal = "$dbPath-wal"
    if ([IO.File]::Exists($wal) -and (Get-Item -LiteralPath $wal).Length -gt 0 -and -not $AllowRunningCopy) {
        throw "Active WAL file exists. Use sqlite3 .backup, or stop the service and pass -AllowRunningCopy."
    }
    [IO.File]::Copy($dbPath, $backupFile, $true)
}

$snapshotPath = [IO.Path]::GetFullPath($Snapshot)
$snapshotBackup = "$backupFile.model-snapshot.json"
if ([IO.File]::Exists($snapshotPath)) {
    [IO.File]::Copy($snapshotPath, $snapshotBackup, $true)
}

$hash = Get-FileHash -Algorithm SHA256 -LiteralPath $backupFile
"$($hash.Hash.ToLowerInvariant())  $([IO.Path]::GetFileName($backupFile))" |
    Set-Content -LiteralPath "$backupFile.sha256" -Encoding ASCII

if ($RetentionDays -gt 0) {
    $cutoff = [DateTime]::Now.AddDays(-$RetentionDays)
    Get-ChildItem -LiteralPath $backupRoot -File -Filter "relay-sqlite-*" |
        Where-Object { $_.LastWriteTime -lt $cutoff } |
        Remove-Item -Force
}

[pscustomobject]@{
    backup = $backupFile
    checksum = "$backupFile.sha256"
    snapshot = if ([IO.File]::Exists($snapshotBackup)) { $snapshotBackup } else { $null }
}