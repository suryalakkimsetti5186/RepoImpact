# RepoImpact accuracy report - Phase 3.6

**Status of this report.** Phase 3.6 is validated on Maven (see the final status section). Evaluation runs so far (all three repositories, compiler ground truth):

| Run | JavaParser | commons-cli graph recall | commons-codec | Gson graph recall | Graph precision |
|---|---|---|---|---|---|
| Sandbox | 3.17.0 | 100% (482/482) | 100% | 100% (3725/3725) | 100% |
| Maven, build 3.6.2 (project owner, JDK 21) | 3.26.2 | 80.1% (96 missed) | 100% | 97.3% (102 missed) | 100% |
| Maven, build 3.6.3 (qualified-`this` guard + line fallback) | 3.26.2 | 80.1% (96 missed) | 100% | **100%** (0 missed) | 100% |
| Maven, build 3.6.4 (case-insensitive file lookup) | 3.26.2 | **99.8% (481/482, 1 missed)** | 100% (1294/1294) | 100% (3725/3725) | 100% (0 FP) |

Findings from the Maven runs:
- Gson (102 missed links): caused by `TypeAdapter.this.read/write(...)` inside the anonymous adapter of `nullSafe()`.
  Fixed in 3.6.3 and confirmed on 3.26.2 (graph 3725/3725; 8 exact links are labelled INFERRED instead of CONFIRMED).
- commons-cli (96 missed links, all with a callee in `Option`/`Option.Builder`): the 3.6.3 diagnostic warnings showed the solver
  returns the file as `...\cli\option.java` (lower case) for `Option.java` on Windows, so the lookup by file position
  failed (`untracked=125`). Fixed in 3.6.4 by comparing positions case-insensitively. **Not yet confirmed on Maven.**
- commons-codec: 4 solver results point at an `EnumDeclaration` (implicit `values()`/`valueOf` of an enum); these are not
  tracked methods and need no edge.
- Maven build 3.6.3: `mvn clean test` = 196 tests, 0 failures, BUILD SUCCESS.
Maven build 3.6.4 (current): `mvn clean test` = **198 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**; `mvn clean package` = BUILD SUCCESS.
The `option.java` warnings are gone and commons-cli went from 386 to 481 of 482 links. **One real commons-cli link is still
missed** (its identity is not yet known; the `commons-cli-missing.txt` details file would show it).

## Final Maven results (build 3.6.4, JavaParser 3.26.2, JDK 21, Windows)

| Repository | Real links | TP | FP | FN | Precision | Recall |
|---|---|---|---|---|---|---|
| commons-cli 1.9.0 | 482 | 481 | 0 | 1 | 100% | 99.8% |
| commons-codec 1.17.1 | 1294 | 1294 | 0 | 0 | 100% | 100% |
| Gson 2.11.0 | 3725 | 3725 | 0 | 0 | 100% | 100% |
| **Total** | 5501 | 5500 | 0 | 1 | 100% | 99.98% |

By confidence class (total): confirmedEdges 3051 of 3061 exact links (P 100%, R 99.7%); inferredEdges 2449 predicted, 2440 correct
(P 99.6%, R 100%). The 9 inferred false positives and 10 missed confirmed links are links that exist but were labelled
INFERRED rather than CONFIRMED (8 in Gson, 1 in commons-codec; the 10th confirmed miss is the one commons-cli link).
UNKNOWN edges on the three repositories: 0.

Maven timings (analysis time only, ms, JDK 21, two runs: build 3.6.3 / build 3.6.4): commons-cli 1259 / 1374,
commons-codec 1990 / 1583, Gson 1694 / 1210; whole three-repository evaluation 8.9 s / 7.6 s (the first runs also include
JIT warm-up). Earlier, slower figures from the same machine (4.6 s, 11.7 s) were taken while other work was running and are not
representative.

Ground truth: the Java compiler (javac) for the three real repositories; hand-written lists cross-checked against
javac for the scenarios. RepoImpact's own output is never used as truth. Raw results:
`evaluation/results/phase-3.6-sandbox.json` / `.csv`.

## Real repositories - SANDBOX numbers (JavaParser 3.17.0; see the status table above for 3.26.2)

