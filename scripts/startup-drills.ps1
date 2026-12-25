<#
.SYNOPSIS
  Phase 9 startup failure drills: proves RepoImpact refuses to start, with the expected error code, when
  (A) the database password is wrong, (B) the administrator password hash is missing, (C) the database is unreachable.

.DESCRIPTION
  Isolated by construction: separate Compose project names (repoimpact-drill-*), its own temporary env file, its own
  MySQL container and volume. The real .env, the real containers and the real volume are never read, changed or removed.
  Expected codes are the contract in StartupErrorContractTest: DB_AUTH_FAILED, ADMIN_INCOMPLETE, DB_UNREACHABLE.
  Exit code 0 only when all three drills fail as expected; 1 otherwise; 2 when prerequisites are missing.
  -DryRun prints the plan and checks prerequisites without starting anything.
#>
param(
  [int]$TimeoutSeconds = 120,
  [int]$HttpPort = 18080,
  [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$base = Join-Path $root 'docker-compose.yml'
$drill = Join-Path $root 'docker-compose.drill.yml'

# A syntactically valid but meaningless BCrypt string: it is not the hash of any password and unlocks nothing.
$dummyHash = '$2a$10$' + ('a' * 53)
$dummyPassword = 'drill-' + [guid]::NewGuid().ToString('N')   # random, used only inside the throwaway drill database

function Fail($msg) { Write-Host "FAIL: $msg"; $script:failed = $true }
$script:failed = $false

# --- prerequisites -------------------------------------------------------------------------------------------------
foreach ($f in @($base, $drill)) { if (-not (Test-Path $f)) { Write-Host "Missing $f"; exit 2 } }
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Write-Host 'Docker CLI not found.'; exit 2 }
if ($DryRun) {
  Write-Host 'DRY RUN: would run drills A (DB_AUTH_FAILED), B (ADMIN_INCOMPLETE), C (DB_UNREACHABLE) in projects repoimpact-drill-a/b/c.'
  Write-Host "Timeout per drill: $TimeoutSeconds s. Port: $HttpPort. Nothing was started."
  exit 0
}
docker info --format '{{.ServerVersion}}' *> $null
if ($LASTEXITCODE -ne 0) { Write-Host 'Docker engine is not running.'; exit 2 }
docker image inspect repoimpact/app:local *> $null
if ($LASTEXITCODE -ne 0) { Write-Host 'Image repoimpact/app:local not found. Run: docker compose build'; exit 2 }

$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('repoimpact-drill-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmp | Out-Null
$envFile = Join-Path $tmp 'drill.env'

function Write-DrillEnv {
  # Interpolation values for the drill project and the application's replacement env file. No real secrets.
  $lines = @(
    "MYSQL_ROOT_PASSWORD=$dummyPassword",
    'REPOIMPACT_DB_USER=drill',
    "REPOIMPACT_DB_PASSWORD=$dummyPassword",
    "GITHUB_WEBHOOK_SECRET=drill-secret-$dummyPassword",
    'REPOIMPACT_ALLOWED_REPOS='
  )
  Set-Content -Path $envFile -Value $lines -Encoding ASCII
}

function Invoke-Drill($name, $code, $expectExitNonZero, $envOverrides, $withMysql) {
  # Windows PowerShell 5.1 turns ANY stderr line of a native command that is redirected with 2>&1 into a terminating
  # error under 'Stop' (docker prints progress such as "Container ... Stopping" on stderr). Success is judged by
  # exit codes and container state below, so errors are not terminating inside this function.
  $ErrorActionPreference = 'Continue'
  $project = "repoimpact-drill-$name"
  Write-Host "--- Drill $($name.ToUpper()): expecting $code"
  Write-DrillEnv
  $e = @{
    DRILL_ENV_FILE = $envFile; DRILL_HTTP_PORT = "$HttpPort"; DRILL_APP_DB_PASSWORD = $dummyPassword
    DRILL_DB_URL = 'jdbc:mysql://mysql:3306/repoimpact?connectionTimeZone=UTC'
    DRILL_ADMIN_USERNAME = 'admin'; DRILL_ADMIN_HASH = $dummyHash; DRILL_DB_WAIT_SECONDS = '5'
  }
  foreach ($k in $envOverrides.Keys) { $e[$k] = $envOverrides[$k] }
  foreach ($k in $e.Keys) { Set-Item -Path "Env:$k" -Value $e[$k] }
  $compose = @('compose', '-p', $project, '--env-file', $envFile, '-f', $base, '-f', $drill)
  try {
    if ($withMysql) {
      & docker @compose up -d --wait mysql 2>&1 | Out-Null
      if ($LASTEXITCODE -ne 0) { Fail "$name`: the temporary MySQL did not become healthy"; return }
    }
    $sw = [Diagnostics.Stopwatch]::StartNew()
    & docker @compose up -d --no-deps app 2>&1 | Out-Null
    $cid = ([string](& docker @compose ps -a -q app)).Trim()
    if (-not $cid) { Fail "$name`: application container was not created"; return }
    $state = ''
    while ($sw.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
      $state = (& docker inspect -f '{{.State.Status}}' $cid).Trim()
      if ($state -eq 'exited' -or $state -eq 'dead') { break }
      Start-Sleep -Seconds 2
    }
    $health = (& docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' $cid).Trim()
    $exit = (& docker inspect -f '{{.State.ExitCode}}' $cid).Trim()
    $logs = (& docker logs $cid 2>&1 | Out-String)
    $secs = [math]::Round($sw.Elapsed.TotalSeconds, 1)
    # The code reaches the container log in two forms: "[ERROR] CODE: ..." (replayed startup log) and "CODE: ..." inside Spring Boot's
    # failure-analysis block. Either proves the application reported that code. Only matching lines are shown.
    $codeRx = "(^|[\s\]])$([regex]::Escape($code)):"
    $lines = $logs -split "`r?`n"
    $evidence = (($lines | Where-Object { $_ -match $codeRx } | Select-Object -First 2 | ForEach-Object { $_.Trim() }) -join ' | ')
    if ($evidence.Length -gt 300) { $evidence = $evidence.Substring(0, 300) + '...' }
    Write-Host "state=$state exitCode=$exit health=$health seconds=$secs"
    Write-Host "evidence: $evidence"
    if ($state -ne 'exited') { Fail "$name`: container did not stop within $TimeoutSeconds s (state=$state)" }
    elseif ($exit -eq '0') { Fail "$name`: container exited with code 0, expected a failure" }
    elseif ($health -eq 'healthy') { Fail "$name`: container reported healthy" }
    elseif (-not ($lines | Where-Object { $_ -match $codeRx })) {
      Fail "$name`: expected error code $code was not in the log. Last log lines (secret-looking values masked):"
      $lines | Select-Object -Last 15 | ForEach-Object { Write-Host ('    ' + ($_ -replace '(?i)(password|secret|token|hash)=\S+', '$1=***')) }
    }
    else { Write-Host "PASS drill $($name.ToUpper()): exited $exit in ${secs}s with $code, never healthy" }
  }
  finally {
    # Only this drill project is removed (its containers, network and volumes). The real project is named differently.
    & docker @compose down -v --remove-orphans 2>&1 | Out-Null
    foreach ($k in $e.Keys) { Remove-Item -Path "Env:$k" -ErrorAction SilentlyContinue }
  }
}

try {
  Invoke-Drill 'a' 'DB_AUTH_FAILED' $true @{ DRILL_APP_DB_PASSWORD = 'definitely-not-the-password' } $true
  Invoke-Drill 'b' 'ADMIN_INCOMPLETE' $true @{ DRILL_ADMIN_HASH = '' } $true
  Invoke-Drill 'c' 'DB_UNREACHABLE' $true @{ DRILL_DB_URL = 'jdbc:mysql://127.0.0.1:1/repoimpact?connectionTimeZone=UTC' } $false
}
finally {
  Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
if ($script:failed) { Write-Host 'RESULT: FAIL (at least one drill did not behave as expected)'; exit 1 }
Write-Host 'RESULT: PASS (all three invalid starts failed fast with the expected code and never reported healthy)'
exit 0
