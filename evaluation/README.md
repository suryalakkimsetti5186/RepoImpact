# RepoImpact evaluation

Run (after `mvn -q compile`, or any build that puts the classes and dependencies on the classpath):

    bash evaluation/fetch-datasets.sh            # clones gson, commons-cli, commons-codec (needs git + internet)
    java -cp <classpath> com.repoimpact.eval.EvaluationRunner evaluation [--only a,b] [--repos dir] [--out dir]

* `datasets/<scenario>/{head,base}` - small programs; `expected/<scenario>.json` is hand-written and
  cross-checked against javac by `EvaluationDatasetsTest`. Please review these lists yourself.
* `datasets/real/*` - real repositories; ground truth for call links and method ids is the Java compiler.
* Output: `results/latest.json`, `results/latest.csv`, plus a timestamped JSON. Categories are never merged;
  hand-verified and compiler-verified totals are reported separately. Zero denominators print as n/a.

## Scenarios and how expected results are established

Scenario expectations (`expected/<name>.json`, `groundTruth: manual`) are written by hand from the source of the
scenario program, then cross-checked against the Java compiler by `EvaluationDatasetsTest`: the test fails if the
hand-written call links differ from what `javac` says each call can reach. The runner never uses RepoImpact's own
output as truth. Real repositories use compiler ground truth only.

| Scenario | Covers |
|---|---|
| inheritance-dispatch, generics-overloads, packages-nested | inheritance, interfaces, overloads, generics, nested classes, several packages |
| contexts-lambdas | anonymous classes, lambdas, method references, field/static/instance initializers |
| enum-bodies | enum constant-specific class bodies |
| record-compact | record compact constructors (needs a JavaParser with record support) |
| wildcard-imports | duplicate class names, several on-demand imports, shadowing, static imports |
| initializers | initializer blocks, constructor chaining, superclasses without constructors |
| overload-rules | widening vs boxing, varargs, null arguments, most specific overload, inherited overloads |
| anonymous-identity | anonymous classes in fields, methods, nested, same type twice |
| generic-inheritance | generic superclass/interface, bounded type parameters, overrides, inherited and default methods, constructor chaining, JDK chained calls |
| change-basic, change-rename-move, change-moves | added/deleted/modified/renamed/moved methods, affected methods |

Not in the compiler-checked scenarios: an ambiguous on-demand import is not valid Java, so it is covered only by
`WildcardImportTest`.
Metric categories: `dependencyGraph` = `confirmedEdges` + `inferredEdges` + UNKNOWN links (expected and predicted
counts reconcile); `unknownEdges` is not scored for recall.

## Phase 5 (test impact)
See `docs/phase-5-test-impact-analysis.md`. Scenario projects in `evaluation/tia/scenarios`, ground truth from a JDI
execution trace. Run `java -cp <classpath> com.repoimpact.tia.eval.TiaEvaluator evaluation/tia` (needs a JDK).