| Repository | Files | Methods | Real call links | dependencyGraph TP / FP / FN | Precision | Recall |
|---|---|---|---|---|---|---|
| commons-cli 1.9.0 | 26 | 380 | 482 | 482 / 0 / 0 | 100% | 100% |
| commons-codec 1.17.1 | 80 | 990 | 1294 | 1294 / 0 / 0 | 100% | 100% |
| Gson 2.11.0 | 87 | 1013 | 3725 | 3725 / 0 / 0 | 100% | 100% |
| **Total** | 193 | 2383 | 5501 | 5501 / 0 / 0 | **100%** | **100%** |

By confidence class (all three repositories together):

| Category | Expected | Predicted | TP | FP | FN | Precision | Recall |
|---|---|---|---|---|---|---|---|
| confirmedEdges | 3061 | 3039 | 3039 | 0 | 22 | 100% | 99.3% |
| inferredEdges | 2440 | 2462 | 2440 | 22 | 0 | 99.1% | 100% |
| unknownEdges (not scored for recall) | n/a | 0 | 0 | 0 | n/a | n/a | n/a |
| methodIdentification | 2035 | 1980 | 1971 | 9 | 64 | 99.5% | 96.9% |

How to read the 22 inferred FP / 22 confirmed FN: they are the same 22 links. The target is a real, exact call
target, but the fallback labelled it INFERRED instead of CONFIRMED (conservative). The edge exists, so the overall
graph has no false positive and no false negative; only the confidence label is cautious. No uncertain edge is
reported as CONFIRMED (confirmed precision 100%).

Per repository: commons-cli confirmed 479/479, inferred 3/3. commons-codec confirmed 1185 of 1187 (2 labelled
INFERRED), inferred 107/109. Gson confirmed 1375 of 1395 (20 labelled INFERRED), inferred 2330/2350.

### Before / after

| | Phase 3.5 | Phase 3.6 |
|---|---|---|
| dependencyGraph false positives (3 repos) | 73 (precision 98.68%) | 0 (100%) |
| dependencyGraph false negatives | 0 | 0 |
| Gson extra UNKNOWN links | 6 | 0 |
| commons-codec extra links | 7 | 0 |

Fixes: JDK subtype checks via reflection (StringWriter is an Appendable, not a Type); generic-override-aware
dispatch (a method overloaded for another type is not an override of an Object method); JDK return types for
chained JDK calls; type variables compared by erased bound in the fallback.

## Hand-written scenarios (javac-checked lists)

17 scenarios; 100% on every scenario except the three entries below. Sandbox-only caveats are marked.

| Scenario | Observation |
|---|---|
| generics-overloads | `app.Service#chainedInference()`: the call target depends on inferred generics that neither the solver nor the fallback can type; three UNKNOWN edges (Circle/Shape/Square `area()`), 1 real and 2 not. All three are labelled UNKNOWN, none CONFIRMED. This is the only remaining UNKNOWN case. |
| wildcard-imports | methodIdentification 61.5%: ids of types reachable only through non-JDK wildcard imports keep their simple name (no package is invented). Call graph 8/8. |
| record-compact | Not scored in the sandbox (JavaParser 3.17.0 cannot parse records). On Maven 3.26.2 the scenario passes `EvaluationDatasetsTest` and `RecordConstructorTest`. |

New in 3.6: `generic-inheritance` - 29/29 links, 100% precision/recall (23 confirmed, 6 inferred) with the solver. With the
heuristic fallback alone the graph is also 29/29, with some exact edges labelled INFERRED (confirmed recall 78.3%).

Change-detection categories (changedMethodDetection 20/20, affectedMethodPrediction 5/5, methodClassification 7/7)
are 100%.

## Remaining UNKNOWN relationships and causes

| Cause | Where | Effect |
|---|---|---|
| Chained call whose receiver type comes from generic inference | generics-overloads scenario (3 UNKNOWN edges) | one real link plus two candidates, labelled UNKNOWN |
| Several overloads remain applicable and an argument type is opaque | by design (unit tests) | UNKNOWN edges to each remaining candidate |
| Ambiguous on-demand imports (not valid Java) | `WildcardImportTest` only | UNKNOWN edges to every candidate |
| Library supertype of a repository class compared with a JDK parameter | `JdkSubtypeTest` | both overloads kept as UNKNOWN |

