# Java impact-quality scenario

`base/` and `head/` are two versions of a small shop project. The only code change is the body of
`PricingService.basePrice(int)`. `ground-truth.txt` was written by reading both trees, before running the analysis.

* Automated: `ImpactQualityScenarioTest` builds a real git repository with these two trees as two commits, runs
  `CommitImpactService`, and computes precision and recall against `ground-truth.txt`.
* Live: push `base/` as one commit and `head/` as the next commit to a dedicated test repository (see
  `docs/phase-9-java-impact-analysis.md`), let GitHub deliver the webhook, and compare the analysis record with the
  same ground truth. That live run has not been done.
