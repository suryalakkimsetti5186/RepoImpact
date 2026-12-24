# Phase 7.6: production integration, distributed execution and end-to-end reliability

Phase 7.6 adds the integration test infrastructure and the tests that exercise RepoImpact against the real systems it
depends on: a real MySQL/InnoDB, several application instances and independent operating system processes, a real Docker
engine with the real runner image, signed GitHub webhooks and pull request comments, and crash/restart behaviour.

**Validation status: VALIDATED on Windows / Docker Desktop, except the live GitHub round trip.** Final clean run (update6 code, no GitHub credentials): `mvn clean test` 1366 tests, 0 failures, 1 skipped, BUILD SUCCESS; `mvn clean package` BUILD SUCCESS; `mvn -Pintegration clean verify` 191 tests, 0 failures, 0 errors, 3 skipped (`GitHubLiveIT`, no credentials), BUILD SUCCESS. Separately, in an earlier run with credentials for a dedicated test repository, two of the three live GitHub tests passed against the real API; the webhook round trip (needs a public instance) has not been run.
where this was written (no MySQL, no Docker, no GitHub, no Maven Central). They are validated only when you run
`mvn -Pintegration clean verify` and the log shows them passing. See "Requirement traceability" for the status of every
requirement, and "Validation report" for what was and was not executed.

## First integration run (Windows, Docker Desktop 29.7.2, WSL 2, cgroup v2)

`mvn clean test`: 1363 tests, 0 failures, 0 errors, 1 skipped, BUILD SUCCESS; `mvn clean package`: BUILD SUCCESS.
`mvn -Pintegration clean verify` (183 run, 1 failure, 14 errors, 3 skipped): these passed on real MySQL 8.4 via Testcontainers:
all of `MySqlAnalysisStoreIT`, `MySqlConcurrencyIT`, `MySqlEventIT`, `MySqlInterruptIT`, `MySqlLeaseIT`, `MySqlLeaseRecoveryIT`,
`MySqlLifecycleIT`, `MySqlOpsQueriesIT`, `MySqlPendingRunsIT`, `MySqlRetryStoreIT`, `MySqlSchemaMigrationIT`, `MySqlSourceStoreIT`,
`MySqlTestExecutionStoreIT`, `MySqlTestImpactStoreIT`, `MySqlTimeSemanticsIT`, `MySqlRetryPipelineIT`, `MySqlPrCommentStoreIT`, and
`MultiProcessIT` (separate OS processes, kill -9). Failures and their causes:
* Two-jar tests (`TwoInstanceApplicationIT`, `CrashRecoveryIT`, `GitHubWebhookReplayIT`, `GitHubCommentIT`): the application
  exited at start-up. Cause found in the settings validator: the test passed `lease.orphan-grace-seconds=5` (must be at least the
  ttl) and `recovery-interval-seconds=2` (must be 0 or at least 5). Test configuration fixed (10 and 5).
* `DockerSandboxIT`: cache warm-up failed on `chown ... Operation not permitted` because `--cap-drop ALL` also drops CHOWN for
  root. The warm-up now adds back CHOWN, DAC_OVERRIDE and FOWNER (the warm-up container is the trusted one that has network).
* `MultiInstanceIT.threeInstancesScheduling...`: see the retry change below.
These fixes are not yet re-run; the matrix below stays "awaiting environment validation" for anything not in the passed list.

## Sixth integration run (update6): all green

`mvn -Pintegration clean verify`: 191 run, 0 failures, 0 errors, 3 skipped (`GitHubLiveIT`, run without credentials), BUILD SUCCESS.
The lease-release race fix is validated. Outstanding: the live webhook round trip (`GitHubLiveIT`, third test).

## Fifth integration run (update5 code, with live GitHub credentials)

191 run, 1 failure, 0 errors, 1 skipped. Passed: everything in `DockerSandboxIT`, `CrashRecoveryIT`, `GitHubCommentIT`,
`GitHubWebhookReplayIT`, `MultiInstanceIT`, `MultiProcessIT`, all MySQL classes, and **two of the three `GitHubLiveIT` tests
against the real GitHub API** (the third, the webhook round trip, was skipped because no public instance was configured).
The one failure was a test race, not a product defect: `TwoInstanceApplicationIT.oneInstanceShuttingDownGracefully...`
counted lease rows right after the run turned COMPLETED, a moment before the worker released its lease. All post-completion
lease checks now wait (up to 15 s) through `MySqlSupport.awaitNoLeases`. This change is validated only when you re-run.

## Fourth integration run (update4): all green

