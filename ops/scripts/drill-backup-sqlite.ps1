[CmdletBinding()]
param(
    [string]$Database = "data/relay.db",
    [string]$Snapshot = "data/model-snapshot.json",
    [switch]$AllowRunningCopy,
    [switch]$KeepArtifacts
)

$ErrorActionPreference = "Stop"
$started = [DateTime]::UtcNow
$tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$stamp = $started.ToString("yyyyMMddTHHmmssZ")
$workDir = [IO.Path]::GetFullPath((Join-Path $tempRoot "relay-sqlite-drill-$stamp"))
if (-not $workDir.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Drill work directory escaped the system temp directory"
}
[IO.Directory]::CreateDirectory($workDir) | Out-Null

try {
    $backupScript = Join-Path $PSScriptRoot "backup-sqlite.ps1"
    $restoreScript = Join-Path $PSScriptRoot "restore-sqlite.ps1"
    $backupDir = Join-Path $workDir "backups"
    $restoreDb = Join-Path $workDir "restored.db"
    $restoreSnapshot = Join-Path $workDir "restored-model-snapshot.json"

    $backupResult = & $backupScript -Database $Database -Snapshot $Snapshot `
        -BackupDir $backupDir -RetentionDays 0 -AllowRunningCopy:$AllowRunningCopy
    if (-not $backupResult -or -not $backupResult.backup -or -not [IO.File]::Exists([string]$backupResult.backup)) {
        throw "SQLite backup drill did not produce a backup file"
    }

    & $restoreScript -Backup ([string]$backupResult.backup) -Database $restoreDb `
        -Snapshot $restoreSnapshot -Force | Out-Null
    if (-not [IO.File]::Exists($restoreDb)) {
        throw "SQLite restore did not produce the target database"
    }

    $backupHash = (Get-FileHash -Algorithm SHA256 -LiteralPath ([string]$backupResult.backup)).Hash
    $restoreHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $restoreDb).Hash
    if ($backupHash -ne $restoreHash) {
        throw "Restored SQLite hash does not match the backup"
    }

    $integrity = "sha256_match"
    $sqlite = Get-Command sqlite3 -ErrorAction SilentlyContinue
    if ($sqlite) {
        $integrityOutput = & $sqlite.Source $restoreDb "PRAGMA integrity_check;"
        if ($LASTEXITCODE -ne 0 -or (($integrityOutput -join "`n").Trim() -ne "ok")) {
            throw "SQLite PRAGMA integrity_check failed: $($integrityOutput -join '; ')"
        }
        $integrity = "sqlite3_integrity_check"
    }

    $snapshotChecked = $false
    $sourceSnapshot = [IO.Path]::GetFullPath($Snapshot)
    if ([IO.File]::Exists($sourceSnapshot)) {
        if (-not [IO.File]::Exists($restoreSnapshot)) {
            throw "Model snapshot was backed up but not restored"
        }
        $sourceSnapshotHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $sourceSnapshot).Hash
        $restoredSnapshotHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $restoreSnapshot).Hash
        if ($sourceSnapshotHash -ne $restoredSnapshotHash) {
            throw "Restored model snapshot hash does not match the source"
        }
        $snapshotChecked = $true
    }

    $duration = [int]([DateTime]::UtcNow - $started).TotalMilliseconds
    [pscustomobject]@{
        sqlite_backup_drill = "success"
        backup = [string]$backupResult.backup
        restored = $restoreDb
        backup_bytes = (Get-Item -LiteralPath ([string]$backupResult.backup)).Length
        integrity = $integrity
        snapshot_checked = $snapshotChecked
        duration_ms = $duration
        artifact_dir = if ($KeepArtifacts) { $workDir } else { $null }
    }
} finally {
    if (-not $KeepArtifacts -and $workDir.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $workDir)) {
        Remove-Item -LiteralPath $workDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}