<#
.SYNOPSIS  Checks a GitHub token against the real API and reports a verdict without ever printing the token.
.DESCRIPTION
  Mirrors the application's startup check (GET /user, GET /repos/{repo}) and adds a pull request read. The token is read
  from a secure prompt unless the environment variable named by -TokenEnvVar is set. Exit 0 = token valid and repository
  and PR readable; 1 = a check failed; 2 = bad input.
#>
param(
  [Parameter(Mandatory = $true)][string]$Repo,          # owner/name of the dedicated test repository
  [int]$PullRequest = 0,
  [string]$ApiUrl = 'https://api.github.com',
  [string]$TokenEnvVar = 'GITHUB_TOKEN',
  [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
if ($Repo -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { Write-Host 'Repo must look like owner/name'; exit 2 }
if ($DryRun) { Write-Host "DRY RUN: would call $ApiUrl/user, /repos/$Repo and (if given) /repos/$Repo/pulls/$PullRequest"; exit 0 }
$token = [Environment]::GetEnvironmentVariable($TokenEnvVar)
if (-not $token) {
  $sec = Read-Host -AsSecureString 'GitHub token (input hidden)'
  $token = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec))
}
if (-not $token) { Write-Host 'No token given.'; exit 2 }
$h = @{ Authorization = "Bearer $token"; 'X-GitHub-Api-Version' = '2022-11-28'; 'User-Agent' = 'repoimpact-token-check' }
$failed = $false
function Call($path) {
  try { $r = Invoke-WebRequest -UseBasicParsing -Uri "$ApiUrl$path" -Headers $h; return @{ Status = [int]$r.StatusCode; Headers = $r.Headers } }
  catch { $resp = $_.Exception.Response; if ($resp) { return @{ Status = [int]$resp.StatusCode; Headers = $resp.Headers } } else { return @{ Status = 0; Headers = @{} } } }
}
$u = Call '/user'
switch ($u.Status) {
  200 { Write-Host 'PASS token authenticates (GET /user 200)' }
  401 { if ($u.Headers['github-authentication-token-expiration']) { Write-Host 'FAIL GITHUB_TOKEN_EXPIRED: the token has expired. Create a new one.' } else { Write-Host 'FAIL GITHUB_TOKEN_INVALID: GitHub rejected the token (mistyped, revoked or wrong host).' }; $failed = $true }
  403 { Write-Host 'FAIL GITHUB_TOKEN_FORBIDDEN or rate limited: check permissions, SSO authorisation and rate limit.'; $failed = $true }
  0   { Write-Host 'WARN GitHub could not be reached (network or proxy).'; $failed = $true }
  default { Write-Host "WARN unexpected status $($u.Status) from GET /user"; $failed = $true }
}
if (-not $failed) {
  $r = Call "/repos/$Repo"
  if ($r.Status -eq 200) { Write-Host "PASS repository $Repo is readable" } else { Write-Host "FAIL repository $Repo answered $($r.Status): the token cannot see it"; $failed = $true }
  if ($PullRequest -gt 0) {
    $p = Call "/repos/$Repo/pulls/$PullRequest"
    if ($p.Status -eq 200) { Write-Host "PASS pull request #$PullRequest is readable" } else { Write-Host "FAIL pull request #$PullRequest answered $($p.Status)"; $failed = $true }
  }
  Write-Host 'Note: write permission for PR comments (Pull requests: write, or Issues: write) is proven only by posting a comment: use the GitHubLiveIT test (docs/phase-9-pr-comment-verification.md).'
}
$token = $null
if ($failed) { exit 1 } else { exit 0 }
