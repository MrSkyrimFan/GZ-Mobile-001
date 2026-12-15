# S03 | completed and interrupted Pro recovery

[READY](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7748175561) · [Astra review](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7747630418) · [Sol review](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7747683177) · [Run 49631791813/1](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49631791813) · [Source and limits](PREFLIGHT.md) · [Original mixed evidence](../gz3-s03/REPORT.md)

## Signed inputs

[Application 45735b14](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/45735b14a29b6b7ea40fb2f271d2f2ca7078c9b3) supplied the six changes over #443. The [check-only commit](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/61a3f018053958f5af2ddba46375a94246c10e99) supplied eight runner files. [RUN.json](RUN.json) binds the original push, tree, jobs and archive digests to [CHECK.json](CHECK.json). Input 16924850756 passed the unfiltered JVM and both assemblies in 7m07s. [INPUTS.json](INPUTS.json) records actual verified v2 signatures, manifest identities, common certificate and public key and the 11 RAW fixture hashes.

| Object | SHA-256 |
| --- | --- |
| App | 27149da0c47776e9151986e87f0d60620d40b98ee2c23e232503550c4ad350fa |
| Test | a4e1bf36b2d28d44af5e339349978f4278a9a1948e302ab1025348ae330eb044 |
| Certificate | e99be6c0555cc3d28c68289a0a53e2b924205a413da7f408469b275365ca1905 |
| Public key | 7dd717f9f58b498cfc6a106339ab085dcac54e792d8b3046487815c245b1c950 |

## Observations and attribution

| Original archive | Process sequence | Result |
| --- | --- | --- |
| [16923008493, Android 10](context29/RECEIPT.json) | Seed 8284, resumed host stopped 8419, fresh 8498 | Strength 2/2, seed 1/1, reopen 1/1. Restored acknowledged 12, final 14 |
| [16924098830, Android 15](context35/RECEIPT.json) | Seed 4718, resumed host stopped 4974, fresh 5052 | Strength 2/2, seed 1/1, reopen 1/1. Restored acknowledged 12, final 14 |
| [16922763817, Android 10](publish29/RECEIPT.json) | Held and stopped 8078, fresh 8262 | FIRST B revision 2, zero normal seed completions, rollback A revision 1, final 3 |
| [16921192030, Android 15](../gz3-s03/publish35/RECEIPT.json) | Held and stopped 3437, fresh 4056 | Earlier original pass with identical application and first-publication fixture. FIRST B revision 2, zero normal seed completions, rollback A revision 1, final 3 |

Both Strength methods passed once on each tier with expected prior Layers context and post-Apply Retouch nulls, exact session and history, selected frozen donor edits, Undo/Redo, named and pixel comparisons. The Heal method also exercises changed-source rejection and recovery. The previous two failed jobs stay failed, including the truncated Clone/Match messages. The new assertions directly observed both completed workflows. The previous four ordinary passes per tier stay with [their source](../gz3-s03/PREFLIGHT.md), including the view-only A to B to A ordering case, fallback, Clone Refresh and canceled inline Save.

The completed process pair proved fresh restoration of the selected Group, first edit without reselection, Undo, PNG and originals. The separate interrupted protocol examined the verified pending candidate before rollback. It required the very first eligible same-root write to be complete B. The seed was stopped externally during that write and did not complete a test normally. The fresh host checked custody, exact A rollback, editable Group, Undo, output, named work and originals. The rejected log stream from the first Android 10 attempt is retained. The corrected attempt observed the same 68 old tagged records. Every one matched the held seed and PID before the unique marker. Only one fresh proof followed the marker, with the exact PID between test start and finish. The two completed reopens had no pre-marker residue.

## Reproduction and limits

Place the original ZIP files beside VERIFY.py under input.zip, context29.zip, context35.zip and publish29.zip. Run python3 VERIFY.py. This verifies the named evidence, including package, signer, raw and JUnit cases, required exits, phase arguments, chronology, device bounds, SHA-256 and emitter identity. LOG files are selected exact log lines with the full decoded job log digest. PHASES.json includes original tagged raw proof, selected timed lines, owner and chronology records. The earlier API 35 publication is independently verifiable in the original evidence folder. Neither APK nor any check-only script belongs in the product carry.

The result supports the scoped Pro correction only. Other roots and interruption schedules, physical devices, accessibility and handset or release qualification remain open. Preserve 7712964737 pending verified integration and all earlier limitations.
