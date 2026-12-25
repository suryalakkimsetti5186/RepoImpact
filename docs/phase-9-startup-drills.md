# Phase 9: startup failure drills

`scripts\startup-drills.ps1` starts the application in three deliberately broken configurations and checks that it fails fast with the exact error code and never reports healthy.

| Drill | Broken setting | Expected code | Source of the code |
|---|---|---|---|
| A | database password wrong (MySQL error 1045) | `DB_AUTH_FAILED` | `SystemProbes.classify` + `StartupValidator` |
| B | admin name set, admin password hash empty | `ADMIN_INCOMPLETE` (both empty: `ADMIN_MISSING`) | `StartupValidator` |
| C | database host unreachable (`127.0.0.1:1`), wait 5 s | `DB_UNREACHABLE` | `StartupValidator` after the bounded wait |

These codes already existed from Phase 8; none was invented. `StartupErrorContractTest` pins them, and also checks that the script expects the same three codes.

## Isolation
Own Compose projects `repoimpact-drill-a|b|c`, own temporary env file, own throw-away MySQL (own volume, no published port), `docker-compose.drill.yml` replaces the app's env file so the real `.env` is never read. `down -v` runs only for the drill project. The real containers, network and volume are not touched. The script returns 1 if a drill does not fail as expected, 2 if prerequisites are missing.

## Run
```
docker compose build
powershell -ExecutionPolicy Bypass -File scripts\startup-drills.ps1 -DryRun
powershell -ExecutionPolicy Bypass -File scripts\startup-drills.ps1
```
Expected output per drill: `state=exited exitCode=1 health=none ...` and `PASS drill X`. Final line `RESULT: PASS`. Status: **AWAITING ENVIRONMENT VALIDATION** until you run it.
