# Phase 9: public webhook delivery checklist

Mark a PASS only with the evidence in the right column. A locally signed request (as in Phase 8) does not count.

| # | Check | Evidence to keep |
|---|---|---|
| 1 | Tunnel or proxy URL reachable from outside | `public-webhook.ps1 -Action tunnel` prints `PASS reachable from the internet` |
| 2 | GitHub ping delivered | Recent Deliveries: event `ping`, response 200 `pong`; copy the delivery GUID |
| 3 | Real push delivered | commit and push to the test repo; Recent Deliveries: event `push`, response 202; delivery GUID |
| 4 | Real pull request delivered | open a PR; event `pull_request`, response 202; delivery GUID |
| 5 | HMAC accepted | the 202 above (a wrong secret gives 401) |
| 6 | Delivery id recorded | `public-webhook.ps1 -Action check -DeliveryId <GUID>` shows an analysis with that `deliveryId` |
| 7 | Final status | the same record reaches `COMPLETED` (or a classified `FAILED`) |
| 8 | Redelivery | GitHub "Redeliver": same delivery id is not analysed twice (idempotent) |

Save the screenshots or JSON of the Recent Deliveries entries and the `check` output next to the completion report.
