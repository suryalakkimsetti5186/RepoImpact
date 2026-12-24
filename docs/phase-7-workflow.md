# Phase 7.4 – Automatic workflow (checkpoint 7.4a: pull request source and crash-safe acceptance)

Phase 7.4 connects webhook → analysis → test-impact → execution → PR comment. It is delivered in four checkpoints.
**7.4a (this document's scope) changes no automation.** It makes two things reliable that the later checkpoints build on:
knowing where a pull request's commits come from, and not losing a webhook that was accepted just before a crash.

| Checkpoint | Content | Status |
| --- | --- | --- |
| 7.4a | Head-repository capture, fork-aware execution decision, crash-safe acceptance and dispatch | validated on Maven (772 tests) |
| 7.4b | Interruption recovery (RUNNING analyses, test-impact runs), eligibility rules, supersede check before execution | validated on Maven (826 tests) |
| 7.4c | Pipeline coordinator, comment scheduler, `auto-run-tests` / `auto-comment` / `run-tests-on-push` flags | validated on Maven (884 tests) |
| 7.4d | Startup reconciler, end-to-end workflow tests, complete workflow documentation | validated on Maven (927 tests) |
<<<<<<< HEAD
| 7.5a | Lifecycle rules, workflow history, CANCELLED status, logical event idempotency | validated on Maven (1009 tests) |
| 7.5b | Leases, heartbeats, atomic claiming, multi-instance-safe recovery, database comment lock | validated on Maven (1128 tests) |
| 7.5c | Failure classification, bounded retry with backoff | validated on Maven (1257 tests) |
| 7.5d | Built-in metrics, operational read APIs, cancellation of pending/queued work, hardening | validated on Maven (1349 tests) |
=======
| 7.5a | Lifecycle rules, workflow history, CANCELLED status, logical event idempotency | implemented; awaiting Maven validation |
| 7.5b | Leases, claiming, multi-instance-safe recovery | planned |
| 7.5c | Failure classification, bounded retry with backoff | planned |
| 7.5d | Metrics, operational APIs, cancellation endpoint, end-to-end tests | planned |
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768

## Verification status

| Part | Status |
| --- | --- |
| Source parsing, storage, resolver, dispatcher, policy | Unit tested; JDBC parts on H2 in MySQL mode (not real MySQL) |
| Webhook with the real security chain | MockMvc tests |
| Real GitHub webhooks and real forks | **Unverified** (only hand-written payloads) |
| Docker isolation | **Unverified** (unchanged since 7.1/7.2; fake sandbox only) |

## Where a pull request comes from

`pull_request.head.repo` and `base.repo` are read from the **signature-checked** payload and stored in the new table
`analysis_run_source` (keyed by the GitHub delivery id; new table, so existing databases need no `ALTER`).

* Identity is decided by the numeric **repository ids**. Names are for display only (names can be renamed, transferred or reused).
* Same repository = both ids present and equal. Anything else is **not** the same repository.
* A deleted fork (`head.repo` is null), a missing or odd id, an invalid repository name, or a missing stored source all mean
  **unknown**, which every consumer treats as a fork. A fork with the same *name* as the base repository is still a fork.
* The execution runner asks `SourceHeadResolver`: same id → base repository name (execute allowed); different id →
  `fork:<name>` (never equal to the base name); unknown → nothing (recorded `HEAD_REPOSITORY_UNKNOWN`).
* **Fork policy:** `repoimpact.execution.fork-pull-requests=DENY` is the only accepted value; anything else stops the
  application at start-up. Fork pull requests are analysed and (from 7.4c) commented, **never executed**.
* The mirror fetches `refs/pull/N/head` from the **base** repository only. No URL of a fork is ever contacted. If the head
  commit is not in the mirror, the analysis fails (existing check), so the base repository is never assumed to hold it.

Consequence: when execution is enabled, a manual `POST /api/analyses/{id}/executions` on a **same-repository** pull request
now works (before 7.4a every pull request was "head unknown"). Nothing starts runs automatically yet.

## Crash-safe acceptance

The order in `WebhookService` is: **verify signature → parse → store source → accept (durable PENDING run) → hand to a worker.**

| Crash point | What happens |
| --- | --- |
| Before the source is stored, or between source and acceptance | GitHub never got an answer; the delivery shows as failed and can be redelivered. An orphan source row is harmless and is reused (first write wins). |
| After acceptance, before or while the worker takes it | The PENDING run is durable. At start-up `PendingRunDispatcher` hands every PENDING run **created before this process started** to the workers again, rebuilding the event from the stored run. Redelivery meanwhile answers `DUPLICATE`. |
| Queue full at restart | The runs that do not fit are marked `FAILED` ("queue was full after a restart"); a redelivery requeues them, as for a full queue at webhook time. |
| Run was RUNNING when the process died | 7.4b: marked INTERRUPTED at start-up; a redelivery of the webhook retries it (see below). |

A run always has its source on record (source is written first), and a missing source still fails closed.
Limitation: this assumes **one application instance per database**; with several, another instance's queued runs look like orphans.
Disable with `repoimpact.recovery.redispatch-pending=false` / `REPOIMPACT_REDISPATCH_PENDING=false`.

## Design rule for the later reconciler (7.4d)

Work is "missing" only when **no attempt was ever recorded**. Any execution row, including `NOT_EXECUTED`, `FAILED`,
`TIMED_OUT`, `BUILD_FAILED` or `INTERRUPTED`, counts as attempted or deliberately skipped and is never re-requested
automatically. A comment is re-published only when no state exists for the analysis, or the last attempt failed with
retries left.

## Configuration

| Property / variable | Default | Meaning |
| --- | --- | --- |
| `repoimpact.execution.fork-pull-requests` | `DENY` | Only `DENY` is accepted. |
| `repoimpact.recovery.redispatch-pending` / `REPOIMPACT_REDISPATCH_PENDING` | `true` | Re-dispatch orphaned PENDING analyses at start-up. |
| `repoimpact.recovery.interrupt-running` / `REPOIMPACT_INTERRUPT_RUNNING` | `true` | Mark analyses and test impact runs left RUNNING by the last process as INTERRUPTED at start-up. |

## Known limitations

* Real GitHub webhooks (including real fork payloads) have not been tested; the payload shape follows GitHub's documented format.
* Static analysis of fork code (JavaParser) still happens on the host, as it always did; it is parsing, not execution.
* One instance per database (see above).

## Milestone 7.4b: interruption recovery, eligibility, supersession

**Interrupted work.** At start-up, analysis runs and test impact runs that are `RUNNING` and were started before this
process booted are marked `INTERRUPTED` (new status value, no schema change: the status column is text). Rows started
after boot belong to this process and are never touched. Nothing is rerun by recovery. An `INTERRUPTED` analysis is
retried only when its webhook is delivered again (same path as `FAILED`: it goes back to `PENDING` and is dispatched);
an `INTERRUPTED` test impact run is recomputed on request, and its earlier results stay readable. Execution runs
were already recovered in 7.2. Disable with `repoimpact.recovery.interrupt-running=false`. Like the pending-run
re-dispatch this assumes one application instance per database. (The plan mentioned a `recover-stale-minutes` age
threshold; boot time is the exact criterion for a single instance, so no age setting exists.)

**Eligibility.** `ExecutionEligibility.decide` is a pure function; the first failing rule wins, in this order:
`EXECUTION_DISABLED`, `TEST_IMPACT_NOT_READY` and `TEST_IMPACT_STALE` (both "not ready": nothing is stored),
`HEAD_REPOSITORY_UNKNOWN`, `FORK_PR_NOT_ALLOWED`, `PUSH_EXECUTION_DISABLED` (not yet switched on: manual requests
still allow pushes until the 7.4c flag exists), `NOTHING_SELECTED`, `SUPERSEDED_BY_NEWER_ANALYSIS`, `QUEUE_FULL`.
Every decline except "not ready" is stored as a `NOT_EXECUTED` run whose reason is `CODE: text`.

**Supersession.** `AnalysisSupersession`: a newer analysis (higher id) of the same pull request for a *different* head
commit supersedes. It is checked just before the container starts (and once before the source export). A superseded
run ends `NOT_EXECUTED` / `SUPERSEDED_BY_NEWER_ANALYSIS`, releases its queue slot and starts no container. A container
that is already running is not cancelled. If the lookup fails, the run is not blocked.

**Queue full.** `TestExecutionRunner.requestAutomatic` stores a `QUEUE_FULL` decline instead of returning a bare
refusal. The manual `request` keeps its behaviour (HTTP 503, nothing stored) because a person simply retries.
`requestAutomatic` is not called by anything yet: automatic execution and comments stay off until 7.4c.

**Reconciler rule (for 7.4d).** A declined run is an attempt. `QUEUE_FULL` and `SUPERSEDED_BY_NEWER_ANALYSIS` rows,
like every other `NOT_EXECUTED` row, are never re-requested by recovery.

**Verification.** Fake sandbox, in-memory stores and H2 only; no real Docker, GitHub or MySQL run.

## Milestone 7.4c: pipeline coordinator and comment scheduler

All three switches are **off by default**. With the defaults the application behaves exactly as in 7.4b.

| Property | Environment | Default | Meaning |
| --- | --- | --- | --- |
| `repoimpact.auto-run-tests` | `REPOIMPACT_AUTO_RUN_TESTS` | `false` | After analysis and test impact finish, ask the runner to execute the selected tests. Needs `repoimpact.execution.enabled=true` and a verified Docker setup, otherwise a decline is stored. |
| `repoimpact.auto-comment` | `REPOIMPACT_AUTO_COMMENT` | `false` | Publish pull request comments for finished results. Also needs `repoimpact.github.comments.enabled=true` and a token (7.3); without them nothing is published and a warning is printed at start-up. |
| `repoimpact.run-tests-on-push` | `REPOIMPACT_RUN_TESTS_ON_PUSH` | `false` | Lets push events take part in automatic execution. It **never starts anything by itself**: with `auto-run-tests=false` nothing is requested whatever this says. |
| `repoimpact.comment-queue-capacity` | `REPOIMPACT_COMMENT_QUEUE_CAPACITY` | `50` | Pending comment publishes before new ones are rejected. |

Only `true` / `false` (any case) are accepted; any other value stops the start-up and names the property.

**Flow.** push or PR webhook → stored source and run (7.4a) → analysis → test impact (existing `afterAnalysis`) →
`PipelineCoordinator.afterImpact(analysisId)` → `TestExecutionRunner.requestAutomatic` (queues only; the webhook and
the analysis thread never wait for a test) → execution stored → finished hook → `CommentScheduler`.

**PipelineCoordinator.** It decides only whether to *ask*. Rules (eligibility, forks, push, nothing selected,
superseded, queue room) stay in `ExecutionEligibility` inside the runner, which stores every decline.
- Asks only when `auto-run-tests` is on, the analysis is COMPLETED and the test impact result is COMPLETED for the analysed head commit.
- Asks **at most once per analysis**. Any stored execution row (COMPLETED, FAILED, TIMED_OUT, BUILD_FAILED, INTERRUPTED, NOT_EXECUTED incl. `QUEUE_FULL` / `SUPERSEDED_BY_NEWER_ANALYSIS`, QUEUED, RUNNING) means "attempted", so a failed, interrupted or declined run is never rerun automatically; a re-request is a manual act. A second caller for the same analysis at the same moment is refused (`REQUEST_IN_PROGRESS`).
- Never requests optional tests; never runs the whole project.
- A request that throws stores nothing and is logged with the exception class only; a later call may ask again.
- Does not cancel a running container when a newer analysis arrives; the newer analysis simply supersedes older queued runs (7.4b).

**Push versus pull request.** A push is asked for like a PR. With `run-tests-on-push=false` the runner stores
`PUSH_EXECUTION_DISABLED` and no source is exported. Pull requests from forks or with an unknown head repository are
stored as `FORK_PR_NOT_ALLOWED` / `HEAD_REPOSITORY_UNKNOWN` and never executed. Manual `request` calls are not affected by any of the three switches.

**CommentScheduler.** Separate from execution, with its own single daemon thread and bounded queue.
- Does nothing unless `auto-comment=true` and comments are enabled (7.3).
- Triggers: test impact finished with `auto-run-tests` off (analysis-only report); a run was queued (queued report); every execution that reaches a final status, including FAILED, INTERRUPTED and stored declines. A finished manual run is reported too when `auto-comment` is on.
- Never for pushes, never for incomplete analysis or test impact.
- Requests for an analysis already waiting are coalesced. Identical text is skipped and superseded analyses are never posted by `PrCommentService` (7.3), so repeated triggers cannot duplicate or overwrite a newer report.
- A GitHub or other failure is logged (kind only, no message), recorded by the service, and never touches stored results. A full comment queue drops the request; the result stays stored and can be published manually. The 7.4d reconciler will pick up comments that never got an attempt.

**Not in 7.4c.** The startup reconciler (7.4d). A manual recompute of test impact does not trigger the pipeline.

**Verification (7.4c).** Real runner and stores with a fake sandbox, a fake comment publisher and in-memory stores; no real Docker, GitHub or MySQL. Spring wiring is only exercised by `WorkflowWiringTest` (settings bean) and the application start.

## Milestone 7.4d: startup reconciliation, complete workflow and limits

### The complete lifecycle

1. **Webhook** (HMAC verified) → stored source (head repository ids) → run accepted as PENDING → queued to the analysis workers. A crash between acceptance and dispatch is repaired at start-up by `PendingRunDispatcher` (7.4a).
2. **Analysis** (`RUNNING` → `COMPLETED` / `FAILED`) → **test impact** for the analysed commit (`RUNNING` → `COMPLETED` / `FAILED`).
3. **`PipelineCoordinator`** (only with `auto-run-tests=true`) asks the runner for the selected tests once per analysis. **`ExecutionEligibility`** decides inside the runner; every decline is stored as `NOT_EXECUTED` with a code.
4. **Execution** in the sandbox (Docker; fake in tests) → result stored → finished hook.
5. **`CommentScheduler`** (only with `auto-comment=true` and 7.3 comments enabled) → `PrCommentService` → one comment per pull request, edited in place.

### Execution attempt semantics

Any stored execution row means the execution was **attempted**, whatever its status: `COMPLETED`, `FAILED`, `TIMED_OUT`, `BUILD_FAILED`, `INTERRUPTED`, `NOT_EXECUTED` (including `QUEUE_FULL`, `SUPERSEDED_BY_NEWER_ANALYSIS`, `FORK_PR_NOT_ALLOWED`, `HEAD_REPOSITORY_UNKNOWN`, `EXECUTION_DISABLED`, `PUSH_EXECUTION_DISABLED`), `QUEUED`, `RUNNING`. Nothing automatic ever creates a second row for the same analysis. Only a person can re-request (manual `request`). There are two independent guards: the reconciler skips analyses with a row, and the coordinator refuses to ask again for one.

### Startup reconciliation (`StartupReconciler`)

Order at start-up: (1) `StaleRunRecovery` marks analyses and test-impact runs that were `RUNNING` as `INTERRUPTED` (7.4b), the runner marks queued/running executions `INTERRUPTED` (7.2); (2) `PendingRunDispatcher` re-dispatches orphaned `PENDING` analyses (7.4a); (3) the reconciler runs **once, on its own daemon thread, after the application is up**, so start-up is not held up. A failure is logged (exception class only) and never stops the application.

It fills in only steps that have **no record**:
- **Execution request**: a `COMPLETED` analysis, test impact `COMPLETED` for the analysed commit, no execution row, not superseded by a newer analysis of the same pull request, and (for pushes) `run-tests-on-push=true`. The request goes through the coordinator, so every eligibility rule, fork protection and the duplicate guard apply unchanged. A decline that results is stored like any live decline.
- **Comment**: decided from stored state only (`PrCommentService.gap`, which never calls GitHub): no comment record (`MISSING`), a stored comment that no longer matches the stored results (`OUTDATED`, for example a run finished after the last post), or a failed last attempt with fewer than `max-comment-attempts` attempts. Pull requests whose run is still `QUEUED` / `RUNNING` are skipped (the live pipeline reports them when they finish). Publishing goes through the scheduler, which coalesces repeats; `PrCommentService` itself skips identical text and never posts for a superseded analysis, so no duplicate comment is created.

Scope: analyses created within `lookback-hours` (default 24), at most `max-items` (default 20) per step, newest first, so enabling a flag on an old database never replays history. Nothing is examined for a feature whose switch is off: with every switch off a pass reads no store and sends nothing. Overlapping passes in one process return immediately (`skipped`); the pass is safe to repeat across restarts (repeating it changes nothing).

### Configuration

| Property | Environment | Default |
| --- | --- | --- |
| `repoimpact.reconcile.enabled` | `REPOIMPACT_RECONCILE_ENABLED` | `true` (harmless: does nothing while `auto-run-tests` and `auto-comment` are off) |
| `repoimpact.reconcile.lookback-hours` | `REPOIMPACT_RECONCILE_LOOKBACK_HOURS` | `24` |
| `repoimpact.reconcile.max-items` | `REPOIMPACT_RECONCILE_MAX_ITEMS` | `20` |
| `repoimpact.reconcile.max-comment-attempts` | `REPOIMPACT_RECONCILE_MAX_COMMENT_ATTEMPTS` | `3` |

Example for a trial setup (pull requests from the same repository only, push execution off):

```
REPOIMPACT_EXECUTION_ENABLED=true          # only after the Docker isolation was verified (see docs/phase-7-sandbox.md)
REPOIMPACT_AUTO_RUN_TESTS=true
REPOIMPACT_AUTO_COMMENT=true
REPOIMPACT_COMMENTS_ENABLED=true                 # see docs/phase-7-pr-comments.md for the token permissions
REPOIMPACT_RUN_TESTS_ON_PUSH=false
```

### Known limitations

- One application instance per database is assumed (pending re-dispatch, interruption by boot time, reconciler pass lock). A double start is tested not to create a second run for one analysis, but multi-instance deployment is not supported.
- A comment whose last attempt failed is retried only at a later start-up (up to the attempt limit) or by hand; there is no periodic retry.
- Execution of the last queued run is not resumed after a crash: it becomes `INTERRUPTED` and is never rerun automatically (by design).
- A pull request that changes the base branch or is closed is not treated specially.
- Reports for analyses older than the lookback are never created automatically.

### What has and has not been validated

Validated on Maven (H2, in-memory stores): all unit and workflow tests, including the 7.4d end-to-end tests with a fake sandbox and a fake GitHub comment API.
**Not validated and required before real use:** (1) **Docker** isolation (network none, non-root, resource limits, no Docker socket) on the real host, and a real test run in the runner image; (2) **GitHub**: webhook delivery with the real secret, fork and same-repository pull requests, comment create/update with the real token permissions, rate limits, GitHub Enterprise URLs; (3) **MySQL**: schema creation and all JDBC stores on the real server (tests use H2 in MySQL mode); (4) the Spring start-up order of the new beans in a running application, with the switches on.

## Milestone 7.5a: lifecycle rules, history and event idempotency

### Lifecycle rules (`store/Transitions`)

One table, written as data, decides which status changes are allowed. Both the in-memory and the JDBC stores apply it, and
a refused change throws `IllegalTransitionException` and leaves the stored run exactly as it was (no status, report or
history change). A refused change is a rule violation, not a database failure, so it is not a `StoreException`.

Analysis (`RunStatus`):

| From | May move to |
| --- | --- |
| PENDING | RUNNING, COMPLETED, FAILED, CANCELLED |
| RUNNING | COMPLETED, FAILED, INTERRUPTED |
| COMPLETED | COMPLETED (a repeated completion replaces the report, as before) |
| FAILED, INTERRUPTED | PENDING (retry by redelivery) |
| CANCELLED | nothing |

Execution (`ExecutionStatus`): QUEUED moves to RUNNING, to any result status, or to CANCELLED; RUNNING moves to a result
status or INTERRUPTED (never CANCELLED: a running container is not stopped); every finished status (NOT_EXECUTED,
COMPLETED, BUILD_FAILED, TIMED_OUT, FAILED, INTERRUPTED, CANCELLED) can only become SUPERSEDED; SUPERSEDED is final.

PENDING to COMPLETED or FAILED is allowed because the store always allowed it (the full-queue path fails a run that never
started). The rules matter most where two actors meet: a worker that finishes after an operator cancelled the run, or after
recovery marked it INTERRUPTED, can no longer complete or fail it. `ImpactJob` treats that as "someone else changed the
run": it logs one line and overwrites nothing.

Test impact runs (`TiaStatus`) keep their upsert semantics (recomputation is legal from any state), so they have no table
and no history in 7.5a.

### CANCELLED

`AnalysisStore.cancel` (PENDING only) and `TestExecutionStore.cancel` (QUEUED only) return false when the run is in any other
status: a cancellation can lose a race against a worker and that is not an error. A cancelled run is final: it is not
retried, a redelivery does not restart it, and the PR comment renderer states that the run was cancelled. **There is no HTTP
endpoint yet**; it arrives in 7.5d with authorization.

### Workflow history (`workflow_event`)

Every status change appends one row (kind, run id, analysis id, from, to, reason, time) **in the same transaction** as the
change, so history and status cannot disagree after a crash. Runs are created with `from = null`. Supersession writes one
event per superseded run. Reasons are passed through `Redactor` and cut to 1000 characters; nothing else (no logs, no test
output) is stored. Read access is `WorkflowHistory.forAnalysis` / `forRun`. Runs that existed before 7.5a have no events until
they change again. The stage of an event is its kind: ANALYSIS, EXECUTION (TEST_IMPACT is reserved).

### Logical idempotency (`analysis_event_key`)

The webhook path uses `AnalysisStore.acceptEvent`. Besides the delivery id, it recognises the **logical event**: the same
event kind, repository (case-insensitive), pull request number (or branch for a push) and head commit. The key is a SHA-256
of those fields behind a unique constraint, written in the same transaction as the run, so concurrent requests for one event
create exactly one run and the rule survives restarts. The base commit is not part of the key.

| Existing run for the event | A new delivery of the same event |
| --- | --- |
| PENDING, RUNNING, COMPLETED | DUPLICATE, nothing is analysed |
| FAILED, INTERRUPTED | retried on the same run (the 7.4b redelivery rule) |
| CANCELLED | DUPLICATE: an operator's cancellation is not undone by a redelivery |

Consequence to know about: reopening a pull request whose head commit was already analysed does not analyse it again.
Plain `AnalysisStore.accept` is unchanged (delivery id only) and writes no key. Runs created before 7.5a have no key, so a
new delivery of their event creates one new run. A duplicate delivery under a new delivery id still saves its source row
(the source is stored before acceptance, 7.4a); such rows are small and unused.

### Schema

Two new tables, `workflow_event` and `analysis_event_key`, both `CREATE TABLE IF NOT EXISTS`. No existing table is altered,
so a Phase 7.4 database upgrades by restarting. `workflow_event` has two composite unique constraints on `(analysis_id, id)`
and `(kind, run_id, id)` that act as indexes for the two history queries (`id` is already unique, so they add no rule).

### Changes to existing tests

Phase 7.5a changes how a delivery is matched, so three existing webhook tests were adapted and the reason is recorded here:
`WebhookServiceTest.pullRequestIsAcceptedAndAnalysed` sent one pull request and commit under three delivery ids and now gives
each action its own head commit; `differentDeliveriesForTheSameCommitsAreSeparateRuns` asserted the opposite of the approved
rule and became `differentDeliveriesForDifferentCommitsAreSeparateRuns` (a new test covers the same-commit case);
`WebhookServiceSourceTest`'s recording store also records `acceptEvent`. No assertion was removed from any other test.

### Not validated

JDBC behaviour was written and compiled but not executed in the development sandbox (no H2 or MySQL there); it is covered by
`JdbcLifecycleTest` and `JdbcEventTest` on H2 in MySQL mode when Maven runs, and has not been run on MySQL. Concurrent
acceptance is tested on H2, not on MySQL's InnoDB locking.
<<<<<<< HEAD

## Milestone 7.5b: leases, heartbeats, claiming and multi-instance recovery

Before 7.5b every start-up marked *all* RUNNING analyses, test impact runs and executions INTERRUPTED and removed *all*
labelled containers. That is correct for one instance and destructive for two: an instance that restarts would kill the work
of a healthy one. 7.5b makes the database the arbiter of who is working on what.

### Lease model

One table, `run_lease` (`CREATE TABLE IF NOT EXISTS`, new table only, so a 7.4 or 7.5a database upgrades by restarting):

| column | meaning |
| --- | --- |
| `lease_key` (primary key) | `ANALYSIS:<id>`, `TEST_IMPACT:<analysis id>`, `EXECUTION:<id>` or `COMMENT:<repository lower-case>#<pr>` |
| `lease_owner` | `<instance id>/<random UUID>`, new for every acquisition |
| `acquired_at`, `heartbeat_at`, `expires_at` | `DATETIME(6)`, all written from the **database clock** |

* **Atomic claiming.** Acquire is one conditional `UPDATE` that takes over an *expired* row, else an `INSERT` whose
  primary key makes a second claimant fail; deadlock victims and lock timeouts count as "not acquired". Two workers can
  never both hold a lease.
* **Database time.** Expiry is decided inside SQL (`CURRENT_TIMESTAMP(6)`, `TIMESTAMPADD`). No decision depends on the
  clocks of the application instances agreeing.
* **Unique owner per acquisition**, so a worker that was replaced can never be mistaken for its successor, even if the same
  instance takes the same key again. This replaces a fencing counter.
* **Heartbeat.** `LeaseKeeper` renews every held lease on a schedule (default every 30 s for a 120 s lease). A renewal only
  succeeds for the current owner of a lease that has not expired; a lapsed lease is never revived. A worker that cannot reach
  the database for a whole ttl treats its lease as lost.
* **Fencing.** `markRunning`, `complete`, `fail` (analysis) and `markRunning`, `finish` (execution) have overloads taking the
  worker's `Lease`. Inside the write transaction the store first locks the lease row (`... AND expires_at > now FOR UPDATE`),
  then the run row, and throws `LeaseLostException` if the lease is gone. A stale worker therefore cannot overwrite a run that
  recovery or another instance has settled, and a refused write leaves no history event. Lock order is always lease, then run.
* **Workers.** `ImpactJob` claims the analysis before starting it (a run leased elsewhere is skipped and stays PENDING; a
  database that cannot be asked also leaves it PENDING, never FAILED). `TestExecutionRunner` claims an execution when it is
  queued, so another instance's queued run is not mistaken for an orphan, and holds the lease to the end; if it cannot be
  claimed the run is FAILED with `LEASE_UNAVAILABLE`. A running container is **not** killed when its lease is lost; its result
  is discarded and nobody is notified, so no PR comment is produced for a result that was thrown away.
  `TestImpactRunner` takes a lease only so recovery and double computation are handled; its writes are not fenced because the
  recommendations are deterministic for (run, head commit), so a late duplicate stores the same content.

### Recovery

`LeaseRecovery` replaces the blanket start-up interruption when `repoimpact.lease.enabled=true` (the default). For every RUNNING
analysis, RUNNING test impact run and QUEUED or RUNNING execution:

1. a **valid** lease: left alone (a live, renewed worker owns it);
2. an **expired** lease: recovery takes the lease over atomically, marks the run INTERRUPTED through the normal 7.5a
   transition (history event included), and releases the lease; for an execution it also removes the containers of that one run
   (`docker ps ... --filter name=ri-<id>-`);
3. **no lease at all** (rows written by an older version): interrupted only once older than `orphan-grace-seconds`.

Nothing is rerun automatically. It runs at start-up and then every `recovery-interval-seconds`, so a worker that dies while the
other instances keep running is found without waiting for a restart. Two instances recovering at once interrupt each run once.
With `repoimpact.lease.enabled=false` the 7.5a behaviour returns (interrupt everything, remove every labelled container); that
fallback is **only safe with exactly one instance**.

### PR comment lock

`PrCommentService` still serialises threads of one JVM with its stripe lock and now also takes the lease
`COMMENT:<repo>#<pr>`, waiting for another instance until the existing time budget is used up, then failing with a temporary
failure (nothing is posted). Idempotency by content hash, attempt limits and the superseded-analysis check are unchanged. The
lease is renewed by the heartbeat while the update runs and released afterwards.

### Configuration

| property | default | rule |
| --- | --- | --- |
| `repoimpact.lease.enabled` | `true` | exactly `true` or `false` |
| `repoimpact.lease.ttl-seconds` | `120` | 3 to 3600 |
| `repoimpact.lease.heartbeat-seconds` | `30` | at least 1 and at most ttl / 3 |
| `repoimpact.lease.orphan-grace-seconds` | `300` | at least ttl |
| `repoimpact.lease.recovery-interval-seconds` | `60` | `0` (start-up only) or at least 5 |
| `repoimpact.instance-id` | generated | letters, digits, `.`, `_`, `-`, at most 60 |

A wrong value stops the application at start-up instead of silently switching leases off. Only the kind of a lease
(`ANALYSIS`, `COMMENT`, ...) is ever logged, never a repository name.

### Limitations

* **External calls cannot be fenced.** A GitHub comment call or a running container cannot be undone when a lease is lost. A
  worker paused for longer than the ttl (for example a long garbage collection or a suspended VM) can still finish an external
  call that another instance has meanwhile repeated; the comment is updated in place by hash so the visible effect is the same
  content, and a container's result is discarded, but the call itself is not prevented.
* Recovery interrupts a run after its lease has expired, so a crashed worker's run stays RUNNING for up to one ttl (plus up to
  one sweep interval).
