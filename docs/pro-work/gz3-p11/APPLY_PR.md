## Problem

An Apply callback retained from an earlier Saved action review could be rebound to the newer plan when the same dialog changed action or mode. The controlled mounted test reproduced this on Android 10: invoking the old A callback after selecting B changed the selected photo from full opacity to B's50%.

## Change

Key the Apply button by the exact reviewed plan. A new review gets its own button instance, so a retained old callback continues to carry its old plan and the existing host identity guard refuses it. The event, enabled condition, label, Save/Remove/Cancel controls and planner remain unchanged.

## Verification

Run[49179048101](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49179048101), attempt1, passed required JVM/build and the unchanged affected method on API29 andAPI35:1/1 each, zero failures/errors/skips. Tested app6c17853af3cfd1523b2e33653b907ba2c6b44692, check82f8cfec58252486085f1b6a09d8957fd915e37a. Signed input16704175722 and tier artifacts16703189494/16704185749 were independently reconciled through archive hashes/CRC, APK-v2 signatures/protected content/package, installs/heaps, raw starts/completions, JUnit and all required exits.

The populated two-photo journey rejects retained callbacks after A→B and Replace→Append while preserving work and the new review. Fresh B and Append each add exactly one history entry, preserving sibling mask/ownership, prior named work, action bytes and originals. Actual Undo/Redo, Save as, named reopen with a new workID and real PNG export/independent decode pass.

Originalrun49177638255's Android10 failure is preserved separately. Its Android15 job was still in checkout at the last23:43:00UTC read and has no Android result yet. The corrected pass does not rewrite that unfinished original outcome.

## Scope and carry

Only ProEffectActionDialog.kt and AndroidProEffectActionRouteTest.kt change. Exact composed candidatea10adf82c2a0b514040f73a5200286c2a080ad65, tree47d9651e47724b14326239381e51f56d1d49cd47, soleparentactual#421cb5c4c84407251349a07f36a32e5996ed453908e. Root and independent source review accounted for the full tested→main delta. Shared default SaveNameDialog validation is reached, but "Rebind prior copy" and "Rebind result" have identical valid ASCII behavior. Pro named reopen uses its native shelf; other changed production branches are unmounted. Preserve newer main files and review any later delta before submission.

This is deliberately retained actual semantics, not a reproduced physical-user gesture race or process-death test. Private runners/evidence stay off the PR. Sol alone owns Standard/integration; existing queue and handset/P09/Video/publication holds remain.

Astra explicitly transferred submission of this one PR to Sol in [7682833536](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7682833536). Astra owns eventual disposition of original run49177638255; Pro3's last request was23:43:00UTC. Refresh the base and relevant intervening changes before opening; retain the earlier queue priorities.
