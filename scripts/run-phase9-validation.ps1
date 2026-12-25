<#
.SYNOPSIS  Runs every Phase 9 live check on this machine in one go and writes phase9-validation.log (no secrets in it).
.DESCRIPTION
  Order: compose config, build and start, wait for healthy, health call, startup drills, hardening check (limits, logs),
  hardened (read-only) restart and check, back to the normal stack, backup, restore proof, image scan.
  Needs: Docker Desktop running, a .env in this folder (copy it from your Phase 8 folder). Take -SkipScan to leave out the
  long Trivy download. Exit 0 only if every step that ran passed. -DryRun prints the plan.
  Not covered here (needs GitHub and a public URL): the live webhook, token and PR comment checks; see docs\phase-9-*.md.
#>
param([switch]$SkipScan, [int]$HttpPort = 0, [switch]$DryRun)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$log = Join-Path (Get-Location) 'phase9-validation.log'
$steps = @('compose config', 'build and start', 'wait healthy + health call', 'startup drills', 'hardening (limits, log rotation)',
           'hardened restart + read-only check', 'back to normal stack', 'database backup', 'backup restore proof', 'image scan')
if ($DryRun) { $steps | ForEach-Object { Write-Host "DRY RUN step: $_" }; exit 0 }
if (-not (Test-Path .env)) { Write-Host 'No .env here. Copy it from your Phase 8 folder first.'; exit 2 }
$ErrorActionPreference = 'Continue'   # docker writes progress to stderr; success is decided by exit codes
Set-Content -Path $log -Value "Phase 9 validation $(Get-Date -Format s)" -Encoding ASCII
$results = [ordered]@{}
function Say($t) { Write-Host $t; Add-Content -Path $log -Value $t -Encoding ASCII }
function Step($name, [scriptblock]$body) {
  Say ""; Say "=== $name"
  $out = & $body 2>&1 | Out-String
  $code = $LASTEXITCODE
  if ($null -eq $code) { $code = 0 }
  Add-Content -Path $log -Value $out -Encoding ASCII
  Write-Host $out
  $script:results[$name] = $code
  Say "--- $name : exit $code"
}
function Get-Port {
  if ($HttpPort -gt 0) { return $HttpPort }
  $line = Get-Content .env | Where-Object { $_ -match '^\s*REPOIMPACT_HTTP_PORT\s*=' } | Select-Object -First 1
  if ($line) { return [int](($line -split '=', 2)[1].Trim().Trim('"').Trim("'")) }
  return 8080
}
function Wait-Healthy {
  $port = Get-Port
  for ($i = 0; $i -lt 40; $i++) {
    try { $r = Invoke-RestMethod "http://localhost:$port/api/health" -TimeoutSec 5; if ($r.status -eq 'ok') { Write-Host "health: status=$($r.status) startup=$($r.startup) (port $port)"; $global:LASTEXITCODE = 0; return }
    } catch { }
    Start-Sleep -Seconds 5
  }
  Write-Host "NOT healthy after 200 s on port $port"; docker compose logs app --tail 40; $global:LASTEXITCODE = 1
}

Step 'compose config' { docker compose config --quiet }
Step 'build and start' { docker compose up -d --build }
Step 'wait healthy + health call' { Wait-Healthy }
Step 'startup drills' { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\startup-drills.ps1 }
Step 'hardening (limits, log rotation)' { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-hardening.ps1 }
Step 'hardened restart + read-only check' {
  docker compose -f docker-compose.yml -f docker-compose.hardened.yml up -d
  if ($LASTEXITCODE -eq 0) { Wait-Healthy }
  if ($LASTEXITCODE -eq 0) { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-hardening.ps1 }
}
Step 'back to normal stack' { docker compose up -d; Wait-Healthy }
Step 'database backup' { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\backup-db.ps1 }
Step 'backup restore proof' { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-backup-restore.ps1 }
if ($SkipScan) { Say ''; Say '=== image scan: SKIPPED (-SkipScan)' } else { Step 'image scan' { powershell -NoProfile -ExecutionPolicy Bypass -File scripts\scan-image.ps1 } }

Say ''; Say '=== SUMMARY'
$bad = $false
foreach ($k in $results.Keys) { $v = $results[$k]; $t = 'PASS'; if ($v -ne 0) { $t = 'FAIL/NOT RUN (exit ' + $v + ')'; $bad = $true }; Say ("{0,-40} {1}" -f $k, $t) }
Say "Log written to $log"
if ($bad) { exit 1 } else { exit 0 }