* Containers left by a crashed instance are removed when its execution is recovered, not at start-up of other instances.
* The database must be reachable by every instance; a database outage longer than the ttl makes workers stop writing, by design.

### Tests

New: `InMemoryLeaseTest` and `JdbcLeaseTest` (shared `LeaseContract`: creation, expiry, ownership, renewal, release, concurrent
claims and takeovers, fenced analysis/execution/test impact writes, interrupt), `JdbcLeaseRecoveryTest` (recovery, heartbeat,
restart persistence, 7.5a-to-7.5b schema upgrade, concurrent recovery), `LeaseKeeperTest`, `LeaseRecoveryTest`,
`LeaseSweeperTest`, `LeaseSettingsTest`, `ImpactJobLeaseTest`, `TestImpactLeaseTest`, `TestExecutionRunnerLeaseTest`,
`PrCommentLeaseTest`, `DockerRunCleanupTest`. Expiry in tests moves a test clock or edits the lease row; no test waits for a
real lease to run out.
No existing test was changed or removed in 7.5b.

### Not validated

* The JDBC lease code, `schema.sql`, and the JDBC recovery tests were compiled but **not executed** in the development sandbox
  (no H2 or MySQL there). They run on H2 in MySQL mode when Maven runs. **H2 validates the SQL and the logic; it is not
  MySQL.** InnoDB gap-lock behaviour, `TIMESTAMPADD`/`CURRENT_TIMESTAMP(6)` on MySQL, and deadlock handling under real
  contention are unverified until run against a real MySQL.
