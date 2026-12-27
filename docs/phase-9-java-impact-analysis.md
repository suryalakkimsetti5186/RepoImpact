# Phase 9: real Java change-impact analysis

## Scenario

`evaluation/live-scenario/` contains `base/` and `head/` trees of a small shop project. Only `PricingService.basePrice(int)` changes.

Ground truth, established before the analysis:
- 1 changed method.
- 5 affected methods: `CartService.total`, `CheckoutService.checkout`, `ReportService.dailyReport`, `PricingServiceTest.basePriceIsPositive`, and `CheckoutServiceTest.checkoutChargesForItems`.
- 5 unaffected decoys: `PricingService.shippingFee` and its test, `AuditService.log`, `NotificationService.send`, and its test.

## Local automated result

`ImpactQualityScenarioTest`, using a real local Git repository and the real analyzer:

- Changed method: exactly the expected method.
- Affected methods: all 5 expected methods.
- TP = 5, FP = 0, FN = 0.
- Precision = 1.0; recall = 1.0.
- Earlier measured runtime: approximately 0.7 seconds in the development sandbox.

This is one controlled scenario, not a general accuracy claim.

## Live GitHub pull request result

Status: PASS for method-impact analysis.

- Repository: `suryalakkimsetti5186/repoimpact-live-test`
- Pull request: #8
- Analysis run ID: `180003`
- Base SHA: `7e4b3958efce9654cc5fa4c98c152993a1ca1908`
- Head SHA: `5e1ec363e2da53af26db4d54178762927d4f8198`
- Final status: `COMPLETED`
- Changed files: 1
- Changed methods: 1
- Affected methods: 5
- Warnings: none
- Duration: approximately 2.87 seconds

The changed method was exactly:

`com.acme.shop.PricingService#basePrice(int)`

The live affected-method list contained exactly the five expected methods:
1. `com.acme.shop.CartService#total(int)`
2. `com.acme.shop.PricingServiceTest#basePriceIsPositive()`
3. `com.acme.shop.CheckoutService#checkout(int)`
4. `com.acme.shop.CheckoutServiceTest#checkoutChargesForItems()`
5. `com.acme.shop.ReportService#dailyReport()`

Against this fixture, method-impact analysis had TP = 5, FP = 0, FN = 0, precision = 1.0 and recall = 1.0.

## Live test-selection result: limitation found

`GET /api/analyses/180003/test-impact` returned:

- `changedMethods`: 1
- `affectedTests`: 0
- `recommendedTests`: empty
- `candidateTests`: empty
- `unmappedTests`: empty
- `mode`: `SELECTIVE`

The fixture ground truth contains two expected test methods:
- `PricingServiceTest#basePriceIsPositive()`
- `CheckoutServiceTest#checkoutChargesForItems()`

Neither was selected by the live test-impact endpoint. Therefore live test selection did not match the fixture ground truth. Do not claim test-selection precision, recall, or safety from this run.

The endpoint also explicitly warns that static test selection cannot prove omitted tests are unaffected. Selective mode is not guaranteed safe.

## Limits of the evidence

- One small scenario with direct and transitive calls through fields; it does not cover every Java construct or repository shape.
- A perfect result on this fixture does not establish accuracy for arbitrary repositories.
- The live method-impact result is a real GitHub PR analysis; the local result is a separate controlled test.
- Live test selection is not validated as passing. The zero-test result above must remain visible in release documentation until investigated and retested.
