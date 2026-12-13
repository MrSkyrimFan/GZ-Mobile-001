# P05/P10 READY — independent brush opacity on an isolated Group effect mask

## Current status

**PR #381 is merged and exact.** Actual main df1fc24d0fc5e905ad4142edaa209e25dd1a1fb5, tree ea38e27903dcbbb0791fab8b32b0a6af50e3c82d, ordered parents4dad460a62e1dbad6f82c7d68390febb6b6a67fd and2d28ccde1bc6278d2146378b76e5d933bbd41485. Sol receipt7662722146 owns Standard49044288767 and actual merge verification; root bound actual main to the exact prepared tree without reading Sol's CI.

- Prepared ref: `gpt/pro-fx-opacity-current`.
- Prepared head: `2d28ccde1bc6278d2146378b76e5d933bbd41485`.
- Prepared tree: `ea38e27903dcbbb0791fab8b32b0a6af50e3c82d`.
- Sole parent / actual current main: `4dad460a62e1dbad6f82c7d68390febb6b6a67fd` (#380).
- Actual base tree: `92455062780180ffde8ff7ca9b828cf876871ebd`.
- Exact 13 claimed Pro source/test leaves verified against the qualified inputs in CURRENT_CANDIDATE.json.
- Corrected signed application: `9bef743b42576e27b4309bcf64dda587226ec2d2`, tree `015b0a8d935b48958df4c2fa9abdecc11538c8c1`.
- Corrected verification wrapper: `66a33cafc0a53d986b218e7b6808b63b3c6ac59d`, tree `7e514695df8f6b7a0c2c774c4a0aa97e73241817`.

The prepared revision is a reviewed current-base overlay, not an APK built from that integration tree. Sol alone owns Standard and actual merge. Lance owns acceptance. **Handset APK HELD.**

## Delivered behavior and boundaries

The Group effect mask panel exposes brush opacity and captures that value unchanged into one stroke on the selected effect. A nullable effect-owner marker authorizes reduced-opacity coverage only for that exact effect. Model validation, effect ownership, tree validation, editable setter, renderer reader and native codec enforce it. Whole-Group composition masks remain unmarked and require 100% stroke opacity.

Native version141 / inner Group mask wire10 persist the exact effect owner. Unmarked legacy encodings retain their previous versions and bytes. Imported pixel bases and canvas-extent forms remain outside this Group effect-mask contract. Existing placement, precision, source, point/stroke/dab, render and memory limits remain unchanged.

Continuous coverage mixes once at brush opacity. Flow accumulates its own deposits before opacity; Partial remains an independent target coverage. Existing coverage and pressure/replay kernels are unchanged.

## Decisive mounted proof

The actual two-effect Group workflow completed on API29 and API35. It proves:

- One retraced Continuous stroke at40% opacity: coverage153 and independent RGB115; one stroke, one Undo checkpoint, exact Undo/Redo.
- A single Build up dab at Flow50 and opacity40: coverage204, RGB89, distinct from both full-strength and repeated Flow.
- Partial target64 at opacity40: coverage179, RGB102.
- Correct selected-effect ownership and stale opacity/Remove callback refusal after selecting the other effect.
- Independent other-effect brush state, unchanged effect order/settings, Group opacity and composition mask, children, sibling and original source bytes.
- Named save/reopen at native141, preview/native output checks and independently decoded PNG equality, including Group alpha/transparent areas.

The new codec/render controls independently exercise native/owner/version/whole-Group refusals, legacy byte compatibility, cropped artboard origin, independent Group alpha and existing point/dab limits. Retained Photo and whole-Group Flow controls also passed.

## Exact signed evidence — keep the two inputs separate

| Source | API29 | API35 |
|---|---|---|
| Original run49041086525, appd7ad2225dd19e6a5f4600dbb5fb7fe063824a6b6 | Nine controls passed; mounted initial-visibility failure preserved | Nine controls passed; same initial-visibility failure preserved |
| Corrected run49042515729, app9bef743b42576e27b4309bcf64dda587226ec2d2 | Exact mounted method1/1,22.427s,0fail/error/skip | Exact mounted method1/1,47.568s,0fail/error/skip |

**Ten distinct methods per API across two signed inputs. There was no single green ten-method suite.**

Original input job150847398678 / artifact16645597168:
archive SHA-256 `0108724f562506872236e3faf6d8ee90acfd219ca4654766085ecd7a4b7f385e`.
Original API29 job150849125543 / artifact16645362322 and API35 job150849125523 / artifact16645666387 are preserved in FAIL_API29.json and FAIL_API35.json.

Corrected input job150852043320 / artifact16646455168:
archive SHA-256 `d15fb6cb0ba2b63ac0faa6f1830d1ace375c56ef00c553a287d4d756eb1e89f3`.
Corrected API29 job150854124781 / artifact16645663757:
archive SHA-256 `db91736e0881c76002a02ab31f336ef18e1814a38f54459c431f5b94e5aff242`.
Corrected API35 job150854124733 / artifact16646361522:
archive SHA-256 `63ca5ea55e69a52dc733a3af826a4381bcdf68320411c56797de839f1ded3504`.

Both required JVM/build/signing gates passed. Root verified each downloaded archive once, exact application/check/tree pins and selectors, app/test hashes, binary manifest package names, matching certificates, v2 signed-data signatures and complete chunked APK content digests. The corrected app's content digest is identical to the original app's; only the fixture and signing input differ.

Each corrected tier has one exact raw start and successful completion, `OK (1 test)`, JUnit1/0/0/0 and required launcher/capture/guest exits0. API35 durable guest terminal is0. Fresh install/package/readiness receipts, signed identities, raw/JUnit and critical witness hashes/text are in FIX_PROOF.json. API29 heap256m and API35 heap192m routes/ceilings remain unchanged.

Evidence limit: installed `/data/app` APK bytes were not independently pulled/hashed. The downloaded signed pair, successful fresh installs, package/readiness/source witnesses and CI gates were verified. No physical-device, performance or release-quality claim follows.

## Original failure and bounded correction

Both originals had raw10 starts/9passes/one failure; XML10 tests/1failure/1converter error/0skip. Durations23.844s/31.409s. Initial Continuous at ProGroupFilterUiTest.kt:200 failed through tag helper387 because a horizontal choice row was vertically clipped, before any new opacity stroke. No partial mounted-workflow credit is claimed.

Failure report7662232920 and full diagnosis/retry plan7662286020 preceded correction and retry. Only the fixture helper changed: bring the Flow/effect-instance horizontal parent row into the vertical deck first, then retain child scrolling, displayed/enabled assertions and the real touch click. The same-family mask fixture already uses this protocol. No product code, expected pixel, test assertion, history/stale-owner/reopen/export check, cleanup or deadline changed.

Independent source/wrapper review cleared the one-helper correction and one106-character selector per API. Only the failed mounted method was replayed; nine passing controls per API remain credited to their original run. Final preflight7662321976 preceded accepted retry49042515729. Six runner script blobs/modes were unchanged. No duplicate dispatch occurred.

## Current-base and shared-boundary preparation

Actual #379 and #380 were reconciled, including ordered parents and exact trees. The independent proposed-#380 source review was bound to actual main4dad460a62e1dbad6f82c7d68390febb6b6a67fd and Sol receipt7662403811. Sol shared-caller review7662195234 applies.

All13 Pro base leaves remained unchanged since original #378. R08 Edge lightening is neutral in these fixtures and preserves their existing recipe/render path. S01 adds optional proof to the Regular component; Pro document/history references, ProStore delegation, typed guards and budgets remain unchanged. Its standalone Regular alias recovery does not enter these directly mounted Pro fixtures. NativeWorkStore, ProPrecisionBridge, ProRaster, ProWorkspaceScreen and retained regression fixtures are unchanged.

Prepared compare verifies exactly13 Pro leaves and all qualified source/test blob IDs. No canonical/shared/verification/notes file enters this product candidate.

## Custody, prior work and next safe action

Authorized successor handoff7661925326; acknowledgment7661942902; path claim7661966809. Actual delivery2026-12-12T23:23:44Z; intake cutoff2026-12-13T01:15:00Z or earlier owner instruction. The predecessor's acknowledged P05/P10 attempt had no later identified candidate/run in the one-time inventory. Unknown transient state remains unknown; no identified rejected operation was repeated.

P11 #377 is integrated at59bab3c2000c662b0d8518515ce20bccb13c47e0/tree63052d8b88358f61f1b3546130b5753ed5064a94, Standard49038243395. Preserve seven distinct methods per API across five controls from failed49034615108, wire49035499516 and corrected Group workflow49036556598. [Original P11 records](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/14d90c03face495f761e8d6e56d335c4d519f6dc/docs/pro-work/p11-group-look) retain failures and converter errors; their old pending-integration status is superseded by Sol's actual merge receipt.

G01 #372 remains integrated at24770a3fbdd1cd33a81b4501d5d3e6fba7900423 with its bounded18/18 per API in49030227756. [G01 records](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/01f58897137afaf4125878c223e9bf536733bfe9/docs/pro-work/g01-decode) do not claim positive physical Main10/HDR or performance. P09 #368 actual merge50186487ff7a4bdc1620b80061841ed04b28c736 retains its prior Group-target scope only.

Completed: READY7662555442, Sol slot acknowledgment7662570551, fresh full-board/open-PR/main/head check, and own PR381. Sol owns Standard and actual merge. No waiting indefinitely for integration.

After this durable A handoff, B may be claimed separately while intake remains open: feathered root donor, unmasked native-grid root target and an independent isolated Group, with the exact constraints in Astra's successor handoff. It has not yet been started in this record.

STATE.json is current. INPUTS.json and FIX_INPUTS.json preserve their pre-dispatch snapshots. PROOF/FAIL records describe the original run; FIX_PROOF describes the corrected run. Private source, verification and notes refs remain separate. Handset held.

## Integrated checkpoint

Sol verified #381 actual merge df1fc24d0fc5e905ad4142edaa209e25dd1a1fb5 / tree ea38e27903dcbbb0791fab8b32b0a6af50e3c82d in7662722146. Its ordered parents match current-base preparation and all13 Pro leaves. Standard49044288767 belongs to Sol; root did not read its run/artifacts. Original nine controls per API and corrected mounted method per API stay credited to their separate sources, with failures preserved. B claim7662639135 is separate and its two paths do not overlap A. Handset held.

## Interval closing pointers
B merged exactly in PR #383 at045f18687610bbf79a8867421ad02c7a6b894199, with original run49045707124 preserving5/5 each API. C Ellipse/Freehand qualified10/10 each API in49048337400 and is submitted as PR #385, exact head33d069f47f52a4b64def786fe91df1fc626f443b, after Sol slot7663462297 and full884-comment board/open-PR/main/head check. Sol owns pending Standard/merge; no C merge is claimed. Follow gpt/pro-root-shapes-notes/docs/pro-work/root-shapes/ for the final continuation. Intake closed01:15UTC; all helpers and Pro polling stopped after the current handoff. A's separate original failure and corrected receipt remain unchanged. Handset HELD.