* Two instances are simulated by two keepers/stores on one database inside one JVM. No real two-process or two-host run was
  made, and clock skew between hosts was not exercised (it is avoided by design, not tested).
* Docker isolation, real container cleanup and real GitHub comments remain unverified.

## Milestone 7.5c: failure classification and bounded retry with backoff

Before 7.5c a failed analysis, test impact computation or PR comment stayed failed until a person redelivered the webhook.
7.5c classifies every failure, retries the ones that may pass later a bounded number of times with growing delays, and records
what happened. Nothing waits in a thread or a transaction: a retry is a stored row with a due time.

### Failure categories (`FailureClassifier`, `FailureCategory`)

| Category | Retried? | Examples |
| --- | --- | --- |
| `TRANSIENT` | yes | timeouts, connection resets, unknown host, "remote end hung up", HTTP 5xx, GitHub kinds that may pass later |
| `RATE_LIMITED` | yes | HTTP 429, "rate limit" |
| `RESOURCE_FAILURE` | yes | `OutOfMemoryError`, executor queue full, no space left, too many open files |
| `PERMANENT` | never | authentication failed, repository or revision not found, unsupported operation, illegal argument, `StackOverflowError`, GitHub kinds that cannot pass (no token, no permission, not found) |
| `UNKNOWN` | only with `repoimpact.retry.retry-unknown=true` | anything not recognised |

