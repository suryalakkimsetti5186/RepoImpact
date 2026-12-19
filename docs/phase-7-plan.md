# Phase 7 – Technical plan (for approval, nothing implemented yet)

Scope: run the tests Phase 5 selected, against the exact PR head commit, in an isolated environment, and publish a structured
report as a (single, updated) comment on the GitHub PR. This document is the plan the spec asks for before any coding.

## 1. What exists today (inspected)

| Area | Where | What Phase 7 reuses |
|---|---|---|
| Webhook flow | `GitHubWebhookController` → `WebhookService` (HMAC over raw bytes, unique `delivery_id`) → bounded executor → `ImpactJob` | unchanged; Phase 7 adds no webhook logic |
| Commit handling | `RepositoryManager.prepare` (bare mirror, merge base, `refs/pull/N/head`), `Git.exportTree(repo, sha, dir)` | the same exact-SHA export used by Phase 5; the sandbox receives that tree only |
| Test selection | `TestImpactRunner` → `TestImpactStore` (`test_impact_results`: SELECTED / OPTIONAL / UNMAPPED per test, HIGH/MEDIUM/LOW) | selection input; `TestSelector` modes |
| Hook pattern | `ImpactJob.AfterAnalysis`, `TestImpactRunner` in-flight set | same pattern for "after test impact" |
| Persistence | `AnalysisStore` / `TestImpactStore` interfaces, `InMemory*` + `Jdbc*`, `schema.sql` (`CREATE TABLE IF NOT EXISTS`, FKs to `analysis_run`) | same layering and contract tests |
| Security | `SecurityConfig` (Basic, ADMIN/USER, default deny, CSRF except webhook), `AnalysisAccess` (`@PreAuthorize("@analysisAccess.canRead(#id)")`), `ApiExceptionHandler` | every new endpoint follows these rules unchanged |
| GitHub token | `GITHUB_TOKEN` is used only by `RepositoryManager` for read-only git fetches | needs write permission for comments (see decision D5) |

Not present: any GitHub REST client, any process execution of repository code, any Docker use. The sandbox I develop in has the
`docker` CLI but **no running daemon**, so I cannot run or validate the container backend here; see section 9.

## 2. Threat model for running PR tests

A PR can contain anything. A test run executes the PR's test code **and its build** (Maven plugins, `pom.xml` extensions, annotation
processors, static initialisers), so "just run the selected tests" is arbitrary code execution. Threats to design against:

1. Host takeover (container escape, mounted socket/paths, privileged mode).
2. Secret theft: `GITHUB_TOKEN`, DB credentials, webhook secret, account hashes, anything in the app's environment or files.
3. Network abuse: reaching internal services or cloud metadata (169.254.169.254), scanning, sending the private source out.
4. Resource exhaustion: CPU, memory, disk, processes (fork bomb), output flooding, runs that never end.
5. Result forgery: test code writing fake "all passed" reports.
6. Cross-run interference: one PR's code reading or changing another run's files or results; leftovers between runs.
7. Wrong-commit execution (tests run against something other than the analysed SHA).
8. Injection through output: test names or failure messages containing Markdown/HTML/tokens that end up in a PR comment or log.

## 3. Isolation design (must be agreed before implementation)

**Principle: repository code never runs in the RepoImpact process or as a child process of it. Only through an `ExecutionSandbox`
interface whose only enabled implementation is a container.** There is no "run locally" backend in production code. With no
backend configured (the default), execution is disabled and the PR comment says so.

### 3.1 Sandbox = one fresh container per run

Created with `docker create`, started, then removed. Flags (asserted exactly by a unit test on the command builder):

