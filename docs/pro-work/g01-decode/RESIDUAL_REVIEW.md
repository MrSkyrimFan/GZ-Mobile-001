# Remaining G01 evidence decision

Assignment: [Astra 7660806660](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7660806660). Read-only review of actual #371 `34c3c10a7af780b7f19be72acb4f0b93bd9a120b` plus qualified #372 `755a6e3bb30d83499170b4cd67ba17b8ddf6c9aa`. The three independent parts used existing code and repository receipts, without CI queries, downloads or reruns.

## Decision

No remaining application defect or missing decisive emulator reference was established for the declared neutral intake, VFR/B-frame timing, combined rotation plus pixel aspect, or HDR admission/fallback policy. After #372's actual merge is verified, the evidence supports moving the **bounded engineering source-policy row** from Implementation remaining to Qualified. Keep the separate physical source/codec/HDR row and G02/G08/B2/F03 workload rows open. This does not close the whole G01 family, assert positive Main10 tone-mapping quality, or release the handset APK.

The known first-frame gap is already repaired and qualified by #372: 18/18 on each API in run49030227756. These new results remain separate from historical geometry/timing/HDR receipts.

## Evidence map

| Requirement | Decisive existing evidence | Applicability and limit |
|---|---|---|
| Supported neutral intake | Existing GIF fidelity check copies untouched source bytes exactly, preserving70/130/310ms holds and loop2. Ordinary video starts with source size/aspect, source rate,100% speed/full trim and no edit. Existing empty-workspace/new-photo-sequence entry is separately qualified. #320 first-frame and #346 indexing protections carry; #372 adds actual GIF first-frame ownership. | Photo-sequence creation is explicit authoring with its existing assembly defaults; do not claim arbitrary originals are byte-copied as a sequence. No new media-type promise. |
| VFR | `variableSourceRatePreservesItsFiveDistinctHolds`: literal source times[0,50,200,300,550]ms, output holds[50,150,100,250,50]ms=600ms, actual provider export and independently decoded red/green/blue/yellow/cyan samples, original hash retained. Run48687185855 passed4/4 each API; prior full qualification47459672737 includes both forward/reverse methods. | Current VFR file/asset unchanged. The reverse method name begins physicalReverse, but its receipt is emulator instrumentation. |
| B-frame order and export | Recent index check retains120 encoded packets in sorted presentation order, a2,000ms video and80 scheduled GIF frames. `sixtyFpsBFramesAdvanceThroughScheduledOrMeasuredFallbackAndExportTwoSeconds` independently compares production output with per-timestamp seek output across all80 frames, exact delays/duration, moving samples and literal orientation patches. Run47459672737 qualified the unchanged method. | Complete timing/model/playback blocks remain unchanged; current #346 and #372 admission controls are complementary. Source timing retains declared minimum-delay/cumulative rounding, not every60fps packet as a GIF frame. |
| Rotation AND non-square pixels together | `absentOptionalAspectAndTrackRotationHaveDeterministicGeometry` uses the actual anamorphic MP4 with90°/270° track matrices. Independent generator starts256×144, encodes180×144 at SAR64:45. Both readers and reduction preserve corrected geometry. Actual270° GIF export is independently decoded as180×320 with centers(90,230) then(90,115), tolerance3px. Run47046906030 passed the four-case scope on both APIs. | This combined reference already exists. Method/helpers/assets and exact geometry blocks match current code. Small/default-palette path avoids later borrowed/shared-palette paths. It does not claim every exported pixel, exported roundness,90° export or mounted screenshot. Those absent extensions are not demonstrated defects. |
| HDR-to-SDR policy | Either-metadata PQ/HLG detection; actual256-edge SDR probe; ARGB_8888+sRGB guard; per-frame/batch validation; direct SDR-YUV deferral to Android bitmap conversion. Seven retained policy/source controls passed both APIs in48025452466. EditedVideoPreviewReader and AndroidVideoGifDecodeTest are exact; HDR source/reader suffix unchanged apart from unrelated indexing cancellation. | This qualifies policy and supported SDR/failure boundaries. Positive physical Main10 conversion color/timing remains unverified. The bitmap metadata guard is not numerical tone-mapping proof. |

## Historical identities

- Combined geometry: app `3f6865b14d979c70500e128993526ef19ce41477`, tree `ec4e0698b5037c1d55bef651739ec37686d0492f`, [run47046906030](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47046906030), API29 artifact15691732367/API35 artifact15692365358.
- Neutral/timing output: app `dcc3c7e994085d88e486e69cc34f5caa3c8141fb`, tree `68624ed211b0ab15206f45ab4892507d2b820602`, check `1cbdf0d87acd39abc931363d1dd9bdaa5a3cc16c`, [run47459672737](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47459672737),990/990 per API at that historical input. Credit only applicable unchanged methods here.
- Current-core indexing/VFR: app `00d0aee8d6840aac82e814828447b711494b700e`, check `1d8fcd7f61183325480748a618a15b605333234e`, [run48687185855](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48687185855),4/4 per API.
- HDR policy: app `de03a69977e3bcaa8936d8ef338fa01636f3f9af`, check `e88f95732bf5c99ee8c5fd15f0de258445717304`, [run48025452466](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48025452466). Seven policy/source passes remain separate from its failed API29 preview gate.

GEOMETRY_REVIEW, TIMING_REVIEW and HDR_REVIEW contain exact current inputs, method names, source comparisons and limits. No historical archive was redownloaded or requalified.

## Smallest real residual

The remaining positive Main10 proof needs a compatible physical Android codec/retriever, pinned HEVC Main10 PQ and HLG originals, independent SDR color witnesses and full frame-timing checks through intake, preview and decoded delivered GIF. Also preserve original bytes and refusal/custody where conversion is unavailable. An API level, HDR display or advertised codec alone is not this evidence. Prior run46228836952 established that both examined emulator images had no compatible decoder and no scaled/full/sync bitmap. Repeating those unchanged negative environments would not supply the missing positive proof.

Physical codec/provider variation for VFR/B-frame/rotation/SAR remains separate. Existing emulator methods supply decisive engineering references for those supported paths.

Physical G02/G08/B2/F03 also remains open: match the owner's120–300-second pre-picker report to an actual or justified equivalent source, approximately2–3-second trim/default setup, device and provider; separately measure open/first still, scrub, sampled motion, sustained cadence, acknowledgement, real worker stop, encode and copy/visibility. Preserve exact dimensions, frame schedule, source/output/fidelity witnesses and the existing6,000ms sampled-motion and15,000ms Save gates.

Retain the API29 three-sample/6,060ms failure in48025452466. The diagnosed correction48029841486 observed five samples at1,929/2,462ms and Save at6,160/6,416ms on API29/API35, preserving both gates. These are emulator observations and do not close physical thermal/resource/provider behavior. Earlier #309/#313 and other named failures remain preserved.

## Ownership

Astra owns the disposition decision; Sol owns the canonical row/ledger and serial integration. Pro makes no new documentation PR or speculative application edit for this audit. #372 remains unchanged. P11 Group appearance proceeds separately under assignment7660868775 and exact claim7660961775. Same interval and23:15UTC intake cutoff; handset APK HELD.