The classifier walks the cause chain (at most 8 levels, cycle safe). Exception **types** are checked first, then a fixed list
of phrases in a fixed order: resource, rate limit, permanent, transient network. A permanent phrase therefore wins over a
network phrase in the same message ("Authentication failed after the connection timed out" is PERMANENT). The result holds only
a category, a fixed code (for example `NETWORK`, `AUTHENTICATION`, `OUT_OF_MEMORY`) and the exception's class name. **The
exception message is never stored, logged by the retry code, or put in a workflow event**, so tokens or URLs inside an
exception cannot leak through the retry records.

### Retry policy (`RetryPolicy`)

* `maxAttempts` counts all attempts, the first included. `3` means the original try plus two retries; `1` means never retry.
* After failed attempt *n* the delay is `min(maxDelay, initialDelay x multiplier^(n-1))`, then shortened by up to `jitter`
  (`delay x (1 - jitter x random)`), then clamped to `[1 s, maxDelay]`. With the defaults and no jitter: 30 s, 60 s, 120 s.
* The decision after a failure is one of `SCHEDULED` (with the delay), `EXHAUSTED` (the last allowed attempt failed),
  `NOT_RETRYABLE` (permanent, unknown, retries disabled, or an execution). Nothing is ever scheduled past the limit.
* **Test executions are never retried.** An execution may already have started containers or posted results, and the standing
  Phase 7.4 rule is that declined, failed and interrupted executions are never rerun. They are classified and a
  `NOT_RETRYABLE` (`EXECUTIONS_NEVER_RETRIED`) record is written so the category is visible, and that is all. (The 7.5c request
  lists the execution runner among the places to integrate; the integration is therefore record-only, by decision.)

