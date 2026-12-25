# Phase 9: public GitHub webhook deployment

Goal: let GitHub itself deliver webhooks to RepoImpact over public HTTPS. Status: **AWAITING ENVIRONMENT VALIDATION** (needs your GitHub account and a public URL; not executable in the development sandbox).

## Method used: Cloudflare quick tunnel (no DNS or certificates to manage)
`scripts\public-webhook.ps1` starts `cloudflare/cloudflared` in a container that forwards to the app port on the host (default 8081 in your setup, `REPOIMPACT_HTTP_PORT`). TLS is terminated by Cloudflare. Only the application port is tunnelled; MySQL is never published. HMAC verification, the repository allow-list and authentication are not touched.

For a permanent endpoint use a reverse proxy with TLS (Caddy or nginx with a Let's Encrypt certificate and a DNS name pointing at your server) forwarding `https://your.domain/api/webhooks/github` to the app. Do not forward other paths unless you need the API publicly.

## Steps (PowerShell, in the project folder)
1. `.env` must contain a real `GITHUB_WEBHOOK_SECRET` (16+ characters) and `REPOIMPACT_ALLOWED_REPOS=owner/test-repo`. Then `docker compose up -d`.
2. `powershell -ExecutionPolicy Bypass -File scripts\public-webhook.ps1 -Action preflight -Port 8081`
3. `powershell -ExecutionPolicy Bypass -File scripts\public-webhook.ps1 -Action tunnel -Port 8081` prints the public URL.
4. GitHub, test repository, Settings > Webhooks > Add webhook:
   - Payload URL: `<public URL>/api/webhooks/github`
   - Content type: `application/json`
   - Secret: the value of `GITHUB_WEBHOOK_SECRET` (type it in the GitHub form; do not paste it anywhere else)
   - Events: "Let me select": **Pushes** and **Pull requests** (ping is sent automatically)
   - SSL verification: enabled. Active: checked.
5. Delivery verification: see `docs/phase-9-webhook-delivery-checklist.md`.
6. Cleanup: `scripts\public-webhook.ps1 -Action stop`, then delete or disable the webhook in GitHub.

## Troubleshooting
| Symptom in GitHub "Recent Deliveries" | Cause and fix |
|---|---|
| timeout / cannot connect | tunnel stopped or URL changed (quick tunnel URLs change on each start): update the Payload URL |
| 401 Invalid signature | secret in GitHub differs from `GITHUB_WEBHOOK_SECRET` (watch trailing spaces); never disable verification |
| 200 `pong` | normal for ping; no analysis is created |
| 202 then analysis FAILED with "not available in the repository" | the commit was force-pushed away or the repo is private and `GITHUB_TOKEN` is empty |
| webhook ignored for another repository | repository is not in `REPOIMPACT_ALLOWED_REPOS` |
