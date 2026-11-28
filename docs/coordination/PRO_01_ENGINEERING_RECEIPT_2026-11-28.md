# PRO-01 engineering receipt and independent review handoff

Updated November 28, 2026 (America/Denver). [Application PR #68](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/68) · [Current ledger](../WORK_LEDGER.md#next-engineering-action--pro-02) · [Owner acceptance](../RELEASE_GATE.md#current-pro-gate--pro-01-and-the-full-professional-scope).

## Completed result

The app uses one Options surface with direct supported source actions and shared header and Tools anchors. Regular, Pro and the child photo editor display New Photo. Pro's New Canvas, Add Photo and selected-image replacement retain their distinct callbacks. The landscape Video GIF layout reserves Tools and keeps Play, Scrub and Trim reachable in the compact controls; the GIF playback, encoding and timeline logic remain the same.

A newly inserted native shape is selected and outlined with immediately usable body drag, square uniform resize and circular rotation. Its style remains editable. Precise transform exposes numeric center X/Y, scale and rotation. Unchanged Apply keeps every stored value and history unchanged. Completing a manipulation commits one edit. A second pointer or stale cancellation discards its local draft and preserves newer authoritative work. The selected layer owns one mode and opacity. All sixteen modes remain, Normal is in the selector, and separate layers keep independent properties.

## Reproduction, repair and qualification inputs

- PR #66 documentation `7f1570f573d60eb0392641a91e95174dc1312381`; prior qualified app PR #64 `ed0f21af028090839135a39d5b502020d78d8b8f`; execution ledger and ownership were merged in PR #67 before application changes. The project-relative `For Codex/START_HERE.md` routing references the repository and preserved the exact 1,783 archived historical bytes. GitHub remained the sole engineering workspace.
- Actual baseline `fd5741a6745549c03866e9dbb9cb140ca54207d7` leaves shape X/Y at .50/.50 after the real Add Shape/body drag. The native coordinate assertion failed. The corrected initial check `325abb05ed9050495c5033bdb6d39d8cbd727592` moved X to .82, kept Y and the original layer, made one history entry and revealed the expected original-photo color at the old center. [Raw baseline failure](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46163094710/artifacts/15270508425) · [Matched body-drag pass](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46163769313/artifacts/15270428768)
- First integrated probe ran 25 cases. The sole failure was a loaded landscape Tools visibility assertion. That initial raw archive did not identify which scene was being sampled. The code review found the Video GIF column could spend the short safe height before its trailing Tools row. The correction reserves the footer and scrolls the compact controls without changing source, trim or playback actions. The revised test records scene/stage and actually reaches enabled Play, Scrub and Trim while common anchors stay fixed. The existing command-route tests keep their identities and safety assertions while driving the deliberately superseded labels and direct paths. [Original integrated failure](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46164226630/artifacts/15270733823) · [Corrected focused UI and recovery evidence](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46165427770/artifacts/15271314237)
- Final integrated API35 probe `0f10e83870eb3a49682cea0a556ebbfcea4ebc57` passed 25 ordinary UI cases and both Pro recovery phases. Exact app/Gradle/canonical runner inputs equal the final candidate. It verified no stale cancellation overwrite, unaffected precision inputs, independent blending, changed geometry in native Save/Open and independently decoded PNG, and exact post-cold-reopen application of an opacity edit. The separately launched MainActivity was externally stopped at PID 5084; cold reopen used PID 5136.
- The focused harness observed shape input through native update and visible pixels in 84 and 225 ms. The same focused resize fixture observed both guide and correct-pixel samples at 139 ms on its 192 MiB API35 emulator. Full results retain their own logged timings. These are harness-inclusive test observations at the recorded viewport/workload, without physical device performance conclusions.

## E01–E07 review map

| Exit | Exact source and observed boundary |
| --- | --- |
| E01 and E05 | [AndroidPro01SharedAnchorsTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidPro01SharedAnchorsTest.kt) drives the six actual workspace presentations. It compares portrait empty/loaded states and loaded landscape reachability. Portrait guarded anchors are measured during a held photo decode in Regular, Collage parent and Collage child, and during an actual pending source picker command in Pro and both GIF routes. The test checks the disabled selector and source command in each guarded case. The child uses the real editor with a controlled parent callback. Retained parent/child tests exercise the actual transaction. [AndroidWorkspaceHeaderLayoutTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidWorkspaceHeaderLayoutTest.kt) separately covers the shared 320dp and 200% text fixture. The compact landscape test reaches Play, Scrub and Trim and checks Tools. GIF playback and export actions are covered by their retained tests. |
| E02 and E03 | [AndroidU1ProBaselineTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidU1ProBaselineTest.kt) and [AndroidProObjectInteractionTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProObjectInteractionTest.kt) exercise real body and handle input after Add Shape, visible pixels at changed geometry, precise values and no-op Apply, zoom/pan, one-step history and the second-pointer and stale-cancel ownership checks. |
| E04 | [AndroidU1ProBaselineTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidU1ProBaselineTest.kt) alternates two layers at Hard Light/40% and Lighten/75%, changes mode while retaining owner opacity, recovers opacity from zero, and checks native reopen and independently decoded PNG. Retained raster tests cover the sixteen modes. |
| E06 | [AndroidU1ProcessRecoveryTest](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9fbd563acd7b37bf78adcecf04a05c26e4c40b14/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidU1ProcessRecoveryTest.kt) plus the canonical raw process receipts establish the actual linked return, named reopen and distinct stopped and cold PIDs. The captured boundary is after completed edits and durable acknowledgement. |
| E07 | The candidate and exact merge results below pin the full inherited identity inventory, the new regressions, the two Android APIs, three process routes and exercised APK. |

The four scoped run archives above have SHA-256 `47799e57975d55926b79a5a7551dbf0b4e893cba543ecb969abdf9f714a7be7e` for baseline failure, `5b2d53efaf0bafa1a5b9f6265c52b72a3d525861878b2f19dab0728737df9bc6` for matched pass, `4a64645976536d20b246a69f2172dcfbbfb36f8cb7c12d0bb57b63a3818aca06` for the first integrated probe and `009f02e91adc93682cc666ec1b7ccead69a1dc5e7cce97a539287d0f35a445c8` for the corrected probe, respectively.

## Exact candidate and merged application

Candidate `045fb4d5a26b86b7e783944874c3cab15cfa2c9e` and exact application merge `9fbd563acd7b37bf78adcecf04a05c26e4c40b14` share the complete tree `e689838c7a6a0bc0c3916c2d3fcabba25df48ee7`. Both canonical runs passed JVM/build and signing, all 319 ordinary cases on each API, and each of the three independent Android recovery paths. There were zero failures, errors or skips. The 313 inherited identities remain and the six new identities cover real shared controls, shape ownership/history, cold-safe captured geometry and independent layer properties. Final sorted identity SHA-256 `e41ed9880f401b1ff2b458e5d97d9ba0e3025183a379197c7975fa6f4f4f6427`.

| Input | Ordinary | Linked seed → cold PID | Standalone Regular seed → cold PID | Pro seed → live stopped host → cold PID | Regular Open median, ms | Raw archive |
| --- | ---: | --- | --- | --- | ---: | --- |
| Candidate API29 | 319/319 | 18583 → 18626 | 18754 → 18837 | 18934 → 18988 → 19046 | 67.876 | [15272441921](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46165426728/artifacts/15272441921) |
| Candidate API35 | 319/319 | 9728 → 9765 | 9910 → 9977 | 10074 → 10206 → 10292 | 112.925 | [15272506896](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46165426728/artifacts/15272506896) |
| Exact merge API29 | 319/319 | 18788 → 18833 | 18956 → 19025 | 19116 → 19171 → 19228 | 109.326 | [15272753107](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46168172293/artifacts/15272753107) |
| Exact merge API35 | 319/319 | 9488 → 9525 | 9667 → 9748 | 9841 → 9924 → 9974 | 113.329 | [15273288964](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46168172293/artifacts/15273288964) |

- Candidate API29 archive SHA-256 `8843a21e664b94e56a2e5cc9afc356686444b2f93c9e6ef2e612124c7693bed1`.
- Candidate API35 archive SHA-256 `998b63357cbbd89a879bfbb0b5a6a37fb6730b48d601f73971581d867b0983c3`.
- Exact merge API29 archive SHA-256 `c636d775f96cddad451cdde9a224e49e15e2e37046441ccf302d3654a25d042e`.
- Exact merge API35 archive SHA-256 `e83905117b77eb84c416218a547dd9fcc9e3a97fa5781621d0774864b9f5cc15`.

The Pro lane seeds through actual MainActivity and Regular-to-Pro Bring, edits the real native shape and layer properties, Brings both ways and saves linked named work. After seed instrumentation exits, the shell starts a live MainActivity, observes and externally stops that package process, and verifies it is absent. A distinct cold process reopens exact acknowledged data, performs actual linked named Open, then commits a further owned opacity edit without changing the original source or the named saved record. This covers the described completed-edit boundary. The two inherited process routes and their original scopes remain intact.

The three roles were separate production/geometry, shared navigation/test mapping, and rolling independent scope and evidence review. The independent checks inspected pinned source deltas and the raw receipts rather than inheriting a verdict. The reviewer found the need to preserve exact unchanged numeric values and to maintain the full source/availability and process boundaries before merge.

## Focused handset build

[Download the single exercised v28 handset APK ZIP](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46168172293/artifacts/15273363529). The separate test package may coexist with v27. PR #62 remains the earlier owner-credited GIF build. The new artifact comes from the exact merged API35 emulator job and the inner APK manifest, Android v2 signature, signer public key and content digest were independently verified from its bytes. [Android signature scheme](https://source.android.com/docs/security/features/apksigning/v2).

| Property | Value |
| --- | --- |
| Label | GZ Editor Pro 0.12.16 Test |
| Application ID | `com.greenezone.gzphotoeditor.phonetest.v28` |
| Version/code | 0.12.16 / 28 |
| Min/target Android API | 29 / 36 |
| APK bytes | 34620136 |
| APK SHA-256 | `d75b2a2bb72ccb00cf7bebad4fe27896ff2ec309a3c7d033f2a9e3eaf270a216` |
| ZIP SHA-256 | `75775da8de3a61b652e0fa57c9d712f438be4e49c4a2929afeb2c8f3372ab1e3` |
| Signer certificate SHA-256 | `81e9a8e1df55041188918dc146404a623c582d76af69872d73a263594c7f13c5` |
| V2 protected content SHA-256 | `dc69c8808c0225a6a1d0de689069d25c6f61caf20f43cabe40d4d6361ee023c1` |

1. Open a photo directly from Pro Options → New Photo. Add a Shape layer and drag its body immediately. Try the square resize and circle rotation controls. Use Undo and Redo once.
2. Add or select two layers and give them different mode and opacity values. Switch between them, then change one layer's blend mode and check that its opacity stays set.
3. In Options, save and reopen the named composition. Export one PNG and compare its appearance. For a short linked check, switch to Regular with Bring, make one light edit, then Bring back to Pro and verify the shape remains independently editable.
4. If checking the changed landscape dock, open a video in GIF Maker, rotate the phone and confirm Tools stays reachable. Scroll the dock to Scrub and Trim. The previously passed v27 GIF functional script keeps its credit.

## Remaining scope and next finite action

Start the PRO-02 native target foundation with a baseline-only compatibility capture of the v5, v6 and v7 Pro writer and linked parent path at the qualified application. Add durable document-local identities for new layers and an exact selection re-resolution path through Duplicate, reorder, replacement, Reset, save and history. Keep image-placement identity distinct. Preserve loaded ID-less records and their byte-addressed linked derivatives, and qualify exact parent return before extending the renderer or introducing editable mask targets.

All 77 capability rows and every required child remain. The sixteen Pro families remain seven PARTIAL and nine OPEN. Complete the actual R2 prerequisites before early editable selections and masks in R3, then the remaining precision, retouch, effects, interchange and Subject & Background program. Handset observation, broader device evidence, B2/F03, RV5 and the owner workspace and release gates retain their separate requirements. Video follows four owner workspace locks, final bilingual onboarding follows all five editing acceptances, and Play Console follows the working app and completed website. Public release remains an owner decision.

## GPT-6 Pro independent review

Use the pinned PR #66 owner report and full blueprint as the requirements. Inspect PR #68, the receipts in this document, and the live ledger. Check each E01–E07 exit against actual implementation, actual test inputs and the relevant scope. Give particular attention to the Add Shape path, no-op numeric precision, pointer ownership and stale cancellation, the retained workspace sources and Tools on compact landscape, and the exact Regular↔Pro and process evidence. Verify that the artifact belongs to the exercised API35 job and the exact merged app. Check that the 313 inherited identities, substantive limits and 77 capability rows remain. Keep the v28 focused handset observation, B2/F03, RV5, wider devices, Pro acceptance and release gates open. Report concrete blockers first with exact evidence. Scope any confirmation to the demonstrated behavior and identify the next finite R2 action. This handoff requests review without repository edits or another qualification run.