### Persisted state (`workflow_retry`)

One row per `(kind, run_id)`, kind being `ANALYSIS`, `TEST_IMPACT`, `COMMENT` or `EXECUTION`: `state`
(`SCHEDULED`, `DISPATCHED`, `SUCCEEDED`, `EXHAUSTED`, `NOT_RETRYABLE`, `CANCELLED`), `attempt`, `max_attempts`, `category`,
`reason` (class name and code only, at most 200 characters), `next_retry_at`, `created_at`, `updated_at`. The table is new and
created with `CREATE TABLE IF NOT EXISTS`; no existing table or column is touched and nothing is dropped. All times are taken
from the database clock.

### Scheduling, claiming and fencing

1. **Scheduling happens under the lease.** `ImpactJob` and the test impact runner decide (`plan`), append a short summary to
   the run's error (`TRANSIENT, attempt 1 of 3, retry in 30s`), write the failure with the fenced store call, and then store the
   decision with the same lease (`RetryStore.record(..., lease)` checks the lease inside the statement). A worker that lost its
   lease therefore schedules nothing, and a recovered run keeps the recovery's outcome.
2. **Claiming is atomic.** `RetryDispatcher` (run by `RetrySweeper` at start-up and every `sweep-interval-seconds` on every
   instance) calls `claimDue`, which moves due `SCHEDULED` rows, and `DISPATCHED` rows whose claim is older than
   `stale-dispatch-seconds` (the claimer died), to `DISPATCHED`. Each row goes to exactly one caller.
