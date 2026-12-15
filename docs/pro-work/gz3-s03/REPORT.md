# Pro recovery on 3741418d | mixed original receipts

[Run 49625668546, attempt 1](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49625668546) failed. See [source and scope](PREFLIGHT.md), [first report](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7747308371), [terminal decision](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7747364832) and [review](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7747399680). This record preserves original successes and failures. No aggregate pass or release follows.

The build, JVM and both assemblies passed. [Input 16922170556](INPUTS.json) has one verified v2 signer on both packages, matched certificate and public key, correct package and version, actual SHA-256 pair 4e3eebeeefb32aa6850f1505539501303eb9f141f362cc6621f56031448b85ed and 3c17131d70c5fafc97401e359601e584e9482f5e2a2a27f3bebbb0d66ca8ea80. All eleven packaged RAW hashes matched the pinned list. All four jobs used this pair.

| Case | Archive | Observed boundary |
| --- | --- | --- |
| [API 29 completed](context29/RECEIPT.json) | 16920743390 | Four method passes, two Strength failures, no external completed phases |
| [API 35 completed](context35/RECEIPT.json) | 16920683624 | Same four passes and two failures, no external completed phases |
| [API 29 interrupted](publish29/RECEIPT.json) | 16919908935 | FIRST B held, external stop and successful fresh raw and JUnit, post-reopen receipt rejected |
| [API 35 interrupted](publish35/RECEIPT.json) | 16921192030 | Complete protocol passed including FIRST B, expected interruption, exact rollback and fresh edit |

## Completed-state observations

On each tier verifyProContext, invalidTargetsFallBackWithoutChangingNamedWork, Clone Refresh and canceled inline Save each started once and returned 0 with matching JUnit cases. This covers the held Layers B write during the live return to Mask A and the separate named A acknowledgment while B stays live. These are method observations within a failed job. Both Strength methods returned -2. Each JUnit suite records two failures and an additional missing-success-summary error. Ordinary launcher, capture and guest exit proof were zero, with durable terminal zero on API 35. Each wrapper returned 1. Neither completed seed nor live-host stop nor fresh completed reopen ran.

Heal failed in awaitStrength at line 345 after Retouch Apply. The complete observed session matches the prior expectation with only the old Layers context and its document absent. The old view belongs to the previous edit. Retouch cannot create a new settled view and the new document and revision cannot inherit the old one. Clone/Match printed the same old expected view. Only the first 5,612 and 5,500 characters of the actual payload are available on 29 and 35 respectively. Both prefixes match that prediction, but the missing tails prevent a full diagnosis. The fixture must check prior identity and both nulls separately and retain complete session comparison.

## First publication

Both seeds observed the first eligible same-root candidate B and interrupted one live invocation with one start, zero normal completions and a process-crashed interruption after the external stop. The interrupted seed is never a passed JUnit test. API 35 stopped PID 3437 and reopened in 4056. Its proof links saved A revision 1, candidate B 2, restored A 1 and final 3. It checks pre-recovery custody, unselected first edit on the restored Group, Undo, PNG, named source and originals. No generic process death or all-root recovery claim follows.

API 29 stopped PID 7817 and reopened in 8209. The raw test and JUnit passed, and the emitted result names the exact root and held proof. The post-reopen collector rejected a mixed stream despite a zero log-clear exit. All 67 old chunks plus one held marker matched the original seed sequence, emitted by 7817. The single new proof came from 8209. No aggregate was created. Preserve wrapper exit 1. Neither the raw fresh result nor analysis of these old rows changes the failed verdict. The proposed correction adds a pre-launch device boundary and checks emitter identity and uniqueness.

## Checking the record

RUN.json holds the exact run, job and archive digests. LOG files contain selected exact lines with a digest of the original complete decoded job log. RAW, JUNIT, SEED and REOPEN files contain the actual indicated archive entries where reached. Supply the five original archives beside VERIFY.py as input.zip, context29.zip, context35.zip, publish29.zip and publish35.zip, then run python3 VERIFY.py. Successful verification here reproduces the recorded mixed outcome. It cannot grant a new pass. Preserve 7712964737 and the prior failures listed in CHECK.json.
