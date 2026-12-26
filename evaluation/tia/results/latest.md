| Project | Scenario | Tests | Truth | Selective sel/TP/FP/FN | Conservative sel/TP/FP/FN | Wrong HIGH | Wrong MEDIUM | ms |
|---|---|---|---|---|---|---|---|---|
| basic-layers | leaf-repository | 13 | 6 | 6/6/0/0 | 12/6/6/0 | 0 | 0 | 231 |
| basic-layers | middle-service | 13 | 3 | 3/3/0/0 | 8/3/5/0 | 0 | 0 | 522 |
| basic-layers | top-controller | 13 | 1 | 1/1/0/0 | 2/1/1/0 | 0 | 0 | 513 |
| basic-layers | unreferenced-method | 13 | 0 | 0/0/0/0 | 3/0/3/0 | 0 | 0 | 198 |
| basic-layers | two-changes | 13 | 4 | 4/4/0/0 | 8/4/4/0 | 0 | 0 | 768 |
| dispatch-traps | circle-area | 8 | 1 | 2/1/1/0 | 5/1/4/0 | 0 | 1 | 26 |
| dispatch-traps | square-area | 8 | 2 | 4/2/2/0 | 4/2/2/0 | 1 | 1 | 29 |
| dispatch-traps | slow-branch | 8 | 1 | 2/1/1/0 | 4/1/3/0 | 1 | 0 | 25 |
| dispatch-traps | reflective-hook | 8 | 1 | 0/0/0/1 | 2/1/1/0 | 0 | 0 | 23 |
| dispatch-traps | unrelated | 8 | 1 | 1/1/0/0 | 1/1/0/0 | 0 | 0 | 24 |
| junit4-legacy | deposit | 6 | 5 | 5/5/0/0 | 5/5/0/0 | 0 | 0 | 41 |
| junit4-legacy | balance | 6 | 4 | 4/4/0/0 | 6/4/2/0 | 0 | 0 | 36 |
| junit4-legacy | ledger-size | 6 | 2 | 2/2/0/0 | 2/2/0/0 | 0 | 0 | 35 |
| junit4-legacy | interest | 6 | 1 | 1/1/0/0 | 1/1/0/0 | 0 | 0 | 31 |
| lifecycle-fixtures | config-via-db | 8 | 4 | 4/4/0/0 | 4/4/0/0 | 0 | 0 | 40 |
| lifecycle-fixtures | cache-clear | 8 | 2 | 2/2/0/0 | 2/2/0/0 | 0 | 0 | 38 |
| lifecycle-fixtures | cache-size | 8 | 2 | 2/2/0/0 | 2/2/0/0 | 0 | 0 | 28 |
| lifecycle-fixtures | db-query | 8 | 3 | 3/3/0/0 | 3/3/0/0 | 0 | 0 | 27 |
| lifecycle-fixtures | audit-log | 8 | 2 | 2/2/0/0 | 2/2/0/0 | 0 | 0 | 26 |

**Selective** precision 91.7%, recall 97.8%, F1 94.6%, mean reduction 69.3% (44 TP, 4 FP, 1 FN)

**Conservative** precision 59.2%, recall 100.0%, F1 74.4%, mean reduction 55.3% (45 TP, 31 FP, 0 FN)