3. **The retry goes through the normal lifecycle.** A `FAILED` analysis is moved back to `PENDING` with the existing
   `requeue` (a `Transitions` rule) and then handed to the normal worker, which takes its own `ANALYSIS:<id>` lease. If another
   instance holds that lease, the retry simply does not run beside it. A `CANCELLED` run cancels its retry; `INTERRUPTED` runs
   are not retried automatically; a superseded run (a newer analysis exists) is not retried; a missing run cancels the retry.
4. **No attempt is lost to a full queue.** If the executor rejects the work the retry is put back (`reschedule`) without using
   an attempt. A retry that cannot even be started is cancelled (`DISPATCH_ERROR`), so there is no loop.
5. **Duplicate prevention.** The key `(kind, run_id)`, the atomic claim, the conditional requeue and the leases together mean
   one retry is started once even when several instances sweep at the same time.

### Where it is wired

| Work | On failure | On success | Notes |
| --- | --- | --- | --- |
| Analysis (`ImpactJob`) | plan, fenced fail, fenced record | `succeeded` after complete | restart redelivery by `PendingRunDispatcher` is unchanged |
| Test impact (`TestImpactRunner`) | plan, record under the TIA lease | `succeeded` | retried through `recompute` |
| PR comment (`CommentScheduler`) | GitHub failures by kind; other runtime failures by type | `succeeded` | retried through `schedule`, so publishing stays coalesced and idempotent; no second comment is posted |
| Execution (`TestExecutionRunner`) | classification record only | none | never retried |

With `repoimpact.retry.enabled=false` no retry bean is created (no store, coordinator, dispatcher or sweeper), so the workers
behave exactly as before 7.5c and write no retry rows. Settings are still validated at start-up. (`RetryPolicy` itself also
handles `enabled=false` by answering `RETRY_DISABLED`; that path is covered by unit tests.)

### Configuration (`repoimpact.retry.*`, env `REPOIMPACT_RETRY_*`)

| Property | Default | Valid |
| --- | --- | --- |
| `enabled` | `true` | exactly `true` or `false` |
| `max-attempts` | `3` | 1 to 10 (total attempts, first included) |
| `initial-delay-seconds` | `30` | 1 to 3600 |
| `max-delay-seconds` | `600` | at least the initial delay, at most 86400 |
| `multiplier` | `2.0` | 1.0 to 10.0 |
| `jitter` | `0.2` | 0.0 to 1.0 |
| `retry-unknown` | `false` | exactly `true` or `false` |
| `sweep-interval-seconds` | `15` | `0` (start-up pass only) or 5 to 3600 |
| `stale-dispatch-seconds` | `300` | 30 to 86400 |