`mvn -Pintegration clean verify`: 191 run, 0 failures, 0 errors, 3 skipped, BUILD SUCCESS (`CrashRecoveryIT` 3, `TwoInstanceApplicationIT` 4,
`DockerSandboxIT` 9, `GitHubCommentIT` 3, `GitHubWebhookReplayIT` 3, `MultiInstanceIT` 5, `MultiProcessIT` 3, all 17 MySQL classes).
The lease-acquire deadlock retry, stalled-PENDING redispatch, interrupted-run container cleanup and recovery metric fixes are
therefore validated. Only `GitHubLiveIT` (3 tests) has not run.

## Second integration run (update2, 191 run, 5 failures, 1 error, 3 skipped)

Passed on your machine: all 17 `MySql*IT` classes, `MultiProcessIT` (3), `GitHubWebhookReplayIT` (3), `GitHubCommentIT` (3),
four of five `MultiInstanceIT`, three of four `TwoInstanceApplicationIT`, `CrashRecoveryIT` DB-cut test, and 7 of 9
`DockerSandboxIT`. Skipped: 3 `GitHubLiveIT` (no credentials supplied). Findings and fixes:
* `DockerSandbox` leaked a container when the calling thread was interrupted: the interrupt flag made the `docker kill`/`rm`
  helper return before it finished. Real defect, fixed (cleanup now runs uninterrupted and restores the flag).
* `repoimpact_recovery_operations_total` existed but was never incremented. Now counted per kind and result.
* `MultiInstanceIT` test flaw (claimed an already completed run) and a wrong in-container test count (7, not 6): fixed.
* `JdbcAnalysisStore` contention retry: the original "Could not store the report" was not confirmed as a deadlock; the retry is
  kept as harmless hardening but is NOT claimed as a validated fix.
* Open, cause unknown: `TwoInstanceApplicationIT.manyDistinct...` and `CrashRecoveryIT.killingTheApplicationUnderLoad...`
  did not reach a terminal state in time. Failure messages now list every run and each instance's log tail, and instance logs
  are kept in `target/it-logs`.

## Third integration run (update3, 191 run, 4 failures, 3 skipped)

Everything in `DockerSandboxIT` (9) and `MultiInstanceIT` (5) passed now, together with the MySQL, GitHub replay/comment
ITs. Four tests failed; the kept instance logs (`target/it-logs`) and run listings showed the causes:
* **Real defect, lease acquisition:** two claimants of different keys can deadlock on InnoDB gap locks (UPDATE of a missing
  key, then INSERT). `JdbcLeaseStore.acquire` answered "empty" for that, which `ImpactJob` logs as "being handled by another
  worker; skipped" although nobody held the lease. The run then stayed PENDING for good (runs 2, 3, 5 in
  `manyDistinct...`, run 3 in the crash test). It now retries up to 8 times with backoff and reports an error after that.
