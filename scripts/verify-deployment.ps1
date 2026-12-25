# Phase 8 deployment verification (PowerShell). Run from the folder containing docker-compose.yml, after creating .env.
# Needs Docker Desktop running. Never prints secret values. Exit code 0 only when the app reports healthy.
$ErrorActionPreference = 'Stop'
if (-not (Test-Path .env)) { Write-Host 'FAIL: .env not found. Copy .env.example to .env and fill in the REQUIRED values.'; exit 2 }
function Step($n, $text, [scriptblock]$cmd) {
  Write-Host "[$n/6] $text"
  & $cmd
  if ($LASTEXITCODE -ne 0) { Write-Host "FAIL at: $text"; exit 1 }
}
Step 1 'docker info'            { docker info --format '{{.ServerVersion}}' }
Step 2 'docker compose config'  { docker compose config --quiet }
Step 3 'docker compose build'   { docker compose build }
Step 4 'docker compose up -d'   { docker compose up -d }
Write-Host '[5/6] waiting up to 150 s for /api/health'
$healthy = $false
for ($i = 0; $i -lt 30 -and -not $healthy; $i++) {
  try { $r = Invoke-WebRequest -UseBasicParsing http://localhost:8080/api/health; if ($r.StatusCode -eq 200) { $healthy = $true; Write-Host $r.Content } }
  catch { Start-Sleep -Seconds 5 }
}
Write-Host '[6/6] database connectivity'
docker compose exec -T mysql sh -c 'mysqladmin ping -h 127.0.0.1 -uroot -p"$MYSQL_ROOT_PASSWORD" --silent'
if ($LASTEXITCODE -eq 0) { Write-Host 'MySQL: ping OK' }
docker compose ps
if (-not $healthy) { Write-Host 'FAIL: not healthy. Read: docker compose logs app'; docker compose logs app --tail 60; exit 1 }
Write-Host 'PASS: application healthy. Stop with: docker compose down   (add -v to delete the database volume)'