Invalid values stop the application at start-up with a message naming the property.

### Observability

Each failure records category, fixed reason code, attempt, maximum, next retry time and state in `workflow_retry`; the run's or
comment's error text carries the one-line summary; logs carry the same summary and the exception class only. Retry success is
`SUCCEEDED`, exhaustion is `EXHAUSTED` with the run left `FAILED`. There is no metrics endpoint (decided in 7.5; the
operational API comes in 7.5d).

### Limitations

* A crash between the failure write and the retry record leaves the run `FAILED` with no retry row, as before 7.5c.
* Comment retry rows are not lease-fenced (the comment lease is released before failure handling); the primary key prevents
  duplicates and the comment itself is idempotent.
* A lease-expired (`INTERRUPTED`) run is not retried automatically. Executions are never retried.
* There is no operator cancel endpoint yet (7.5d); `RetryCoordinator.cancel` exists for it, and the sweeper cancels the retry of
  any cancelled run.
* Classification is by exception type and message phrases; an unfamiliar message is `UNKNOWN` and is not retried by default.
* The retry delay is not shortened to a GitHub `Retry-After` header.

### Tests

New: `FailureClassifierTest`, `RetrySettingsTest`, `RetryPolicyTest`, `RetryCoordinatorTest`, `RetryDispatcherTest`,
`RetrySweeperTest`, `CommentRetryTest`, `TestImpactRetryTest`, `InMemoryRetryStoreTest` / `JdbcRetryStoreTest` (shared
`RetryStoreContract`: record, claim, concurrent claim, stale claim, cancel, reschedule, fencing), `InMemoryRetryPipelineTest` /
`JdbcRetryPipelineTest` (shared `RetryPipelineContract`: retry and succeed, exhaustion, permanent, cancellation, restart,
two instances, dead claimer, stale worker, leased run), `JdbcRetrySchemaTest` (fresh, 7.5a-to-7.5c, 7.5b-to-7.5c, re-run,
additive-only), and three tests added to `TestExecutionRunnerLeaseTest` (classified but never retried). Test helpers
`StoreFixtures` and `JdbcDatabases` expose existing package-private fixtures. No existing test was changed or removed.
Time passes by moving a test clock or editing stored timestamps; no test sleeps.

Mutation checks (sandbox): treating PERMANENT as retryable, always retrying UNKNOWN, `>=` to `>` on the attempt limit, removing
the limit, removing the multiplier, removing the cap before jitter, retrying executions, ignoring `enabled=false`, removing or
inverting the lease check in the retry store, requeueing a cancelled run, a claim that does not mark the row, and mistaking
timeouts for permanent failures were all caught. One mutant (skipping the `held.lost()` shortcut in `ImpactJob`) survives
because the fenced store call refuses the stale write anyway.

### Not validated

* The JDBC retry store, the JDBC pipeline and schema tests were compiled but **not executed** in the sandbox. They run on H2
  in MySQL mode when Maven runs; **H2 is not MySQL** (conditional-update atomicity under InnoDB, `TIMESTAMPADD` and
  `CURRENT_TIMESTAMP(6)` are unverified on a real MySQL).
* Real multi-process or multi-host retries, clock skew, real Docker and real GitHub rate limits or outages were not exercised.

## Milestone 7.5d: metrics, operational APIs and cancellation

7.5d makes the workflow observable and lets an administrator stop work that has not started. It adds **no database change**: no
table, no column, no index, and no change to `Transitions`. Everything reads or writes structures 7.5a to 7.5c already created.

> **Running-job cancellation is NOT supported.** Only a PENDING analysis and a QUEUED test execution can be cancelled. A
> RUNNING analysis or execution is never interrupted: the request answers HTTP 409. There is no RUNNING to CANCELLED
> transition, no cancellation request that a worker polls, and no `workflow_cancel` table. A container that is already
> running is never stopped by this feature.

### Metrics (built-in registry, no Micrometer, no Actuator)

`metrics/MetricsRegistry` is a thread-safe in-memory registry (counters and fixed-bucket histograms). Labels are fixed words
only: a value must match `[a-z_]{1,32}` or becomes `other`, each metric is limited to 100 series (overflow is dropped and counted
in `repoimpact_metrics_dropped_total`). Repository names, commit ids, run ids and user names are never labels.

Two kinds of metric, marked by the `source` field (JSON) and `(source: ...)` in the Prometheus `# HELP` line:

| source | Meaning | Survives restart? |
| --- | --- | --- |
| `instance` | counted in this process only (each instance reports its own) | no, resets on restart |
| `database` | read from the shared database at scrape time, the same on every instance | yes |

Instance metrics: `repoimpact_jobs_finished_total{kind,status}`, `repoimpact_job_duration_seconds{kind,status}` (histogram),
`repoimpact_retries_scheduled_total{kind,category}`, `..._dispatched_total`, `..._succeeded_total`, `..._exhausted_total`,
`..._not_retryable_total{kind,category}`, `repoimpact_lease_acquire_failures_total{kind,reason}`,
`repoimpact_lease_lost_total{kind}`, `repoimpact_cancel_requests_total{kind,outcome}`, `repoimpact_metrics_dropped_total`.
Declared but **not yet incremented** by any code: `repoimpact_jobs_submitted_total`, `repoimpact_job_queue_wait_seconds`,
`repoimpact_recovery_operations_total` (they are present with no samples).
Database metrics: `repoimpact_jobs{kind,status}` (gauge, from the three stores), `repoimpact_retry_records{kind,state}`,
`repoimpact_oldest_pending_age_seconds{kind}`, and `repoimpact_metrics_db_error` (1 when the database part of a scrape failed;
the scrape itself still succeeds with the instance metrics).

### API reference

