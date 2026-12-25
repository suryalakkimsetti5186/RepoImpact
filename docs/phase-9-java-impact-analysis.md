# Phase 9: real Java change-impact analysis

## Scenario
`evaluation/live-scenario/`: `base/` and `head/` trees of a small shop project; only `PricingService.basePrice(int)` changes. `ground-truth.txt` was derived by reading the two trees before the analysis was run: 1 changed method, 5 affected (CartService.total, CheckoutService.checkout, ReportService.dailyReport, and the tests PricingServiceTest.basePriceIsPositive and CheckoutServiceTest.checkoutChargesForItems), 5 unaffected decoys (PricingService.shippingFee and its test, AuditService.log, NotificationService.send and its test).

## Measured (automated, real local git repository, real analyzer)
`ImpactQualityScenarioTest`, run in the development sandbox: changed = exactly the expected method; reported affected = the 5 expected; TP 5, FP 0, FN 0; precision 1.0, recall 1.0; analysis time about 0.7 s (includes exporting both trees and analysing both). Precision = TP/(TP+FP), recall = TP/(TP+FN), where positives are affected methods and test methods that reach the changed method.

## Limits of this evidence
One small scenario with direct and transitive calls through fields; it does not cover interfaces, overloads, reflection or lambdas (other test classes do, and the Phase 6 evaluation datasets measure larger projects). A perfect score on one scenario is not an accuracy claim for arbitrary repositories. It is a local run, not a GitHub event; test *selection* is not scored here.

## Live run (AWAITING ENVIRONMENT VALIDATION)
1. Create a dedicated test repository (default branch `main` with `base/` committed, then a branch with `head/` committed). Copy the files exactly; keep the directory layout.
2. With the public webhook in place, push the second commit or open a PR.
3. Read the analysis record (`GET /api/analyses/{id}`, and `/api/analyses/{id}/test-impact` for selected tests). Compare `changedMethods`, `affectedMethods` and the listed ids with `ground-truth.txt`. Record repository, base SHA, head SHA, duration (`finishedAt - startedAt`), warnings and final status. Compute precision and recall from the actual lists.
