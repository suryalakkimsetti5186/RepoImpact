<#
.SYNOPSIS  Helper for the public GitHub webhook test: preflight checks, quick HTTPS tunnel, delivery check, cleanup.
.DESCRIPTION
  Actions:
    preflight  checks Docker, the running app, secret and allow-list configuration (values are never printed)
    tunnel     starts a Cloudflare quick tunnel (cloudflared in a container) to the app and prints the public URL
    check      -DeliveryId <guid>  looks the GitHub delivery up in RepoImpact (needs -AdminUser; prompts for the password)
    stop       removes the tunnel container
  HMAC validation, the repository allow-list and authentication are never changed or bypassed by this script.
  A quick tunnel URL changes on every start; update the webhook "Payload URL" in GitHub each time.
#>
param(
  [Parameter(Mandatory = $true)][ValidateSet('preflight', 'tunnel', 'check', 'stop')][string]$Action,
  [int]$Port = 8081,
  [string]$DeliveryId,
  [string]$AdminUser = 'admin',
  [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$tunnelName = 'repoimpact-tunnel'

function Get-EnvValue($name) {
  if (-not (Test-Path .env)) { return '' }
  $line = Get-Content .env | Where-Object { $_ -match "^\s*$name\s*=" } | Select-Object -First 1
  if (-not $line) { return '' }
  return (($line -split '=', 2)[1]).Trim().Trim('"').Trim("'")
}

switch ($Action) {
  'preflight' {
    $bad = $false
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Write-Host 'FAIL docker not found'; $bad = $true }
    if (-not (Test-Path .env)) { Write-Host 'FAIL .env not found'; $bad = $true }
    $secret = Get-EnvValue 'GITHUB_WEBHOOK_SECRET'
    if (-not $secret) { Write-Host 'FAIL GITHUB_WEBHOOK_SECRET is empty (webhooks would be refused)'; $bad = $true }
    elseif ($secret.Length -lt 16 -or $secret -like 'change-me*') { Write-Host 'FAIL webhook secret is too short or still the placeholder'; $bad = $true }
    else { Write-Host "PASS webhook secret is set ($($secret.Length) characters, value hidden)" }
    $repos = Get-EnvValue 'REPOIMPACT_ALLOWED_REPOS'
    if (-not $repos) { Write-Host 'FAIL REPOIMPACT_ALLOWED_REPOS is empty: no repository would be analysed'; $bad = $true } else { Write-Host "PASS allow-list: $repos" }
    if ($DryRun) { Write-Host 'DRY RUN: skipped the health request'; if ($bad) { exit 1 } else { exit 0 } }
    try { $h = Invoke-RestMethod "http://localhost:$Port/api/health" -TimeoutSec 5; Write-Host "PASS app health: $($h.status) startup=$($h.startup)" }
    catch { Write-Host "FAIL app is not answering on http://localhost:$Port/api/health"; $bad = $true }
    if ($bad) { exit 1 }
    Write-Host 'Preflight passed. MySQL is not published by the Compose file; only the app port is tunnelled.'
    exit 0
  }
  'tunnel' {
    if ($DryRun) { Write-Host "DRY RUN: would start container $tunnelName (cloudflare/cloudflared:2024.12.2) tunnelling http://host.docker.internal:$Port"; exit 0 }
    docker rm -f $tunnelName 2>$null | Out-Null
    docker run -d --name $tunnelName cloudflare/cloudflared:2024.12.2 tunnel --no-autoupdate --url "http://host.docker.internal:$Port" | Out-Null
    $url = $null
    for ($i = 0; $i -lt 30 -and -not $url; $i++) {
      Start-Sleep -Seconds 2
      $m = [regex]::Match((docker logs $tunnelName 2>&1 | Out-String), 'https://[a-z0-9-]+\.trycloudflare\.com')
      if ($m.Success) { $url = $m.Value }
    }
    if (-not $url) { Write-Host 'FAIL no tunnel URL appeared; see: docker logs repoimpact-tunnel'; exit 1 }
    Write-Host "Public URL: $url"
    Write-Host "GitHub webhook Payload URL: $url/api/webhooks/github   (content type application/json; secret = GITHUB_WEBHOOK_SECRET)"
    try { $h = Invoke-RestMethod "$url/api/health" -TimeoutSec 15; Write-Host "PASS reachable from the internet: status=$($h.status)" } catch { Write-Host 'WARN the URL is not reachable yet; wait a few seconds and retry' }
    Write-Host 'Stop and clean up with: scripts\public-webhook.ps1 -Action stop'
    exit 0
  }
  'check' {
    if (-not $DeliveryId) { Write-Host 'Give -DeliveryId <X-GitHub-Delivery GUID from GitHub > Settings > Webhooks > Recent Deliveries>'; exit 2 }
    if ($DryRun) { Write-Host "DRY RUN: would query http://localhost:$Port/api/analyses for delivery $DeliveryId"; exit 0 }
    $cred = Get-Credential -UserName $AdminUser -Message 'RepoImpact admin (password is not stored)'
    $pair = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("$($cred.UserName):$($cred.GetNetworkCredential().Password)"))
    $rows = Invoke-RestMethod "http://localhost:$Port/api/analyses" -Headers @{ Authorization = "Basic $pair" }
    $hit = $rows | Where-Object { $_.deliveryId -eq $DeliveryId } | Select-Object -First 1
    if (-not $hit) { Write-Host 'No analysis carries this delivery id. Ping events are ignored by design (200 pong) and create no analysis.'; exit 1 }
    $hit | Select-Object id, deliveryId, kind, repository, branch, prNumber, baseSha, headSha, status, error, changedFiles, changedMethods, affectedMethods, createdAt, finishedAt | Format-List
    exit 0
  }
  'stop' {
    docker rm -f $tunnelName 2>$null | Out-Null
    Write-Host 'Tunnel container removed. Also delete or disable the webhook in GitHub (Settings > Webhooks) when finished.'
    exit 0
  }
}