| Control | Setting |
|---|---|
| User | non-root uid/gid (10001), image has no sudo/setuid tools |
| Filesystem | `--read-only` root; writable only: `/work` (the tree) and `/tmp` (tmpfs with size limit); `/home/runner/.m2` as a tmpfs or a volume per run, never shared |
| Capabilities | `--cap-drop ALL`, `--security-opt no-new-privileges`, default seccomp profile, never `--privileged` |
| Mounts | **none from the host.** The exported tree goes in with `docker cp` and reports come out with `docker cp`. No bind mounts, no Docker socket, no host paths |
| Network | see 3.2 |
| CPU / memory | `--cpus` (default 2), `--memory` and `--memory-swap` equal (default 2g) |
| Processes / files | `--pids-limit` (default 256), `--ulimit nofile`, `--ulimit fsize`, tmpfs size caps |
| Time | hard wall-clock timeout (default 10 min): `docker kill` + `docker rm -f`, status TIMED_OUT |
| Output | stdout/stderr captured with a hard byte cap (default 1 MB), then truncated and flagged |
| Identity | unique name `ri-<runId>-<random>` plus label `repoimpact=1`; a startup reaper removes labelled leftovers |
| Environment | explicit minimal env only; nothing inherited from the host. **No GitHub token ever enters the container** (the host clones and exports; the tree has no `.git`) |
| Runtime | configurable `--runtime` (e.g. gVisor `runsc`) for stronger isolation where available |
| Image | pinned, prebuilt (JDK 21 + Maven), built from a Dockerfile in the repo, no `latest` |

### 3.2 Network (the hard part)

Maven needs dependencies, and resolving them also runs plugin code, so internet access from the container is itself an exfiltration
path. Options, in order of preference:

- **A (recommended):** container on an `--internal` Docker network that can reach only a Maven mirror/cache (Nexus, Artifactory or a
  caching proxy container); `settings.xml` forces the mirror for `*`. No route to the internet, the host, or internal services.
- **B:** `--network none` plus a pre-warmed read-only dependency cache. Safest, but runs fail ("dependencies unavailable offline")
  for any repository whose dependencies are not cached.
- **C (not recommended):** open egress with filtering. I would not ship this.

### 3.3 Where the Docker daemon lives

Access to a Docker socket is root on that machine. So: the RepoImpact process must not run on a host whose daemon it can fully
control unless that is a dedicated, disposable executor. Recommended: a **dedicated executor host/VM** (or rootless Docker/Podman),
reached through `DOCKER_HOST` (TLS or ssh). Local development on Docker Desktop is fine. This is an infrastructure requirement you
must provide; the code cannot create it.

### 3.4 Trust policy for who may trigger execution

Code from a fork PR is the least trusted. Default policy: **execute only when the PR head repository equals the base repository**
(same-repo branches). Fork PRs are analysed and commented ("tests not executed: fork pull request"), not executed, unless a flag
allows it. This needs the head repository name in the parsed webhook event (small extension of `WebhookPayloadParser`).

### 3.5 Results are untrusted data

Test code could write a fake `surefire-reports`. So: results are parsed with a hardened XML parser (no DTD/entities, size and count
limits); the exit code and the **set of executed tests are compared with the selected set**; every selected test ends as PASSED,
FAILED, ERROR, SKIPPED or NOT_RUN (never silently dropped). The report states plainly that "passed" means "the sandboxed run
reported pass", which is not independent verification.

### 3.6 Exact commit

The tree is exported with `Git.exportTree(mirror, run.headSha, dir)` using the SHA stored on the analysis run (as Phase 5 does), a
marker file with that SHA is added, and the execution row stores it. The runner refuses to start if the run's SHA is missing or
the stored selection was computed for a different SHA. Moving branches cannot change what runs.

## 4. Execution flow

```
PR webhook (unchanged) → Phase 4 analysis → Phase 5 test impact (COMPLETED)
   → [new] TestExecutionRunner (only for PR runs, only if execution enabled and policy allows)
        1 plan: selected tests (SELECTED; OPTIONAL too if configured) → Maven command
        2 export exact head tree → sandbox (docker create/cp/start, limits, timeout)
        3 copy out surefire reports → parse → per-test outcomes → persist
        4 [new] PullRequestCommentService: build Markdown → create or update the one RepoImpact comment
```

- **Build tools:** proposed scope is **Maven only** (detect `pom.xml`). Command: `mvn -B -ntp test -Dtest='A#m1+m2,B#m3'
  -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false`, with `-pl <module> -am` derived from the test files' module in a
  multi-module build. Gradle and other builds get status `NOT_EXECUTED` with the reason (no silent success).
