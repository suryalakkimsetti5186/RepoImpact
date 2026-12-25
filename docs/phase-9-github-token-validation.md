# Phase 9: GitHub token validation

Startup validation (Phase 8, unchanged in Phase 9) already authenticates configured tokens against `GET /user` and probes up to five allow-listed repositories. Outcomes: 200 valid; 401 `GITHUB_TOKEN_INVALID` or `GITHUB_TOKEN_EXPIRED` (expiration header); 403 `GITHUB_TOKEN_FORBIDDEN`, `GITHUB_TOKEN_SSO` or rate limit (warning); GitHub unreachable: warning, startup continues; no token: warning when repositories are allow-listed. Messages never contain the token. These paths are covered by scripted-response unit tests only.

Live check against the real API, without starting the app:
`powershell -ExecutionPolicy Bypass -File scripts\check-github-token.ps1 -Repo owner/test-repo -PullRequest 1`
(hidden prompt for the token, or set the variable named by `-TokenEnvVar`). Status: **AWAITING ENVIRONMENT VALIDATION** until you run it with a dedicated test token. Fine-grained token for the dedicated repository only: Contents read, Pull requests read and write (comments), Metadata read. Never paste a token into chat or commit it; revoke one that was exposed.
