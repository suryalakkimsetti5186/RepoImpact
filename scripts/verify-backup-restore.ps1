<#
.SYNOPSIS
Verifies database backup restoration using a disposable MySQL instance.
#>
$ErrorActionPreference = 'Stop'

$Backup = Get-ChildItem ".\backups\*.sql.gz" |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1 -ExpandProperty FullName

if (-not $Backup) {
    throw "No backup found in .\backups"
}

$pw = "RestoreTest-$([guid]::NewGuid().ToString('N'))"
$tmp = "repoimpact-restore-test-$([guid]::NewGuid().ToString('N').Substring(0,8))"
$failed = $false

try {
    Write-Host "Starting disposable MySQL..."

    docker run -d --name $tmp `
        -e "MYSQL_ROOT_PASSWORD=$pw" `
        -e MYSQL_DATABASE=repoimpact mysql:8.4 | Out-Null

    if ($LASTEXITCODE -ne 0) {
        throw "Temporary MySQL startup failed"
    }

    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        docker exec -e "MYSQL_PWD=$pw" $tmp mysqladmin ping -h 127.0.0.1 -uroot --silent 2>$null
        if ($LASTEXITCODE -eq 0) {
            $ready = $true
            break
        }
        Start-Sleep 3
    }

    if (-not $ready) {
        throw "Temporary MySQL did not become ready"
    }

    Write-Host "Copying backup..."

    $copyOut = [System.IO.Path]::GetTempFileName()
    $copyErr = [System.IO.Path]::GetTempFileName()

    try {
        $copyProcess = Start-Process -FilePath 'docker' `
            -ArgumentList @('cp', ('"{0}"' -f $Backup), ('"{0}:/tmp/restore.sql.gz"' -f $tmp)) `
            -NoNewWindow -Wait -PassThru `
            -RedirectStandardOutput $copyOut -RedirectStandardError $copyErr

        if ($copyProcess.ExitCode -ne 0) {
            throw "Backup copy failed: $([System.IO.File]::ReadAllText($copyErr))"
        }

        Write-Host "Backup copied successfully."
    }
    finally {
        Remove-Item $copyOut, $copyErr -Force -ErrorAction SilentlyContinue
    }

    Write-Host "Restoring backup..."

    docker exec $tmp sh -c 'gzip -dc /tmp/restore.sql.gz | MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot repoimpact'

    if ($LASTEXITCODE -ne 0) {
        throw "Database restore failed"
    }

    Write-Host "Checking restored tables..."

    $tables = @(docker exec -e "MYSQL_PWD=$pw" $tmp mysql --batch --skip-column-names -uroot -e "SELECT table_name FROM information_schema.tables WHERE table_schema='repoimpact'")

    if ($LASTEXITCODE -ne 0 -or $tables.Count -eq 0) {
        throw "Restored database contains no tables"
    }

    $bad = $false

    foreach ($t in $tables) {
        $t = $t.Trim()
        $q = 'SELECT COUNT(*) FROM `repoimpact`.`' + $t + '`'

        Write-Host "Checking table: $t"

        $r = $q | docker exec -i -e "MYSQL_PWD=$pw" $tmp mysql --batch --skip-column-names -uroot 2>&1

        if ($LASTEXITCODE -ne 0) {
            throw "Restored count failed: $t - $r"
        }

        $r = ($r | Out-String).Trim()

        $l = $q | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --batch --skip-column-names -uroot' 2>&1

        if ($LASTEXITCODE -ne 0) {
            throw "Live count failed: $t - $l"
        }

        $l = ($l | Out-String).Trim()

        $note = 'same'

        if ($r -ne $l) {
            $note = 'DIFFERENT (backup/live data may differ)'
            $bad = $true
        }

        Write-Host ("{0,-40} restored={1} live={2} {3}" -f $t, $r, $l, $note)
    }

    Write-Host ""
    Write-Host "PASS: Backup restored and all table counts were checked."

    if ($bad) {
        Write-Host "NOTE: Some counts differ from the live database."
    }
}
catch {
    Write-Host "FAIL: $($_.Exception.Message)"
    $failed = $true
}
finally {
    docker rm -f $tmp 2>$null | Out-Null
    Write-Host "Temporary container cleanup completed."
}

if ($failed) { exit 1 } else { exit 0 }