- **Run statuses (separate from test outcomes):** `NOT_EXECUTED` (reason: disabled / fork policy / unsupported build / nothing
  selected), `QUEUED`, `RUNNING`, `COMPLETED` (execution ran; tests may still have failed), `BUILD_FAILED` (compile or build error:
  not a test failure), `TIMED_OUT`, `FAILED` (infrastructure error), `INTERRUPTED` (shutdown during run; set by a startup sweep).
- **Selected vs executed:** both counts are stored and shown. UNMAPPED tests are never run and are listed as "not covered by analysis".
- **Concurrency:** a separate bounded executor (default 2 concurrent sandboxes, bounded queue), per-run in-flight guard, unique
  per-run containers and temp dirs deleted in `finally`. A newer run for the same PR marks older queued runs SUPERSEDED, and an older run
  never overwrites a newer run's comment.

## 5. Persistence (new tables, same style: `CREATE TABLE IF NOT EXISTS`, FKs to `analysis_run`)

- `test_execution_run`: id, `analysis_run_id` (FK, unique), repository, pr_number, head_sha, status, reason, build_tool,
  sandbox_backend, mode, selected_count, executed_count, passed, failed, errors, skipped, not_run, duration_ms, exit_code,
  output_truncated, error (short), log_tail (capped), queued_at, started_at, finished_at.
- `test_execution_result`: run FK, test_id, outcome, duration_ms, failure_type, failure_message (capped), failure_excerpt (capped).
- `pr_comment_state`: (repository, pr_number) unique, github_comment_id, last_analysis_run_id, last_head_sha, status
  (POSTED / FAILED / SKIPPED), error, updated_at. This is the duplicate-prevention anchor.
- `InMemory*` + `Jdbc*` stores with a shared contract test; H2 MySQL-mode tests as in Phases 4–5.

## 6. REST endpoints (Phase 6 rules apply: HTTP Basic, ADMIN/USER, repository grants, CSRF on POST)

| Endpoint | Access | Purpose |
|---|---|---|
| `GET /api/analyses/{id}/test-execution` | ADMIN, USER (granted repo) | status, counts, SHA, timings, selected vs executed, comment status |
| `GET /api/analyses/{id}/test-execution/results[?outcome=FAILED]` | same | per-test outcomes and failure details |
| `GET /api/analyses/{id}/test-execution/log` | ADMIN only | capped output tail (logs can contain repository content) |
| `POST /api/analyses/{id}/test-execution` | ADMIN | (re)run; 202, duplicates while running answer `ALREADY_RUNNING` |
| `POST /api/analyses/{id}/pr-comment` | ADMIN | retry posting/updating the PR comment |

Errors use the existing shape (404 unknown analysis, 409 not ready / not executed, 403 other repository, 400 bad parameter).
Request/response formats are documented in `docs/phase-7-test-execution-reporting.md` when implemented.

## 7. GitHub PR comment

- Client on `java.net.http` (no new dependency), base URL from the existing `repoimpact.github.base-url`-style config, token from the
  environment, never logged (Authorization header redacted; errors log status and endpoint only).
- One comment per PR, found by a hidden marker `<!-- repoimpact:pr-report -->` (and by the stored `github_comment_id`): create
  (`POST /repos/{o}/{r}/issues/{n}/comments`) or update (`PATCH .../issues/comments/{id}`). A per-PR lock plus the unique
  `pr_comment_state` row prevent duplicates from redeliveries or races. If the stored comment was deleted (404), a new one is created.
- Content: analysis summary, changed production methods, affected-test counts, selected tests (and confidence), execution summary
  (selected / executed / passed / failed / skipped / duration), failed tests with trimmed messages, warnings and limitations (selective
  mode is not guaranteed safe, static analysis, "passed" meaning), exact head SHA. Test names and messages are escaped, token-like
  strings are redacted, output is truncated to stay below GitHub's 65,536-character limit with a visible notice.
