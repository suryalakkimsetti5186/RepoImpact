<#
.SYNOPSIS  Scans the built application image with Trivy (OS packages and the jar's Maven dependencies).
.DESCRIPTION
  No Docker socket is mounted into the scanner: the image is exported with `docker save` and scanned from the tar file.
  Policy (ops/trivy/policy.md): fail on any fixable HIGH or CRITICAL finding that is not listed in ops/trivy/.trivyignore.
  Outputs: scan-results/trivy-report.json (machine readable) and scan-results/trivy-report.txt (human readable).
  Exit 0 = policy met, 1 = findings above the threshold, 2 = prerequisites missing. Never claims "vulnerability free".
#>
param([string]$Image = 'repoimpact/app:local', [string]$Severity = 'HIGH,CRITICAL', [switch]$DryRun)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$ignore = Join-Path (Get-Location) 'ops\trivy\.trivyignore'
if (-not (Test-Path $ignore)) { Write-Host "Missing $ignore"; exit 2 }
if ($DryRun) { Write-Host "DRY RUN: would scan $Image for $Severity, writing scan-results\trivy-report.json and .txt"; exit 0 }
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Write-Host 'Docker CLI not found.'; exit 2 }
docker image inspect $Image *> $null
if ($LASTEXITCODE -ne 0) { Write-Host "Image $Image not found. Run: docker compose build"; exit 2 }
New-Item -ItemType Directory -Force scan-results | Out-Null
$tar = Join-Path (Resolve-Path scan-results) 'image.tar'
docker save -o $tar $Image
if ($LASTEXITCODE -ne 0) { Write-Host 'docker save failed'; exit 2 }
$dir = (Resolve-Path scan-results).Path
$ig = (Resolve-Path 'ops\trivy').Path
$common = @('run', '--rm', '-v', "${dir}:/out", '-v', "${ig}:/cfg:ro", '-v', 'repoimpact-trivy-cache:/root/.cache/', 'aquasec/trivy:0.58.1',
            'image', '--input', '/out/image.tar', '--scanners', 'vuln', '--ignorefile', '/cfg/.trivyignore', '--ignore-unfixed')
# Two databases are downloaded once into the repoimpact-trivy-cache volume and reused afterwards:
#   the vulnerability DB (about 150 MB) and the Java DB (about 1 GB, used to identify the libraries inside the jar).
# A dropped connection restarts a download from zero, so each is tried against several registries, two attempts each.
function Get-TrivyDb($label, $flag, $repoFlag, $repos) {
  foreach ($repo in $repos) {
    for ($try = 1; $try -le 2; $try++) {
      Write-Host "Downloading $label from $repo (attempt $try of 2)"
      docker run --rm -v repoimpact-trivy-cache:/root/.cache/ aquasec/trivy:0.58.1 image $flag $repoFlag $repo --timeout 30m
      if ($LASTEXITCODE -eq 0) { return $true }
    }
  }
  return $false
}
$dbRepos = @('mirror.gcr.io/aquasec/trivy-db:2', 'ghcr.io/aquasecurity/trivy-db:2', 'public.ecr.aws/aquasecurity/trivy-db:2')
$javaRepos = @('mirror.gcr.io/aquasec/trivy-java-db:1', 'ghcr.io/aquasecurity/trivy-java-db:1', 'public.ecr.aws/aquasecurity/trivy-java-db:1')
$ok = (Get-TrivyDb 'vulnerability database' '--download-db-only' '--db-repository' $dbRepos)
if ($ok) { $ok = (Get-TrivyDb 'Java database' '--download-java-db-only' '--java-db-repository' $javaRepos) }
if (-not $ok) { Write-Host 'Trivy could not download its databases from any registry (unstable or filtered network). The image was NOT scanned. Re-run later; completed downloads are cached.'; Remove-Item $tar -ErrorAction SilentlyContinue; exit 2 }
$common += @('--skip-db-update', '--skip-java-db-update')
docker @common --format json --output /out/trivy-report.json --exit-code 0
if ($LASTEXITCODE -ne 0) { Write-Host 'Trivy could not scan (database download blocked?).'; Remove-Item $tar -ErrorAction SilentlyContinue; exit 2 }
docker @common --format table --severity $Severity --output /out/trivy-report.txt --exit-code 1
$code = $LASTEXITCODE
Remove-Item $tar -ErrorAction SilentlyContinue
if ($code -eq 0) { Write-Host "PASS: no fixable $Severity findings outside the documented exceptions. See scan-results\trivy-report.txt" ; exit 0 }
Write-Host "FAIL: findings at $Severity found. See scan-results\trivy-report.txt"; exit 1
