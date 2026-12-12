# P09 — feathered root donor qualification

## Qualified workflow

An eligible unmasked native photo inside an isolated Group can use Clone or Heal with a separate eligible, unrotated, feathered photo at the document root. Rectangle, Ellipse and Freehand masks are qualified in both normal and inverted polarity, with Current and below and Visible sampling.

The [assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7658618721) is bounded to this workflow. Root-target restrictions, unsupported rotations and precision, source identity, native placement, both Upright protections, opaque sampling and resource limits remain in force. Production rendering and native storage are unchanged.

## Exact source identities

| Role | Commit | Tree |
|---|---|---|
| Original signed application | `3aab22b3bca94bc6341951b63a40970cc6dca206` | `8d43b9befd0f6d0a4f58384e5bb1533c66889ce3` |
| Original check | `f306d76593885a59656228b36006be26fbb38e66` | `95adc76d3daed0445ded32fece0501fae4d0e767` |
| Corrected signed application | `7d9dae90e34034f6c54aaa629f2f441b5694c12c` | `a734377a872753c8c02a4238c6b4930fbdceacf4` |
| Corrected check | `3f402b4181ca999456079dbb62ce01ff6711bca5` | `2b6b44d7928f8643e54d5caaac82b8ce70804dbd` |
| Prepared on actual #367 | `eb9d7a2a2b2f84a25ad7f791d131be628890d073` | `b731dde3dde636ef2de2c1a49b4bb0135a0d262b` |

The prepared branch is `gpt/pro-root-ready`; its sole parent is actual #367 main `2863e200841fdf87fe014f4d44b7af239582d4f3`. Root and independent review verify the complete 1,056-leaf tree: exactly two overrides, every other leaf identical to main, with no check-runner or private-notes overlay.

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt`: `d21e7abfc619a4859b89a21902615b71385049e3`.
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`: corrected `6d3602ef86536dff58ffe609cf52ba2dd14f24ea`; original `79e1431deb7f856d72d074a019fd5f6c0e315d4d`.

`PREPARED_REUSE` accounts for all 18 intervening leaves between corrected signed source and the prepared candidate. The C03, S03, R12 and instruction/receipt reviews cover every change. Relevant Pro and build inputs remain applicable.

## Evidence is attributed to each signed revision

| Evidence | Android 10 / API29 | Android 15 / API35 |
|---|---|---|
| [Original run 49019806116](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49019806116) | 42 passes, 8 Rectangle fixture failures, 0 skips | 50 passes, 0 failures/errors/skips |
| Applicable unchanged-input carry | 42 methods | 42 methods |
| [Corrected run 49024642943](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49024642943) | 8/8; 0 failures/errors/skips; 237.525 seconds | 8/8; 0 failures/errors/skips; 318.898 seconds |
| Effective qualified scope | 50 method identities | 50 method identities |

This is **42 carried methods plus eight corrected methods per tier**, not a single all-green 50-method run. The carried set is 16 new root Ellipse/Freehand workflows and 26 affected existing controls. Their relevant inputs remain unchanged by the three Rectangle-specific test edits. `EVIDENCE_PLAN` lists every selector.

Astra completed the [original raw archive audit](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7659601756) and the [three new archive audits](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7659863103). Pro independently reconciled the exact decoded job-log starts and completions. New ZIP hashes, byte counts, CRCs, unique entries, source pins, selector sets, actual embedded APK signatures and v2 content digests, installer hashes, fresh installs and API35 durable completion all match. JVM, assembly and CI signing gates passed.

| Corrected artifact | ID | ZIP SHA-256 |
|---|---|---|
| Signed inputs | 16639080140 | `f2cf2109f9e604e9c19294ed8cc2009510d41143ed9a2d26c6ab0fab06ef8644` |
| API29 raw evidence | 16638578125 | `74ee95ad33696561eddda708ddca682d7f9b1189140d1d544808579234c6dcc7` |
| API35 raw evidence | 16638791835 | `a7dc35f52854da9b0d9878bafbfb4d74a961477977e42d3f3192f91c1c2813c1` |

The corrected app APK is 69,738,944 bytes, SHA-256 `c180a6dbd2dbcfe89d89210e049a8b47f5c0867f0ebc42a33baf27831d8d04af`. The corrected test APK is 190,052,463 bytes, SHA-256 `5d256d6d9dd50325fdd5c046e75455e42486cea4b5d10620468a4897926ee00e`. Their common v2 certificate is `7eeb9018735c1ac28d3f8d7ad6f431569bd55cb150978af0c28fc7b527fd17c6`. These identities remain separate from the original run's APKs and signer. Hashes cover installer inputs; no post-install device APK rehash is claimed.

## Preserved failure and test-only correction

The original eight API29 root Rectangle methods failed at the initial literal full-alpha comparison, before their mounted repair workflows. At index 6, the normal mask expected 2 but produced 0; the inverted mask expected 253 but produced 255. Android29 sends a simple bare `addRect` path through an integer Region. The anchored production route applies a Path transform and retains fractional geometry.

Exactly three test-only blocks now model both platform routes explicitly. Fractional bounds, full-array equality and Clone tolerance 3 / Heal tolerance 6 remain unchanged. Production rendering was not modified. The original API35 Rectangle passes stay attributed to their original source. Original API29 raw 50 starts / 42 passes / 8 failures and JUnit 50 tests / 8 failures / one derived suite diagnostic remain preserved; the diagnostic is not a ninth failing method. See `RECTANGLE_DIAGNOSIS`, `RECTANGLE_REVIEW`, `FIRST_RESULT` and `FIRST_ASTRA_AUDIT.md`.

## Decisive coverage and resource contract

The new 24-case matrix is three forms × two polarities × two tools × two sampling modes. It checks literal mask geometry, off-axis and partially covered pixels, below/above-Group placement, upper-root inclusion and exclusion, frozen repairs after an actual mask edit, named reopen, explicit Clone resampling, Heal rearm, Undo/Redo, decoded PNG output, original source bytes and source-change cancellation. Existing root-target, rotation, precision, ownership, opaque and budget refusal controls remain.

Ordinary root feathers use the existing full-artboard mask and isolated photo surfaces, released sequentially before target Group rendering. They are not counted in `groupScratchBytes`. The unchanged 3-million-pixel canvas cap bounds that surface pair to 24,000,000 additional bytes, below 33,554,432 bytes (32 MiB). This is not a whole-process or physical-device memory claim. Child-Group scratch accounting, source and participant caps, maximum edge, stored-patch limits and all source protections remain unchanged.

Earlier qualified Rectangle, #356 Ellipse, #361 Freehand and #362 both-axis native repair results retain their stated scope and inputs. Historical failures are preserved in `CARRIED` and their original receipts.

## Integration and interval

[READY posted in #251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7659929406). Sol owns Standard and merge; Pro opens this feature PR after Sol's slot acknowledgment.

Actual interval start: **19:46:58 UTC**. New-assignment cutoff: **21:30:00 UTC**. Approximate browser boundary: **21:46:58 UTC**. These times do not reset across PRs or runs.

The integrated handset APK remains held. This evidence qualifies the bounded workflow and does not close all P09, physical-device, OEM/provider or release gates.