- Failure handling: 401/403 (missing permission) and 404 recorded with a clear reason; rate limits (`Retry-After`,
  `X-RateLimit-Remaining: 0`, secondary limits) retried with bounded backoff, then recorded as FAILED with a manual retry endpoint;
  network errors and 5xx retried a few times. A comment failure never changes the stored analysis or execution results.
- Permission note: posting needs a token with PR/issue comment write access (fine-grained: *Pull requests: write*, *Contents: read*).
  The current token is documented as read-only.

## 8. Configuration (all off by default; nothing sensitive in source)

`repoimpact.execution.enabled=false`, `...backend=docker`, `...image`, `...docker-host` (from `DOCKER_HOST`), `...timeout`,
`...cpus`, `...memory`, `...pids`, `...max-output-bytes`, `...concurrency`, `...network` (internal network name),
`...allow-fork-prs=false`, `...include-optional=false`; `repoimpact.github.comments.enabled=false`. Token from `GITHUB_TOKEN`
(or the optional separate variable chosen in D5). `.env.example` is extended with placeholders only.

## 9. Test plan and what I can and cannot verify

Automated (run on your Maven, like earlier phases):
- Execution service with a scripted **fake sandbox**: success, failing tests, build failure, timeout, crash, oversized output,
  malformed or forged reports, missing report, selected-but-not-run tests.
- Docker command builder: asserts every hardening flag above, no bind mounts, no token in env.
- Surefire parser: results, skips, errors, XXE/DTD attempts, size limits.
- Phase 5 integration: real `TestImpactAnalyzer` output → planner → command (SELECTED vs OPTIONAL, nested/parameterized names).
- GitHub client against a **local fake HTTP server** (JDK `HttpServer`): create, update by marker, duplicate prevention, deleted
  comment, 401/403/404/422, 429 and rate-limit headers with Retry-After, 5xx, connection refused, token never in logs or bodies.
- Persistence on H2 (MySQL mode); controllers and security with the Phase 6 `SecurityIntegrationTest` pattern; concurrent runs
  (many threads, same PR, same run) with latches.

**Cannot be verified by me, and I will say so in the report:** real Docker isolation (no daemon in my sandbox), real GitHub API
behaviour (mocks only; the spec forbids claiming otherwise), Windows Docker Desktop specifics, and the effectiveness of the network
isolation. I will add an **opt-in Docker integration test** (skipped unless `REPOIMPACT_DOCKER_TESTS=1`) and exact manual steps
(including attack-style checks: no network, cannot read host files, memory and pid limits, timeout kill) for you to run.

## 10. Implementation milestones (each validated by your Maven run before the next)

1. **7.1** sandbox interface, Docker command builder, planner, surefire parser, fake-sandbox tests.
2. **7.2** persistence, execution runner (queue, timeouts, concurrency, reaper), REST endpoints, security tests.
3. **7.3** GitHub client, comment renderer, comment service, failure/rate-limit/duplicate tests.
4. **7.4** wiring after Phase 5, config and `.env.example`, Dockerfile for the runner image, docs, manual validation guide,
   `repoimpact-7.0.zip`.

## 11. Decisions needed from you

| # | Decision | My recommendation |
|---|---|---|
| D1 | Sandbox technology | Docker (hardened as above) behind the `ExecutionSandbox` interface; gVisor optional |
| D2 | Where it runs | dedicated executor host/VM or rootless Docker; Docker Desktop for local dev only |
| D3 | Build tools in scope | Maven only in Phase 7; Gradle later; others reported as NOT_EXECUTED |
| D4 | Fork PRs | not executed by default (analysis and comment only); flag to allow |
| D5 | Dependency access | internal network to a Maven mirror only (option A); say if you have no mirror and I will use B |
| D6 | GitHub token | optional separate `GITHUB_COMMENT_TOKEN` with write access, falling back to `GITHUB_TOKEN`; keeps the clone token read-only |
| D7 | Which tests run | SELECTED only (HIGH/MEDIUM); OPTIONAL (LOW) behind a flag |
| D8 | Comment on every PR event | yes, updating the same comment; when execution is disabled it still posts the analysis and says tests were not executed |
