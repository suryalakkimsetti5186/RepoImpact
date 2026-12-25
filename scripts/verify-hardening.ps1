<#
.SYNOPSIS  Verifies Phase 9 deployment hardening on a running stack: limits, log rotation, read-only root, no Docker socket.
.DESCRIPTION
  Run after: docker compose -f docker-compose.yml -f docker-compose.hardened.yml up -d --build
  Read-only: it only inspects containers. Exit 0 = every check passed, 1 = a check failed, 2 = stack not running.
#>
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$failed = $false
function Check($ok, $text) { if ($ok) { Write-Host "PASS $text" } else { Write-Host "FAIL $text"; $script:failed = $true } }

$app = ([string](docker compose ps -q app)).Trim(); $db = ([string](docker compose ps -q mysql)).Trim()
if (-not $app -or -not $db) { Write-Host 'The stack is not running (docker compose up -d first).'; exit 2 }

foreach ($pair in @(@('app', $app), @('mysql', $db))) {
  $n = $pair[0]; $id = $pair[1]
  $mem = [int64](docker inspect -f '{{.HostConfig.Memory}}' $id)
  $cpu = [int64](docker inspect -f '{{.HostConfig.NanoCpus}}' $id)
  # {{json ...}} needs no quotes inside the template; Windows PowerShell 5.1 would strip them from an index "max-size" template.
  $log = (([string](docker inspect -f '{{json .HostConfig.LogConfig}}' $id)) | ConvertFrom-Json)
  $drv = [string]$log.Type
  $max = [string]$log.Config.'max-size'
  $files = [string]$log.Config.'max-file'
  Check ($mem -gt 0) "$n memory limit is set ($([math]::Round($mem/1MB)) MiB)"
  Check ($cpu -gt 0) "$n CPU limit is set ($([math]::Round($cpu/1e9,2)) CPUs)"
  Check ($drv -eq 'json-file' -and $max -and $files) "$n log rotation: driver=$drv max-size=$max max-file=$files"
}
$mounts = docker inspect -f '{{range .Mounts}}{{.Source}} {{end}}' $app
Check ($mounts -notmatch 'docker\.sock') 'app has no Docker socket mount'
Check ((docker inspect -f '{{.HostConfig.PortBindings}}' $db) -notmatch '3306') 'MySQL has no published port'
$user = (docker exec $app id -u).Trim()
Check ($user -ne '0') "app runs as a non-root user (uid $user)"

$ro = (docker inspect -f '{{.HostConfig.ReadonlyRootfs}}' $app).Trim()
if ($ro -eq 'true') {
  Check $true 'app root filesystem is read-only'
  function Invoke-DockerQuiet {
    param([string[]]$DockerArguments)
    $stdout = [System.IO.Path]::GetTempFileName()
    $stderr = [System.IO.Path]::GetTempFileName()
    try {
      $process = Start-Process -FilePath 'docker' -ArgumentList $DockerArguments -NoNewWindow -Wait -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
      return $process.ExitCode
    } finally {
      Remove-Item $stdout, $stderr -Force -ErrorAction SilentlyContinue
    }
  }
  $writeExit = Invoke-DockerQuiet @('exec', $app, 'sh', '-c', '"touch /app/should-fail"')
  Check ($writeExit -ne 0) 'writing to /app fails'
  $tmpExit = Invoke-DockerQuiet @('exec', $app, 'sh', '-c', '"touch /tmp/ok && rm /tmp/ok"')
  Check ($tmpExit -eq 0) '/tmp is writable (tmpfs)'
  $workspaceExit = Invoke-DockerQuiet @('exec', $app, 'sh', '-c', '"touch /workspace/.ok && rm /workspace/.ok"')
  Check ($workspaceExit -eq 0) '/workspace is writable (volume)'
  $health = (docker inspect -f '{{.State.Health.Status}}' $app).Trim()
  Check ($health -eq 'healthy') "app is healthy under the read-only root (health=$health)"
} else { Write-Host 'INFO read-only root not enabled (start with docker-compose.hardened.yml to check it)' }
if ($failed) { Write-Host 'RESULT: FAIL'; exit 1 }
Write-Host 'RESULT: PASS'; exit 0
