# Phase 5 – Test Impact Analysis

Status: implemented; sandbox-tested; **not yet confirmed by a full Maven run** (see "Verification status").

## What it does
After the Phase 4 analysis of a pull request finishes, Phase 5 analyses the exact head commit of that run
(never the moved branch), discovers the tests, maps each test to the production methods it reaches, and ranks
the tests against the changed methods. Results are stored next to the Phase 4 report.

Code: package `com.repoimpact.tia` (discovery, mapping, engine, selection, runner), stores in
`com.repoimpact.store`, REST in `com.repoimpact.web.TestImpactController`, evaluation in `com.repoimpact.tia.eval`.

## Design decisions
* **Discovery** reads annotations through the imports of each file (explicit, wildcard, qualified). A class named
  `*Test` with no test annotation yields no tests. JUnit 4, JUnit 5, parameterized/repeated, `@Nested`,
  lifecycle methods, `@Disabled`/`@Ignore` (counted, never recommended). TestNG is skipped with a warning.
  Inherited tests appear once per concrete subclass.
* **Mapping** is a BFS from each test (plus its fixtures) through test-side code until a call leaves the test
  code. Done three times (CONFIRMED edges only, up to INFERRED, all). Reflection with a literal name and the
  naming convention give LOW evidence only. Naming is never proof of coverage.
* **Test graph kept separate** from the production graph; connected only by explicit test-to-production edges.
* **Confidence** = the weaker of the test-side and production-side evidence: HIGH (all CONFIRMED),
  MEDIUM (INFERRED involved), LOW (UNKNOWN, reflection, naming). UNKNOWN is never promoted.
  It is evidence, not a probability of failure.
* **Selection**: SELECTIVE = HIGH/MEDIUM; CONSERVATIVE = plus LOW candidates. UNMAPPED tests are listed separately and
  are in neither mode. Selective mode is **not** guaranteed safe; every report carries that notice.
* **DIRECT vs INDIRECT** follows Phase 2 semantics (distance <= 1 is direct).
* Extra table `test_impact_run` (status of the computation) beside the three specified tables.

## REST
* `GET /api/analyses/{id}/tests`
* `GET /api/analyses/{id}/test-impact[?confidence=HIGH][&mode=selective|conservative]`
* `GET /api/analyses/{id}/test-impact/summary`
* `POST /api/analyses/{id}/test-impact/recompute` (202; duplicates while running are not started twice)
404 unknown analysis; 409 not computed/running/failed; 400 bad parameter.

## Evaluation (execution-traced ground truth)
`evaluation/tia/`: four scenario projects (19 change scenarios over 35 tests, each run under the tracer). Each test is run in a child JVM
under the Java Debug Interface; a test belongs to the ground truth for a change if it enters a changed method.
RepoImpact's output is never used as truth. Table: `evaluation/tia/results/latest.md`
(rewritten by `TiaEvaluationTest`; run it standalone with `TiaEvaluator evaluation/tia`).

| Subset | Mode | Precision | Recall | Notes |
|---|---|---|---|---|
| Layered, JUnit 4, fixtures/@Nested (14 scenarios) | Selective | 100% (39 TP, 0 FP) | 100% (0 FN) | |
| same | Conservative | 66% (20 FP, all LOW naming candidates) | 100% | |
| Dispatch traps (5 scenarios) | Selective | 55% (5 TP, 4 FP) | 83% (1 FN) | built to contain over-approximation |
| All 19 scenarios | Selective | 91.7% | 97.8% (F1 94.6%) | mean test reduction 69.3% |
| All 19 scenarios | Conservative | 59.2% | 100% (F1 74.4%) | mean reduction 55.3% |

Honest reading:
* The "targets" (precision >= 90%, recall >= 95%) are met on the whole set, but only because most scenarios are
  straightforward. The scenario set is small and written by us; it is **not** a benchmark of real projects.
* A statically CONFIRMED path is not an executed path. In `slow-branch`, a test that never takes the branch is HIGH.
  HIGH means "a verified call path exists", not "this test runs the change". `TiaEvaluationTest` pins this.
* Interface dispatch gives MEDIUM for every implementation (receiver type is not tracked).
* A reflective call is LOW, so selective mode misses it (the 1 FN); conservative mode finds it.
* Naming candidates are LOW and optional; they also include tests that provably do not reach the change.

Real repositories (discovery sanity and speed only; no ground truth, so no precision/recall):
gson 1384 tests (JUnit 4: 1374, JUnit 5: 10, 18 disabled), 1374 with a mapped production call, 13.8 s;
commons-cli 498 tests, 447 mapped, 5.2 s; commons-codec 973 tests, 948 mapped, 10.2 s.

## Verification status
Sandbox (no Maven Central): 324 tests pass in a stand-in JUnit harness. 5 fail, all record-related
(`RecordConstructorTest`, one case in `EvaluationDatasetsTest`) because the sandbox has JavaParser 3.17; the project
uses 3.26.2, where the Phase 3 runs passed. **Not run in the sandbox:** `JdbcAnalysisStoreTest`,
`JdbcTestImpactStoreTest` (H2), `TestImpactControllerTest`, `GitHubWebhookControllerTest` (MockMvc), and the pom.
Please run `mvn clean test` and `mvn clean package`. `TiaEvaluationTest` needs a JDK (JDI) and is skipped without one.

## Limits and not done
Endpoints are unauthenticated (spec: secure before public deployment). No dashboard, no test execution, no PR comments.
In-flight recompute de-duplication is per instance. The head commit is analysed twice (Phase 4 and Phase 5).
Test code in other languages, TestNG and dynamic test generation are not supported.