| Method and path | Who | Success | Other |
| --- | --- | --- | --- |
| `GET /api/analyses/{id}/status` | ADMIN, or USER with access to the repository | 200 analysis, test impact and execution status, `active`, `cancellable` | 404 unknown id, 403 other repository |
| `GET /api/analyses/{id}/retries` | same | 200 retry records, `retriesEnabled` | 404, 403 |
| `GET /api/analyses/{id}/events?limit=` | same | 200 events oldest first (limit 1 to 500, default 100) and `total` | 400 bad limit, 404, 403 |
| `GET /api/ops/jobs?kind=&status=&limit=` | ADMIN | 200 active jobs (kind `analysis`, `test_impact`, `execution`; status `PENDING`, `RUNNING`, `QUEUED`; limit 1 to 200, default 50) with age and lease owner; no repository or commit | 400 `{"error":"The request is invalid."}` |
| `GET /api/ops/health` | ADMIN | 200 `status` OK or DEGRADED with reasons `PENDING_TOO_LONG`, `RUNNING_WITHOUT_LIVE_LEASE`, `DATABASE_UNAVAILABLE`; never fails when the database is down | |
| `GET /api/ops/metrics` | ADMIN | 200 JSON `{generatedAt, instance, note, families}` | 404 when metrics are disabled |
| `GET /api/ops/metrics/prometheus` | ADMIN | 200 `text/plain; version=0.0.4` | 404 when metrics are disabled |
| `POST /api/analyses/{id}/cancel` | ADMIN (+ CSRF token) | see below | 404, 409 |
| `POST /api/analyses/{id}/test-execution/cancel` | ADMIN (+ CSRF token) | see below | 404, 409 |

Both POST routes take an optional JSON body `{"reason": "..."}` (at most 200 characters, else 400). Responses:
`{analysisId, kind, runId, outcome, status, message}` plus `error` on 4xx.

### Cancellation behaviour

| Target state | Result |
| --- | --- |
| analysis PENDING | cancelled (`CANCELLED`, 200); a waiting retry of it is cancelled too |
| analysis CANCELLED | 200 `ALREADY_CANCELLED`, nothing written (duplicate requests are idempotent) |
| analysis RUNNING | 409 `RUNNING` |
| analysis COMPLETED | 409 `NOT_CANCELLABLE` |
| analysis FAILED or INTERRUPTED with a live retry | 200 `RETRY_CANCELLED`; **the run stays FAILED or INTERRUPTED** |
| analysis FAILED or INTERRUPTED without a retry | 409 `NOT_CANCELLABLE` |
| execution QUEUED | cancelled (200) |
| execution CANCELLED / RUNNING / any finished state | 200 `ALREADY_CANCELLED` / 409 `RUNNING` / 409 `NOT_CANCELLABLE` |
| unknown analysis, or no execution requested | 404 |

The status change is the stores' existing row-locked `cancel` (PENDING or QUEUED only). When a worker wins the race the store
returns false and the service answers with what the run is now; an `IllegalTransitionException` is treated the same way. The
dispatcher re-checks that its retry row is still claimed before and after requeueing a failed run, and if an operator cancelled
the retry in between it cancels the (now PENDING) run instead of starting it, so a cancelled retry never executes and leaves no
orphan. A cancelled queued execution releases its lease (and queue slot) when its worker dequeues it, without starting a
container (this was checked, see tests); until then the lease is still held and heartbeated.

Audit: the lifecycle event of a cancellation (`workflow_event`) carries `CANCELLED: by <actor>: <reason>`; each request also writes
one log line (kind, analysis id, run id, actor, outcome) and increments `repoimpact_cancel_requests_total`. The actor name is
reduced to `[A-Za-z0-9._@-]` (60 characters), the reason has control characters removed, secrets masked by `Redactor` and is
cut to 200 characters. Retry-only cancellation changes no run status, so it is audited by the retry row (`OPERATOR_CANCELLED`)
and the log line.

### Security

`SecurityConfig` gained `GET /api/ops/**` -> ADMIN (before `denyAll`). The per-analysis reads reuse the Phase 6 rule
(`/api/analyses/**` for ADMIN or USER plus `@analysisAccess.canRead(#id)`); POST routes reuse `/api/analyses/**` -> ADMIN plus
`@PreAuthorize("hasRole('ADMIN')")` and the CSRF cookie. The ops endpoints never return tokens, repository names or commit ids
(`status` of one analysis does return its repository and head commit, which a USER may already read through the existing
analysis API).

### Configuration

`repoimpact.ops.metrics.enabled` (`REPOIMPACT_OPS_METRICS_ENABLED`, default true, exactly true/false) and
`repoimpact.ops.health.stale-pending-seconds` (`REPOIMPACT_OPS_HEALTH_STALE_PENDING_SECONDS`, default 900, 30 to 86400). Wrong values
fail the start.

### Changes to existing behaviour and tests

* `RetryDispatcher` re-checks the retry claim (see above); components gained optional `setMetrics`. Nothing changes when no
  registry is set.
* Store interfaces gained `countByStatus`/`countByKindAndState` and `AnalysisStore.active`; no existing test was changed,
  disabled or weakened. Two tests were **added** to the existing `TestExecutionRunnerLeaseTest`.

### Tests

New: `MetricsRegistryTest`, `PrometheusFormatTest`, `OpsSettingsTest`, `CancelServiceTest` (all outcomes, idempotency, thread races,
sanitising, store failure), `OpsServiceTest` (status, retries, events, jobs filters and bounds, health, database failure,
scrape), `RetryDispatcherCancelRaceTest`, `InMemoryOpsQueriesTest` + `JdbcOpsQueriesTest` (counts, active list, concurrent
cancel, cancelled never starts, running never cancelled), `OpsControllersTest` (standalone MockMvc) and `OpsSecurityTest` (real
security chain), plus 2 runner tests (queued cancel releases the lease and runs no container; running execution answers 409).

### Validation

On the author's Maven (Windows, `mvn clean test` and `mvn clean package`): 1349 tests, 0 failures, 0 errors, 1 skipped (the
existing Windows symlink test), BUILD SUCCESS for both. That is the 7.5c baseline of 1257 plus the 92 new tests. This ran the
Spring controllers, `SecurityConfig` rule, MockMvc and security tests and the JDBC tests on H2.

### Not validated
* Real MySQL (row locking under InnoDB), multi-host operation, clock skew, real Docker and real GitHub were not exercised.
* Instance metrics are per process; there is no aggregation across instances.
* Known limitation: the three declared-but-unused metrics listed above, and finished-job counters and durations exist for
  analyses (and finished counters for executions) only, not for test impact runs or comments.

## Phase 7.6 pointer

Integration testing on real MySQL, Docker, multiple instances and GitHub, and the resulting requirement traceability report,
are in `docs/phase-7.6-integration.md`. The "Not validated" items above remain unvalidated until that document's
integration run is executed and its log reviewed.
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