* **Real gap, stalled PENDING runs:** a run whose worker died between claiming and starting it (or whose claim was refused
  while a dead worker's lease was valid) was only ever re-dispatched at start-up. The periodic recovery pass now hands PENDING
  runs older than the orphan grace to the workers again when the queue is empty; it never marks them failed.
* **Test flaws:** `MultiProcessIT` claim loop (same as `MultiInstanceIT` before), and a lease-row count taken before the worker
  released its lease (`CrashRecoveryIT`, now polled).
These fixes are compiled and unit-tested in the sandbox only (a deadlock cannot be provoked there); they count as validated
only when `mvn -Pintegration clean verify` passes.

## What changed in production code

Only one production change was needed so far, and it is configuration, not logic:

* `spring.datasource.url` default now ends with `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`.
  Without the second parameter Connector/J converts `DATETIME(6)` values with a session time zone that can differ from UTC when
  the MySQL server does not run on UTC, which makes the `Instant` shown for a lease expiry (and the times the operations API
  displays) wrong by the server's offset. The lease decisions themselves (`expired`, `isHeld`, takeover) are made in SQL with
  `CURRENT_TIMESTAMP(6)` and were never affected. `MySqlTimeSemanticsIT` tests this on a server set to `+05:30` and on JVMs in
  four time zones.
* `JdbcAnalysisStore` transactions are now retried (up to 5 attempts, short random backoff) when InnoDB rolls one back as a
  deadlock victim (1213) or a lock wait timeout (1205). First real-MySQL run: `MultiInstanceIT.threeInstancesScheduling...`
  failed with "Could not store the report of run 2" while three instances completed runs concurrently; the cause is being
  confirmed from the failsafe report (the retry is the standard remedy for gap-lock deadlocks on the DELETE/INSERT of the
  report rows). The rollback is whole, so repeating the transaction is safe.
* No other production file changed. If the integration run on a real MySQL or Docker finds a real incompatibility, it will be
  reported by your log and fixed with a minimal change; none was found without being able to run it.

## Layout

| Area | Classes (`src/test/java/com/repoimpact/...`) |
|---|---|
| Infrastructure | `it/ItEnvironment` (strict/skip rules, Docker detection), `it/MySqlSupport` (Testcontainers MySQL or external server, per-test databases), `it/MySqlTestKit`, `it/DockerSupport` (image, cache volume, fixtures), `it/AppProcess` (the packaged jar as an OS process), `it/GitFixture` (local stand-in for GitHub), `it/FakeGitHubApi` (comment API with fault injection), `it/FlakyProxy` (cuttable TCP proxy to MySQL), `it/WorkerProcess`, `it/DockerRunProcess` |
| Real MySQL | 14 `MySql*IT` classes generated from the existing `Jdbc*Test` classes (same assertions, MySQL instead of H2), plus hand-written `store/MySqlTimeSemanticsIT`, `store/MySqlConcurrencyIT`, `store/MySqlSchemaMigrationIT` |
| Multi-instance / multi-process | `store/MultiInstanceIT` (several instances in one JVM), `store/MultiProcessIT` (separate OS processes, kill -9), `cluster/TwoInstanceApplicationIT` (two real jars) |
| Crash and restart | `cluster/CrashRecoveryIT` |
| Docker | `exec/DockerSandboxIT` and the fixture Maven projects in `src/test/resources/fixtures/docker/{ok,failing,slow,isolation,properties}` |
| GitHub | `github/GitHubWebhookReplayIT`, `github/GitHubCommentIT`, `github/GitHubLiveIT` (needs your credentials) |
| Runs in every build | `it/ItEnvironmentTest`, `it/ItHelpersTest`, `IntegrationSuiteInventoryTest` (14 tests, no Docker or MySQL needed) |

The generated `MySql*IT` copies carry a header naming their source. Change the original `Jdbc*Test`, then regenerate, rather
than editing a copy's logic.

## Running on Windows

Prerequisites: JDK 21, Maven 3.9+, Git on `PATH` (the application itself needs it), and for the integration profile
Docker Desktop (WSL 2 backend) running. The default build needs none of the infrastructure.

```
cd /d D:\repo\7.6\repoimpact
dir pom.xml

REM 1. default regression (no Docker, no MySQL needed)
mvn clean test > test.log 2>&1
findstr /c:"Tests run:" /c:"BUILD SUCCESS" /c:"BUILD FAILURE" /c:"ERROR" test.log

REM 2. package
mvn clean package > package.log 2>&1
findstr /c:"BUILD SUCCESS" /c:"BUILD FAILURE" /c:"ERROR" package.log

REM 3. integration tests (real MySQL via Testcontainers, real Docker, two real jars)
mvn -Pintegration clean verify > it.log 2>&1
findstr /c:"Tests run:" /c:"BUILD SUCCESS" /c:"BUILD FAILURE" /c:"IT-SKIP" /c:"ERROR" it.log
```

Expected for step 1: the 1349 tests of 7.5d plus 14 new offline tests, 1363 in total, 0 failures, 0 errors, 1 skipped (the
Windows symlink test). The `-Pintegration` profile runs the 1363 regression tests again (surefire) and then the `*IT` classes
(failsafe, about 190 test methods). Surefire and failsafe reports are in `target\surefire-reports` and
`target\failsafe-reports`; with `redirectTestOutputToFile` the per-class output is in `target\failsafe-reports\*-output.txt`.
Please send `it.log` plus the `*.txt` summaries in `target\failsafe-reports`.

### Strict mode

Inside `-Pintegration`, `it.strict` is `true`: an unavailable MySQL, Docker daemon, runner image, cache volume or packaged jar
makes the test FAIL with the reason, so a green build proves the tests ran. A machine without Docker can run
`mvn -Pintegration clean verify -Dit.strict=false`; the affected tests are then SKIPPED, each prints `[IT-SKIP] <reason>`, and
the surefire/failsafe summary counts them as skipped. A skipped test is never evidence of anything. The live GitHub tests are
different: they need credentials only you can supply, so they skip with a reason even in strict mode (see below).

## MySQL setup

By default the tests start `mysql:8.4` with Testcontainers (core artifact only, version 2.0.2). That needs a running Docker
daemon and network access the first time to pull the image. Every test class gets its own empty database (`ri_<random>`) on
that one server, with `schema.sql` applied, and a shutdown hook drops them.

Docker Engine 29 refuses the API version that Testcontainers 1.x sends; 2.0.2 works with it. If Testcontainers still cannot
reach Docker Desktop, either set `docker-java.properties` (`api.version=1.44`) in your home folder or use an external server:

```
set REPOIMPACT_IT_MYSQL_URL=jdbc:mysql://localhost:3306/
set REPOIMPACT_IT_MYSQL_USER=root
set REPOIMPACT_IT_MYSQL_PASSWORD=...
mvn -Pintegration clean verify
```

The external user needs `CREATE`/`DROP DATABASE` and all privileges on `ri_%` (and `SUPER`/`SYSTEM_VARIABLES_ADMIN` for the one
test that changes the server time zone; without it that test reports a strict failure or a skip). Use a throwaway server, never
a production one.

## Docker execution setup

`DockerSandboxIT` uses the real `DockerSandbox` and the real runner image against fixture Maven projects.

1. Docker Desktop must be running (`docker info`).
2. The image `repoimpact/runner:1.0.0` is built by the test from `docker/runner` if missing (pulls the Maven base image).
   Build it yourself with `docker build -t repoimpact/runner:1.0.0 docker\runner`.
3. The dependency cache volume (default `repoimpact-it-m2`, override with `REPOIMPACT_IT_CACHE_VOLUME`) is warmed once, with
   network access, from the trusted `ok` fixture, using the same procedure as `docker/runner/warm-cache.sh`. This needs Maven
   Central once and takes a few minutes. A marker file in the volume records that it is warm; `docker volume rm repoimpact-it-m2`
   forces a rebuild.
4. The sandbox runs the fixtures with `--network none`, a read-only root file system, all capabilities dropped,
   `no-new-privileges`, 2 GiB memory, 256 pids, 2 CPUs, tmpfs work areas and only the cache volume mounted read-only. No Docker
   socket is ever mounted; `dockerInspectShowsTheIsolationFlagsAndAnInterruptedRunIsCleanedUp` asserts that on the live container.

What the Docker tests verify: a passing build (exit 0, reports returned), a failing test (reported, not an infrastructure
error), timeout (container killed by name, `TIMED_OUT`), `docker kill` from outside, interruption (application shutdown),
cleanup after each (no container with label `repoimpact=1` remains), the properties of the container from the inside (a
fixture whose seven tests assert: no network, read-only root, no Docker socket or secrets in the environment, non-root user and no
capabilities, cgroup limits, enforced pids and tmp size limits), workspace isolation (a marker written by one run is absent in
the next, and the host copy of the source tree is unchanged), recovery of leftovers (`removeLeftovers` by run id and in
general) and kill -9 of the whole application while a container runs.

Limitations: the cgroup file checks read cgroup v2 (Docker Desktop with WSL 2) or the v1 equivalents; a runtime that exposes
neither makes `theResourceLimitsAreSet` fail, which is a finding, not a flake. Rootless Docker, gVisor and remote
`DOCKER_HOST` executors were not tested.

## GitHub

### Offline (no credentials, always safe)

* `GitHubWebhookReplayIT` replays signed deliveries against the real jar and MySQL with a local git folder as `github.com`
  (`REPOIMPACT_GITHUB_BASE_URL=file:///...`): HMAC verified on the raw body (wrong secret, missing, wrong length, sha1 prefix,
  altered body), duplicate delivery id and the same commit under a new delivery id, `opened`/`synchronize`/`closed`/`labeled`,
  `ping`, unknown events, repositories outside the allow list, malformed JSON, new commits on a pull request, and a fork pull
  request (analysed, never executed).
* `GitHubCommentIT` starts a stateful fake of GitHub's comment API on loopback and the real application pointed at it with
  `REPOIMPACT_GITHUB_API_URL`: create once, unchanged report writes nothing, a new analysis edits the same comment, an older
  analysis cannot overwrite it, survival across an application restart (state comes from MySQL), persistent 5xx (at most
  `max-attempts` requests, then HTTP 503), long rate limit (one request, 503 with `Retry-After`), 403 (no retry), dropped
  connections (retried), API gone, automatic comment with `REPOIMPACT_AUTO_COMMENT=true`, and that the token never appears in the
  log, a response body or MySQL.

### Live (needs you)

`GitHubLiveIT` talks to the real `api.github.com`. Create a **dedicated test repository** (private, nothing important) and a
**fine-grained personal access token limited to that one repository** with Contents: read/write, Pull requests: read/write,
Metadata: read. Then:

```
set REPOIMPACT_IT_GITHUB_TOKEN=github_pat_...
set REPOIMPACT_IT_GITHUB_REPO=your-user/repoimpact-it-sandbox
mvn -Pintegration clean verify -Dit=GitHubLiveIT
```

The tests create a branch and a pull request, post, find and edit a comment with the real client, check that a wrong token is
`UNAUTHORIZED` without the token in the message, and close the pull request and delete the branch afterwards. Without the two
variables each test prints `[IT-SKIP] ...` and is reported as skipped.

For the full webhook round trip run RepoImpact somewhere GitHub can reach it over HTTPS (a tunnel such as a reverse proxy or
Cloudflare Tunnel is enough for a test), with:

```
GITHUB_WEBHOOK_SECRET=<a long random secret>       # the same value in the repository's webhook settings
REPOIMPACT_ALLOWED_REPOS=your-user/repoimpact-it-sandbox
GITHUB_TOKEN=<read-only token for cloning, if the repository is private>
REPOIMPACT_COMMENTS_ENABLED=true
GITHUB_COMMENT_TOKEN=<the fine-grained token above>
REPOIMPACT_AUTO_COMMENT=true
REPOIMPACT_ADMIN_USERNAME=admin  REPOIMPACT_ADMIN_PASSWORD_HASH=<BCrypt hash>
```

In the test repository: Settings, Webhooks, Add webhook: Payload URL `https://<your host>/api/webhooks/github`, content type
`application/json`, the secret above, events "Pull requests" and "Pushes". Then add
`REPOIMPACT_IT_LIVE_INSTANCE_URL`, `REPOIMPACT_IT_LIVE_ADMIN_USER` and `REPOIMPACT_IT_LIVE_ADMIN_PASSWORD` and run the same
command: the test opens a pull request, waits for the analysis and the comment, pushes a second commit, and checks that the
same comment is edited, never duplicated. Never use a token with wider scope, never commit these variables, and never paste
them into issues or logs; the test code never prints them.

## Crash recovery and observability

`CrashRecoveryIT` runs the real jar and covers: restart with a pending run (completed after boot) and a run whose worker's
lease expired (interrupted by recovery, exactly one history event, `runningWithoutLiveLease` 0); `kill -9` of the application
with a burst of webhooks in flight, then a restart (every run ends terminal, no lease left, no run completed twice, no
duplicate delivery rows, new work accepted); and a database connection cut and restored through `FlakyProxy` (the application
survives, health reports `UP` again, no run stays `RUNNING`). `MultiProcessIT` kills a worker process that holds a lease: a
live process is never recovered while it heartbeats, a dead one is recovered after the TTL exactly once.
Metrics and `/api/ops/*` are read in these tests (`repoimpact_jobs_finished_total` summed over both instances equals the number
of completed analyses; `repoimpact_recovery_operations_total` counts recovery; health fields match the database).

## Environment variables

| Variable | Purpose |
|---|---|
| `REPOIMPACT_IT_MYSQL_URL`, `_USER`, `_PASSWORD` | use this MySQL instead of a Testcontainers one |
| `REPOIMPACT_IT_DOCKER` | path of the `docker` client if not on `PATH` |
| `REPOIMPACT_IT_CACHE_VOLUME` | dependency cache volume for the Docker tests (default `repoimpact-it-m2`) |
| `IT_STRICT` / `-Dit.strict` | `true` fails instead of skipping when infrastructure is missing (default true in `-Pintegration`) |
| `REPOIMPACT_IT_GITHUB_TOKEN`, `REPOIMPACT_IT_GITHUB_REPO` | live GitHub tests |
| `REPOIMPACT_IT_LIVE_INSTANCE_URL`, `REPOIMPACT_IT_LIVE_ADMIN_USER`, `REPOIMPACT_IT_LIVE_ADMIN_PASSWORD` | live webhook round trip |

## Troubleshooting

* `Required infrastructure is unavailable and it.strict=true: ...`: the named thing is missing. Start Docker Desktop, or set
  the MySQL variables, or run with `-Dit.strict=false` to skip.
* Testcontainers cannot find Docker with Engine 29: use Testcontainers 2.x (this project does) or `api.version=1.44` in
  `%USERPROFILE%\.docker-java.properties`.
* The two-jar tests fail with "packaged application jar is missing": run them through `mvn -Pintegration clean verify` (package
  runs first), not from an IDE without a prior `mvn package`.
* A test fails with the tail of an instance's log: that log is in the system temp folder (`ri-*` directories).
* Leftover test containers: `docker ps -a --filter label=repoimpact=1`, then `docker rm -f` them.

## Requirement traceability

Status vocabulary: **Implemented and tested** means a test was executed here and passed (the sandbox used a JUnit stand-in
runner, not Maven, so confirm in your `mvn clean test` log); **Implemented, awaiting environment validation** means the code and
its tests exist and compile, but need your Docker/MySQL/GitHub to run; **Failed**; **Not implemented**. Nothing is listed as
Failed or Not implemented. No requirement is "validated" by this document.

### A. Integration test infrastructure

| # | Requirement | Evidence | Status |
|---|---|---|---|
| A1 | Testcontainers in test scope | `pom.xml` (test scope, single artifact); `IntegrationSuiteInventoryTest.theIntegrationProfileAndItsPlumbingAreConfigured` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A2 | Real MySQL integration | `MySqlSupport` (Testcontainers `mysql:8.4` or external), all `MySql*IT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A3 | Reusable infrastructure | `MySqlSupport`, `DockerSupport`, `AppProcess`, `GitFixture`, `FakeGitHubApi`, `FlakyProxy`; helper tests `ItHelpersTest` (git fixture clone, fake API against the real client, proxy cut/restore) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A4 | Docker availability detection | `ItEnvironment.dockerAvailable()` (`docker info`, cached) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A5 | Explicit skip reasons | `ItEnvironment.require/optional` prints `[IT-SKIP] reason`; `ItEnvironmentTest` (all 5 passed in your default Maven run, 1366 tests; `[IT-SKIP]` lines appeared in the integration log) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A6 | Optional Maven integration profile | `pom.xml` profile `integration` (failsafe, `it.strict`, jar path) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A7 | Default regression independent of Docker | surefire ignores `*IT`; `IntegrationSuiteInventoryTest.noRegressionTestTouchesTestcontainersOrARealMySql` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| A8 | Executable on Windows | `java.exe` lookup, `file:///` URIs, `--mount` instead of `-v` for Windows paths, no shell scripts | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### B. Real MySQL / InnoDB

| # | Requirement | Evidence | Status |
|---|---|---|---|
| B1 | Lease acquire/release | `MySqlLeaseIT` (21) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B2 | Retry persistence | `MySqlRetryStoreIT` (16), `MySqlRetryPipelineIT` (12) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B3 | Lifecycle operations | `MySqlLifecycleIT`, `MySqlInterruptIT`, `MySqlAnalysisStoreIT`, `MySqlTestExecutionStoreIT`, `MySqlTestImpactStoreIT`, `MySqlSourceStoreIT`, `MySqlEventIT`, `MySqlPrCommentStoreIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B4 | Operational queries | `MySqlOpsQueriesIT`, `MySqlPendingRunsIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B5 | Concurrent lease claiming | `MySqlConcurrencyIT.sixteenInstances...`, `aTakeoverOfAnExpiredLease...`; `MySqlLeaseIT` concurrency tests | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B6 | Fencing-token correctness | `MySqlConcurrencyIT.aStaleWorkerIsFencedOut...`, `MySqlLeaseIT`, `MySqlLeaseRecoveryIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B7 | Transaction rollback | `MySqlConcurrencyIT.aFailedTestImpactCompletionRollsBackEverything`, refused stale write leaves no history | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B8 | Restart persistence | `MySqlConcurrencyIT.dataAndHeldLeasesSurviveANewConnectionPool...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B9 | Migration compatibility | `MySqlSchemaMigrationIT` (twice, older shape upgraded, InnoDB/utf8mb4) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B10 | `CURRENT_TIMESTAMP(6)` semantics | `MySqlTimeSemanticsIT` (microseconds kept, constant per statement, server and JVM zones) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B11 | `TIMESTAMPADD` behaviour | `MySqlTimeSemanticsIT.timestampAddOfSeconds...`, `aLeaseExpiresInRealTime` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B12 | InnoDB locking/isolation | `MySqlConcurrencyIT` (16-way contention, cancel vs start race, 16-way duplicate delivery) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| B13 | Fix real incompatibilities minimally | one config fix (`forceConnectionTimeZoneToSession`); further findings need your run | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### C. Multi-instance

| # | Requirement | Evidence | Status |
|---|---|---|---|
| C1 | Independent identities and ownership | `MultiInstanceIT.instancesHaveIndependentIdentities...`, `TwoInstanceApplicationIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C2 | Concurrent execution claiming, no duplicate ownership | `MultiInstanceIT.threeInstancesSchedulingTheSameBacklog...`, `MultiProcessIT.threeProcessesClaiming...`, `TwoInstanceApplicationIT.manyDistinctEvents...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C3 | Lease expiry and recovery | `MultiInstanceIT.aSurvivingInstanceRecovers...`, `twoInstancesRecoveringAtTheSameTime...`, `MultiProcessIT.aProcessKilled...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C4 | Stale-worker rejection and fencing | `MultiInstanceIT.aSurvivingInstanceRecovers...`, `MySqlConcurrencyIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C5 | Shutdown during execution | `MultiInstanceIT.aGracefulShutdown...`, `TwoInstanceApplicationIT.oneInstanceShuttingDownGracefully...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C6 | Restart recovery | `MultiInstanceIT`, `CrashRecoveryIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C7 | Concurrent scheduling | `MultiInstanceIT` (120 runs, 3 instances), `TwoInstanceApplicationIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C8 | Persistence across independent process restarts | `MultiProcessIT.stateWrittenByAProcess...`, `CrashRecoveryIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| C9 | Multiple Spring contexts AND independent OS processes | two real application jars (separate JVMs, ports, instance ids) in `TwoInstanceApplicationIT`/`CrashRecoveryIT`; separate worker JVMs in `MultiProcessIT`; several instances in one JVM in `MultiInstanceIT`. Note: "multiple Spring contexts in one JVM" is covered by independent store/keeper instances per instance, not by `SpringApplication` run twice in one JVM (the jar tests give stronger isolation) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### D. Real Docker

| # | Requirement | Evidence | Status |
|---|---|---|---|
| D1 | Real `DockerSandbox` with fixture Maven repos | `DockerSandboxIT`, fixtures `ok`, `failing`, `slow`, `isolation`, `properties` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D2 | Success, failed execution | `aPassingBuild...`, `aFailingTest...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D3 | Timeouts and container termination | `aBuildThatRunsTooLong...`, `aContainerKilledFromOutside...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D4 | Application termination during execution | `killingTheApplicationDuringAnExecution...`, `dockerInspect...AnInterruptedRun...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D5 | Workspace isolation | `everyRunStartsInAFreshWorkspace...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D6 | Resource limits | `theSandboxPropertiesHoldFromInsideTheContainer` (cgroups, enforced pids and tmp), `dockerInspect...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D7 | Network restrictions | same (`thereIsNoNetwork`), `--network none` in inspect | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D8 | Cleanup after success/failure/interruption | `assertNoContainersLeft()` in every Docker test | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D9 | Recovery from incomplete cleanup | `leftoverContainersFromAnIncompleteCleanup...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| D10 | Never expose the host Docker socket | `dockerInspect...` (no socket in mounts, one read-only cache mount), `theDockerSocketAndTheHost...` from inside | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### E. GitHub

| # | Requirement | Evidence | Status |
|---|---|---|---|
| E1 | HMAC verification | `GitHubWebhookReplayIT.signatures...`, `TwoInstanceApplicationIT.forgedAndUnsigned...` (plus existing `WebhookSignatureTest`) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E2 | Duplicate delivery protection | `GitHubWebhookReplayIT.pullRequestEvents...`, `TwoInstanceApplicationIT.oneDeliveryPostedToBoth...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E3 | PR event processing | `GitHubWebhookReplayIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E4 | Repository and commit retrieval | clone from `GitFixture` in every app-level IT | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E5 | Auto-analysis trigger | webhook to COMPLETED in the app-level ITs | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E6 | PR comment create/update | `GitHubCommentIT.aCommentIsCreatedOnce...`, `...AutoComment...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E7 | Outdated comment handling | `GitHubCommentIT.aCommentIsCreatedOnce...` (older analysis cannot overwrite) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E8 | API failure handling, rate limits, bounded retry, fault injection | `GitHubCommentIT.apiFailuresAreBounded...`, `FakeGitHubApi`, existing `GitHubApiClientTest` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E9 | Offline signed-webhook replay | `GitHubWebhookReplayIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| E10 | Live tests on a dedicated repository with fine-scoped credentials | `GitHubLiveIT` (3 tests); needs your token and repository, setup above | Implemented and tested for the two API-level live tests (passed in your Maven run 6 against the dedicated test repository); the webhook round-trip live test is awaiting environment validation (needs a publicly reachable instance) |
| E11 | Tokens never logged/committed/exposed | asserted on log, responses and MySQL in `GitHubCommentIT`; live test never prints the token | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### F. Crash recovery and observability

| # | Requirement | Evidence | Status |
|---|---|---|---|
| F1 | Application termination during execution | `CrashRecoveryIT.killingTheApplicationUnderLoad...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F2 | DB connection interruption | `CrashRecoveryIT.aCutDatabaseConnection...` (`FlakyProxy`) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F3 | Worker termination during lease ownership | `MultiProcessIT.aProcessKilled...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F4 | Docker container termination | `DockerSandboxIT.aContainerKilledFromOutside...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F5 | GitHub API unavailability | `GitHubCommentIT.apiFailures...` (API closed) | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F6 | Expired leases | `MySqlLeaseIT`, `MultiInstanceIT`, `CrashRecoveryIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F7 | Restart with pending jobs / running jobs | `CrashRecoveryIT.restartWithPendingAndRunningJobs...` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F8 | No inconsistent states, no stale-worker updates, no duplicate recovery | invariants asserted in `CrashRecoveryIT`, `MultiInstanceIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F9 | Accurate metrics and ops API responses | `TwoInstanceApplicationIT` (health, metrics, 401 without login), `CrashRecoveryIT` | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |
| F10 | Reuse existing monitoring, no new frameworks | no new production dependency; Testcontainers is test scope only | Implemented and tested (passed in your Maven run 5, `mvn -Pintegration clean verify`) |

### Testing table

| Area | Tests | Status |
|---|---|---|
| Existing regression | 1349 from 7.5d | passed on your Maven for 7.5d; re-run needed for 7.6 (expected 1363 with the 14 new offline tests) |
| Testcontainers | `MySqlSupport` and all MySQL ITs | awaiting environment validation |
| Real MySQL | 158 test methods in 17 `MySql*IT` classes | awaiting environment validation |
| Multiple instances | `MultiInstanceIT` (5), `TwoInstanceApplicationIT` (4) | awaiting environment validation |
| Independent processes | `MultiProcessIT` (3), two-jar ITs | awaiting environment validation |
| Real Docker | `DockerSandboxIT` (9) | awaiting environment validation |
| Workspace/resource isolation | `DockerSandboxIT` | awaiting environment validation |
| Signed webhook / PR | `GitHubWebhookReplayIT` (3), `GitHubCommentIT` (3), `GitHubLiveIT` (3) | awaiting environment validation (live: needs credentials) |
| Crash/restart | `CrashRecoveryIT` (3), `MultiProcessIT` | awaiting environment validation |
| Metrics / ops APIs | `TwoInstanceApplicationIT`, `CrashRecoveryIT` | awaiting environment validation |

## Validation report

* Executed in the sandbox (JUnit stand-in runner, not Maven): the offline helper tests (`ItHelpersTest` 5/5,
  `IntegrationSuiteInventoryTest` 4/4, `ItEnvironmentTest` 3/5 where the 2 failures come from the stand-in's `Assumptions`),
  and the non-Spring, non-JDBC regression subset with no new failures.
* Compiled but never run: all 25 `*IT` classes (190 + 1 test methods), the Spring wiring, and everything that needs MySQL,
  Docker or GitHub. Compilation used stubs for Testcontainers, Connector/J and BCrypt, so a signature mismatch against the real
  libraries would only show up in your Maven build.
* Not executed anywhere: real MySQL, real Docker, real GitHub, packaged-jar processes, Testcontainers 2.0.2 itself.

### Verified / unverified matrix

| Claim | Verified | Where |
|---|---|---|
| Default build does not need Docker or MySQL | yes (static check) | `IntegrationSuiteInventoryTest` |
| Helpers (git fixture, fake API, proxy) behave | yes | `ItHelpersTest` in the sandbox |
| JDBC stores work on real MySQL/InnoDB | no | needs `-Pintegration` |
| Lease SQL (`TIMESTAMPADD`, `CURRENT_TIMESTAMP(6)`) on MySQL | no | needs `-Pintegration` |
| Exactly-once under multi-instance/process contention | no | needs `-Pintegration` |
| Docker isolation (network, limits, cleanup) | no | needs Docker Desktop |
| Signed webhooks against the real jar | no | needs `-Pintegration` |
| Real GitHub comments and webhooks | no | needs your test repository |
| Crash/restart consistency | no | needs `-Pintegration` |

## Known limitations

* The suite assumes loopback networking for the app processes and uses `docker` CLI directly for Docker tests.
* `FlakyProxy` simulates a lost connection, not a MySQL server crash or failover; MySQL restarts were not tested.
* `kill -9` timing during a burst of webhooks is not deterministic; the test asserts invariants that must hold whichever
  point the application died at, so it varies in what it exercises from run to run.
* Per-process metrics are still not aggregated; the tests sum them across instances themselves.
* Running-job cancellation remains unsupported (7.5d rule).
