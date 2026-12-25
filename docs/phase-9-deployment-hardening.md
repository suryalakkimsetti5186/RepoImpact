# Phase 9: deployment hardening

Status of each item is in `docs/phase-9-completion-report.md`. Verification: `scripts\verify-hardening.ps1`.

## Resource limits
`docker-compose.yml` uses the service-level keys `mem_limit` and `cpus`, which Compose applies on a plain `docker compose up` (the swarm-style `deploy.resources` block is not relied on). Defaults: app 1536m / 2 CPUs; MySQL 1g / 1 CPU. The JVM heap follows the container limit (`MaxRAMPercentage=75`), so the app heap is about 1.1 GB by default. Adjust in `.env`: `REPOIMPACT_APP_MEM_LIMIT`, `REPOIMPACT_APP_CPUS`, `REPOIMPACT_DB_MEM_LIMIT`, `REPOIMPACT_DB_CPUS`. Analysing very large repositories may need more memory. Check what Docker applied: `docker inspect <container> --format "{{.HostConfig.Memory}} {{.HostConfig.NanoCpus}}"`.

## Logs and rotation
Both services use the `json-file` driver with `max-size` 10m and `max-file` 5 (override `REPOIMPACT_LOG_MAX_SIZE`, `REPOIMPACT_LOG_MAX_FILES`). The application logs through Spring Boot defaults: no request headers or bodies are logged, so `Authorization` headers and webhook payloads do not appear. Startup validation findings never contain tokens, secrets, passwords or hashes (tests assert this). `SecretLoggingGuardTest` fails the build if main code logs a variable whose name suggests a secret. Application errors keep their messages and class names.

## Read-only root filesystem (application only)
Opt in with `docker compose -f docker-compose.yml -f docker-compose.hardened.yml up -d`. It sets `read_only: true`, a 256 MB `tmpfs` on `/tmp`, drops all Linux capabilities and sets `no-new-privileges`. The application writes only to `/tmp` and the `/workspace` volume; nothing in the code writes under `/app`. MySQL is deliberately excluded. It is an override file, not the default, because it has not yet been run: `scripts\verify-hardening.ps1` checks the app starts healthy, `/app` is not writable and `/tmp` and `/workspace` are. If it fails, the log line from the app names the path it could not write; add only that path as a tmpfs.

## Image scan
`scripts\scan-image.ps1` (Trivy, pinned version, no Docker socket given to the scanner, image exported with `docker save`). Policy and exceptions: `ops/trivy/policy.md`, `ops/trivy/.trivyignore` (empty). Output: `scan-results/trivy-report.json` and `.txt`. The scan has not been run; do not read this repository as "vulnerability free".

## Unchanged and still prohibited
Docker socket not mounted; MySQL port not published; test execution disabled; PR comments disabled by default; HMAC, authentication and CSRF untouched.
