# PocketScan device snapshot helper (adb).
# Usage:
#   powershell -File device-snapshot.ps1 save demo
#   powershell -File device-snapshot.ps1 restore demo
#   powershell -File device-snapshot.ps1 list
#   powershell -File device-snapshot.ps1 clean demo
#
# Snapshot stores the Room database trio (db / wal / shm) and every page jpg
# under <repo>\.snapshots\<name>, then restore puts them back and restarts the app.

param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('save', 'restore', 'list', 'clean')]
    [string]$Action,
    [string]$Name = 'default'
)

$ErrorActionPreference = 'Stop'
$Package = 'com.example.pocketscan'
$DbDir = "/data/data/$Package/databases"
$PagesDir = "/data/data/$Package/files/pages"
$DbFiles = @('pocketscan.db', 'pocketscan.db-wal', 'pocketscan.db-shm')
$SnapshotRoot = Join-Path (Resolve-Path "$PSScriptRoot\..\..") '.snapshots'
$SnapshotDir = Join-Path $SnapshotRoot $Name

function Save-Base64([string]$remote, [string]$local) {
    $text = adb shell run-as $Package base64 -w 0 $remote
    [IO.File]::WriteAllText($local, $text)
}

function Restore-Base64([string]$local, [string]$remote) {
    # Push the payload to /data/local/tmp first: piping large base64 through
    # adb shell stdin is unreliable and corrupts the database.
    $tmp = "/data/local/tmp/ps_restore.b64"
    adb push $local $tmp | Out-Null
    adb shell chmod 644 $tmp | Out-Null
    adb shell "run-as $Package sh -c 'base64 -d $tmp > $remote'" | Out-Null
    adb shell rm -f $tmp | Out-Null
}

function Get-RemoteSize([string]$remote) {
    $raw = adb shell run-as $Package stat -c %s $remote
    $value = 0
    [int]::TryParse(($raw -join '').Trim(), [ref]$value) | Out-Null
    return $value
}

function Get-PageNames {
    $raw = adb shell run-as $Package ls $PagesDir
    return @($raw -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -like '*.jpg' })
}

switch ($Action) {
    'save' {
        New-Item -ItemType Directory -Force $SnapshotDir | Out-Null
        foreach ($file in $DbFiles) {
            Save-Base64 "$DbDir/$file" (Join-Path $SnapshotDir "$file.b64")
        }
        $pages = Get-PageNames
        foreach ($page in $pages) {
            Save-Base64 "$PagesDir/$page" (Join-Path $SnapshotDir "page_$page.b64")
        }
        $pages | Set-Content (Join-Path $SnapshotDir 'pages.txt') -Encoding ASCII
        Write-Host "saved $($pages.Count) pages to $SnapshotDir"
    }
    'restore' {
        if (-not (Test-Path $SnapshotDir)) { throw "snapshot not found: $SnapshotDir" }
        adb shell am force-stop $Package | Out-Null
        # Wait for the process to fully exit before overwriting the database files.
        Start-Sleep -Milliseconds 900
        foreach ($file in $DbFiles) {
            $local = Join-Path $SnapshotDir "$file.b64"
            if (Test-Path $local) { Restore-Base64 $local "$DbDir/$file" }
        }
        $dbLocal = Join-Path $SnapshotDir 'pocketscan.db.b64'
        $dbSize = Get-RemoteSize "$DbDir/pocketscan.db"
        if ($dbSize -lt 4096) {
            throw "database restore failed: remote db is only $dbSize bytes"
        }
        $keep = @(Get-Content (Join-Path $SnapshotDir 'pages.txt') -ErrorAction SilentlyContinue)
        $current = Get-PageNames
        $extra = $current | Where-Object { $keep -notcontains $_ }
        foreach ($page in $extra) {
            adb shell run-as $Package rm -f "$PagesDir/$page" | Out-Null
        }
        foreach ($page in $keep) {
            $local = Join-Path $SnapshotDir "page_$page.b64"
            if (Test-Path $local) { Restore-Base64 $local "$PagesDir/$page" }
        }
        adb shell am start -n "$Package/.MainActivity" | Out-Null
        Write-Host "restored $($keep.Count) pages"
    }
    'list' {
        if (-not (Test-Path $SnapshotRoot)) { Write-Host 'no snapshots'; break }
        Get-ChildItem $SnapshotRoot -Directory | ForEach-Object { $_.Name }
    }
    'clean' {
        if (Test-Path $SnapshotDir) {
            Remove-Item -Recurse -Force $SnapshotDir
            Write-Host "removed $SnapshotDir"
        }
    }
}
