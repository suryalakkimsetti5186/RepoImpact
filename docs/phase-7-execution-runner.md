# Phase 7.2 – Execution runner, persistence and REST endpoints

Milestone 7.2 adds the part of Phase 7 that decides *whether and when* to run the Phase 5-selected tests, records
what happened, and exposes it over HTTP. It builds on the 7.1 sandbox (`docs/phase-7-sandbox.md`).

## Verification status (read this first)

| Claim | Status |
|---|---|
| Runner logic: every status path, fork/commit checks, duplicates, saturation, recovery, cleanup | Unit-tested with a **fake sandbox** |
| In-memory store contract | Unit-tested |
| JDBC store (SQL, schema, row locking) | Written; run only by `mvn test` on H2 (MySQL mode), **never against MySQL** |
| Controller and security (CSRF, roles, grants) | Spring MockMvc tests, run only by `mvn test` |
| Redaction | Unit-tested; best effort, see limits below |
| Real Docker isolation, runner image, offline cache | **NOT verified** – nothing in 7.2 ran a container |
| GitHub integration, PR comments | Not started (7.3) |
| Automatic execution after Phase 5 | Not wired (7.4); only the admin `POST` starts a run |

## Architecture

```
POST /api/analyses/{id}/test-execution (ADMIN)
        │
 TestExecutionController ──► TestExecutionRunner.request()
                                 │  checks (see lifecycle), records NOT_EXECUTED decisions at once
                                 ▼
                          TestExecutionStore.enqueue()   (atomic: one active run per analysis)
                                 │
                          ExecutionWorkers (bounded pool, 1 worker by default)
                                 ▼
   export tree at the analysed head SHA ─► ExecutionPlanner ─► ExecutionSandbox (Docker, 7.1)
        ─► SurefireReportParser ─► ResultReconciler ─► ExecutionClassifier ─► TestExecutionStore.finish()
```

Repository code only ever runs inside the sandbox. The application never executes it or starts it as a child process
(the only child process it starts is the `docker` client, whose arguments are built by `DockerCommandBuilder`).

## Execution lifecycle

`request()` decides, in this order:

1. Unknown analysis → `404`. Analysis not completed → `409`.
2. A QUEUED/RUNNING run of this analysis exists → **that run is returned** (`202`, `existingRun: true`); no duplicate.
3. **Disabled** → a `NOT_EXECUTED / EXECUTION_DISABLED` run is stored, `200`. No engine (sandbox, planner) is built.
4. Phase 5 result missing or not complete → `409`. Phase 5 result for a different commit than the analysed head
   (`TEST_IMPACT_STALE`) → `409`.
5. Pull request whose head repository is **unknown** → `NOT_EXECUTED / HEAD_REPOSITORY_UNKNOWN`;
   head repository different from the base repository → `NOT_EXECUTED / FORK_PR_NOT_ALLOWED`. Both `200`.
   Push runs skip this check.
6. Nothing selected → `NOT_EXECUTED / NOTHING_SELECTED`, `200`.
7. No free capacity → `503`, nothing stored.
8. Otherwise a QUEUED run is stored and scheduled → `202`.

On a worker: QUEUED→RUNNING (skipped if the run was already ended), export the exact `headSha`, plan, run the sandbox,
parse, reconcile, classify, store results, and always delete the exported tree and give the capacity back.

Statuses: `NOT_EXECUTED`, `QUEUED`, `RUNNING`, `COMPLETED`, `BUILD_FAILED`, `TIMED_OUT`, `FAILED`, `INTERRUPTED`,
`SUPERSEDED`. `COMPLETED` means test reports were produced and read; failing tests still give `COMPLETED`. Tests count
as run only for a `COMPLETED` verdict; in every other status all selected tests are `NOT_RUN`. A passing result is never
reported unless tests really ran.

**Every run ends in a final status.** Any exception becomes `FAILED / INTERNAL_ERROR`; if storing the result fails, a
smaller `FAILED` record is stored; if even that fails, the next start-up marks the run `INTERRUPTED`. Until then that
analysis keeps reporting the run as active (and requests return it). History: each rerun adds a row and earlier runs
become `SUPERSEDED`; their results stay readable in the database (the API shows the latest run).

**The fork rule and the Phase 4 parser.** Phase 4 webhook events do not carry the head repository. Until the 7.4 parser
change, every *pull request* therefore counts as "unknown" and is recorded as `NOT_EXECUTED / HEAD_REPOSITORY_UNKNOWN`
even when the sandbox is enabled. Push-based analyses can execute. This is deliberate and fails closed.

## Database schema (`schema.sql`, appended; no existing table changed)

`test_execution_run`: id, analysis_id (FK), repository, pr_number, head_sha, status, reason, build_tool, include_optional,
selected_test_ids (newline separated), selected/executed/passed/failed/error/skipped/not_run counts, queued_at, started_at,
finished_at, duration_ms, log_tail, error_message.
`test_execution_result`: id, run_id (FK), test_id, outcome, duration_ms, failure_type, failure_message, failure_excerpt.
`enqueue` locks the parent `analysis_run` row (`SELECT … FOR UPDATE`) in one transaction, so concurrent requests cannot create
two active runs. `finish` only changes a QUEUED/RUNNING run, so a final status is never overwritten.

