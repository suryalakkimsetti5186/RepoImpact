<#
.SYNOPSIS  Logical backup of the RepoImpact MySQL database to backups\repoimpact-<timestamp>.sql.gz plus a .sha256 file.
.DESCRIPTION
  Consistent without stopping the application (mysqldump --single-transaction on InnoDB). The dump is written INSIDE the
  container and copied out with `docker compose cp`, because PowerShell 5.1 pipes and `>` re-encode bytes and corrupt a
  binary or UTF-8 stream. The root password is read inside the container from its own environment and never printed.
  Read-only with respect to the database. Keeps the newest -Keep backups (default 14) and deletes older ones in backups\ only.
#>
param([int]$Keep = 14)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$id = ([string](docker compose ps -q mysql)).Trim()
if (-not $id) { Write-Host 'The mysql service is not running.'; exit 2 }
New-Item -ItemType Directory -Force backups | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$name = "repoimpact-$stamp.sql.gz"
docker compose exec -T mysql sh -c "MYSQL_PWD=`"`$MYSQL_ROOT_PASSWORD`" mysqldump --single-transaction --routines --triggers --no-tablespaces --set-gtid-purged=OFF -uroot repoimpact | gzip -c > /tmp/$name && gzip -t /tmp/$name"
if ($LASTEXITCODE -ne 0) { Write-Host 'Dump or gzip integrity test failed; nothing was kept.'; docker compose exec -T mysql rm -f /tmp/$name; exit 1 }
docker compose cp "mysql:/tmp/$name" "backups/$name"
docker compose exec -T mysql rm -f /tmp/$name
$hash = (Get-FileHash "backups/$name" -Algorithm SHA256).Hash.ToLower()
Set-Content -Path "backups/$name.sha256" -Value "$hash  $name" -Encoding ASCII
$size = (Get-Item "backups/$name").Length
if ($size -lt 200) { Write-Host "Backup is suspiciously small ($size bytes)."; exit 1 }
Write-Host "Backup written: backups\$name ($size bytes), sha256 $hash"
Get-ChildItem backups -Filter 'repoimpact-*.sql.gz' | Sort-Object LastWriteTime -Descending | Select-Object -Skip $Keep | ForEach-Object {
  Remove-Item $_.FullName, "$($_.FullName).sha256" -ErrorAction SilentlyContinue; Write-Host "Retention: removed $($_.Name)" }
Write-Host 'Treat backups\ as secret: it holds repository metadata and analysis data. Do not commit it (it is git-ignored).'
exit 0