The three real repositories produce 0 UNKNOWN edges.

## Performance (analysis time, ms, sandbox, cold JVM, 3 runs)

| Repository | Run 1 | Run 2 | Run 3 | Mean | Phase 3.5 (earlier sandbox measurement) |
|---|---|---|---|---|---|
| commons-cli | 1559 | 1508 | 1482 | 1516 | ~1300 |
| commons-codec | 2513 | 2472 | 2423 | 2469 | ~2500 |
| Gson | 1978 | 1727 | 2108 | 1938 | ~1700 |

Compiler (javac oracle) time is separate: 0.75-0.96 s per repository. Whole evaluation (17 datasets): 10.9 s.
The earlier figures were taken in a different sandbox session, so differences of a few hundred ms are within noise
and no performance improvement or regression is claimed. cli and Gson are slightly slower in this run; the JDK
reflection added in 3.6 (class lookups are cached) is a plausible but unproven contributor. `ResolutionBenchmarkTest`
(6 tests) passes on Maven.

## Limitations

- Exact targets are sometimes labelled INFERRED (22 links on the real repositories).
- methodIdentification recall 96.9% (64 methods not tracked, unchanged since Phase 3.5; I have not itemised which).
- Anonymous-class ids `$2` renumber when an earlier anonymous class of the same type is inserted.
- Initialization through interface default methods or reflection is not modelled.
- No separate MOVED type and no INHERITANCE/IMPLEMENTATION edges (see `docs/phase-3.6-decisions.md`).

## Reproducing with Maven dependencies (Windows cmd, from the project folder)

    bash evaluation\fetch-datasets.sh
    mvn -q clean compile dependency:build-classpath -Dmdep.outputFile=cp.txt
    for /f "delims=" %i in (cp.txt) do java -cp "target\classes;%i" com.repoimpact.eval.EvaluationRunner evaluation --out evaluation\results\maven > eval.log 2>&1
    findstr /C:"==" /C:"dependencyGraph" /C:"confirmedEdges" /C:"inferredEdges" /C:"unknownEdges" /C:"Total" eval.log

(Repeat the java line three times for the timing table. In a batch file use `%%i`.)

Add `--details evaluation\\results\\maven\\details` to the java command to write `<repo>-missing.txt`, `<repo>-extra.txt` and
`<repo>-exact-but-not-confirmed.txt`. On this machine run the evaluation with a JDK 21 `java.exe`; `java` on PATH may be
JDK 11 and fail with UnsupportedClassVersionError.

### Final status (Maven, JavaParser 3.26.2, JDK 21): validated

Evaluation (compiler ground truth): commons-cli 482/482, commons-codec 1294/1294, Gson 3725/3725 - **5501 of 5501 real links found,
0 false-positive graph links** (precision 100%, recall 100%). confirmedEdges 3051 of 3061 (P 100%, R 99.7%); inferredEdges
2450 predicted, 2440 correct (P 99.6%, R 100%): the 10 non-matching inferred links are links that exist but are labelled INFERRED
instead of CONFIRMED (8 Gson, 1 codec, and the recovered commons-cli link `Options#addOptions -> Options#addOptionGroup`, which
the fallback labels INFERRED). UNKNOWN edges: 0.

Root cause of the last missed link: JavaParser 3.26.2 cannot resolve `this::addOptionGroup` in
`options.getOptionGroups().forEach(this::addOptionGroup)`, and the analyzer had no fallback for a method reference the solver failed on.
Also JavaParser parses the scope of `variable::m` as a type. Fixed by a heuristic fallback for method references and by treating
a plain scope name as a variable first; `super::m` no longer produces dispatch edges.

The same Maven run had `mvn clean test` = 208 tests, **2 failures** (BUILD FAILURE, so `package` failed too): two of the new
`MethodReferenceTest` tests assumed JavaParser 3.17 behaviour (3.26.2 resolves `u::inst` and `u::clash` itself, correctly and
CONFIRMED). Build 3.6.6 makes those tests accept both. Build 3.6.6/3.6.7 (only those two tests changed; no main-code or evaluation change since 3.6.5): **`mvn clean test` = 208 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS; `mvn clean package` = BUILD SUCCESS** (Maven, JavaParser 3.26.2).