## REST API

| Method | Path | Access | Result |
|---|---|---|---|
| GET | `/api/analyses/{id}/test-execution` | ADMIN, or USER with a grant for the repository | latest run: status, reason, counts, selected tests, times; **no log, no error text** |
| GET | `…/test-execution/results?outcome=&page=&size=` | same | paged per-test outcomes and failure details (`size` 1–200, default 50; `outcome` PASSED/FAILED/ERROR/SKIPPED/NOT_RUN) |
| GET | `…/test-execution/log` | **ADMIN only** | redacted build-log tail and internal error text |
| POST | `…/test-execution[?includeOptional=true]` | **ADMIN only**, CSRF token required | `202` queued or existing run; `200` recorded `NOT_EXECUTED`; `404`; `409`; `503` busy |

Errors use the existing `{"error": "..."}` shape; authentication and authorisation errors come from the Phase 6 filter
chain unchanged. The Phase 6 URL rules already cover these paths.

## Security

* ADMIN-only `POST` and log; USER reads limited to granted repositories (`@analysisAccess.canRead`); CSRF on `POST`.
* Execution is **off by default** (`repoimpact.execution.enabled=false`). While off, no sandbox or Docker setting is built
  or validated and no Docker command can run.
* When enabled, the Docker settings are validated at start-up; an unsafe or incomplete configuration stops the application
  from starting.
* `Redactor` is applied to build logs, internal errors and failure texts before they are stored. It masks GitHub tokens,
  `Authorization`/`Bearer` values, `password=`/`token=`/`secret=`/`api_key=` style values, credentials inside URLs, private
  key blocks, AWS/Slack/JWT-shaped tokens and the exact GitHub token and webhook secret configured here. **It is best effort**:
  a secret in an unrecognised shape would not be caught, which is why no secret is ever given to the sandbox.
* The sandbox receives only the exported source files: no `.git`, no symlinks, no environment variables, no tokens.

## Configuration

| Property (environment variable) | Default | Meaning |
|---|---|---|
| `repoimpact.execution.enabled` (`REPOIMPACT_EXECUTION_ENABLED`) | `false` | master switch |
| `repoimpact.execution.max-concurrent` | `1` | runs executing at once |
| `repoimpact.execution.queue-capacity` | `5` | runs allowed to wait; beyond `max-concurrent + queue-capacity` → `503` |
| `repoimpact.execution.timeout-minutes` | `10` | container time limit |
| `repoimpact.execution.network-mode` (`…_NETWORK_MODE`) | `OFFLINE_CACHE` | or `INTERNAL_MIRROR` |
| `repoimpact.execution.image` (`…_IMAGE`) | `repoimpact/runner:1.0.0` | must be pinned (no `latest`) |
| `repoimpact.execution.cache-volume` (`…_CACHE_VOLUME`) | – | required for `OFFLINE_CACHE` |
| `repoimpact.execution.mirror-network` / `mirror-url` | – | required for `INTERNAL_MIRROR` |
| `repoimpact.execution.docker-binary`, `runtime` | `docker`, Docker default | e.g. `runsc` for gVisor |

## Failure handling

| Situation | Result |
|---|---|
| Docker missing / cannot start | `FAILED / SANDBOX_START_FAILED` |
| Build fails before any test | `BUILD_FAILED` (`DEPENDENCIES_UNAVAILABLE` if the log shows missing dependencies) |
| Timeout | `TIMED_OUT` |
| Build succeeded but produced no reports | `FAILED / NO_TESTS_EXECUTED` |
| Unreadable/oversized result | `FAILED` |
| Export, planner or store exception | `FAILED / INTERNAL_ERROR` |
| Application stops during a run | executor is interrupted → sandbox kills the container → `INTERRUPTED`; leftovers are found by label and removed at the next start-up |
| Crash while active | `INTERRUPTED` at the next start-up |

## Known limitations

* No Docker or GitHub behaviour is verified; see the table at the top.
* Nothing starts a run automatically; 7.4 wires it to the end of the Phase 5 analysis.
* Pull requests are not executed until 7.4 supplies the head repository (see above).
* Start-up cleanup removes **every** container labelled `repoimpact=1` on the Docker host; use one RepoImpact instance per host.
* The queue is in memory: queued runs are not resumed after a restart, they are marked `INTERRUPTED`.
* Only the latest run is exposed by the API; superseded runs remain in the database.

## Manual validation (after `mvn clean test` is green)

1. Start the application with defaults (execution disabled). `POST /api/analyses/{id}/test-execution` as ADMIN with a CSRF
   token → `200`, `status: NOT_EXECUTED`, reason `EXECUTION_DISABLED`. `GET` the same path → the same run. Confirm
   `docker ps -a` shows no new containers.
2. As a USER with a grant: `GET` status and results work, `GET …/log` and `POST` are `403`.
3. Only after the 7.1 manual Docker checks pass (`docs/phase-7-sandbox.md`) and the cache is warmed: set
   `REPOIMPACT_EXECUTION_ENABLED=true` on a **dedicated executor host or rootless Docker**, with the cache volume set, and
   request an execution for a *push*-based analysis of a small trusted Maven repository. Expect `QUEUED` → `RUNNING` →
   `COMPLETED`; inspect `…/log` as ADMIN.
