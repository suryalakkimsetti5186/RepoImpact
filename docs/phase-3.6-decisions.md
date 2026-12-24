# Phase 3.6 design decisions

## MOVED change type (Task 3)
Not introduced. A move is reported as `RENAMED` with the `MOVED_CLASS` flag (and `FILE_MOVED` when only the file
changed). Adding `MOVED` would change the `MethodChangeType` enum that `ChangeDetector`, `ImpactAnalyzer`, the CLI
output and existing tests (`MethodChangeClassifierTest`, `GraphComparisonServiceTest`) switch on; the old id and the
new id are already both reported, which is all impact analysis needs. Revisit if a consumer must treat renames and
moves differently. Ambiguous moves (identical body in two destinations) are not paired at all: DELETED + two ADDED.

## Relationship types (Task 4)
The method graph keeps `EdgeKind` = CALL (method calls, `this(...)`/`super(...)`, object creation), INITIALIZATION
(implicit constructor/static-initializer execution) and CREATION (anonymous class creation). The proposed
METHOD_CALL / CONSTRUCTOR_CALL are already distinguishable by the callee id (`#<init>`), and INITIALIZATION exists.
INHERITANCE and IMPLEMENTATION are relations between classes, not between executable methods; adding them as edges
would make impact traversal treat "class B extends A" as "B calls A" and would break compiler-scored CALL metrics.
They stay in the class model (`ClassInfo.supertypes`) used for dispatch edges. `GenericInheritanceTest`
(`classRelationshipsAreNotCallEdges`) guards this.
