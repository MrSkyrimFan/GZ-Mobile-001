# G01 ordinary-video indexing cancellation — completed

## Result

Canceling an ordinary-video import now checks the existing coroutine cancellation callback between native timestamp-index operations and after the scan. Cancellation unwinds the existing extractor/retriever cleanup and reader mutex, preserves the edited GIF owner, and permits a second source to open.

Timestamp rounding, filtering, ordering, deduplication and the 150,000-frame limit remain unchanged. Both controllers and their actual Cancel controls remain unchanged. The immutable reader policy gains a default inspection delegate used by the real mounted fixtures.

## Exact integration

| Item | Verified identity |
| --- | --- |
| PR | [#346](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/346) |
| Actual merge | `a5730bd80c22d4940ba09fd22b428cdbe0e6b05e` |
| Actual/signed application tree | `d7202446c7e0aebbc5288ef937ad56c19b8f83cb` |
| First parent / verified base | `217d097f5aa56c9d0d512366dad80b6196b6f1c0` |
| Second parent / feature and signed app | `00d0aee8d6840aac82e814828447b711494b700e` |
| Standard run | [48690602478](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48690602478), attempt 1 |
| Raw Standard checkout | `4e494f855a6442b441319c8b17048adcc5f35097` |
| Scoped run | [48687185855](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48687185855), attempt 1 |
| Scoped check | `1d8fcd7f61183325480748a618a15b605333234e` |

Root verified the closed/merged PR, live main, exact tree, ordered parents and all three qualified blobs. The actual merge has the same 1,056-leaf tree as the signed app and independently reviewed synthetic PR merge. Sol's [integration receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7606741493) agrees.

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/VideoGifSource.kt`: `64580fc40ce38982f3cce319148d216df3e59c01`
- `app/src/main/java/com/greenezone/gzphotoeditor/ui/GifVideoInput.kt`: `226baed59653ab95e758019c842ec602407f647e`
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifDepartureContractTest.kt`: `4eef5d4b41055edf61f07f55a1817ceaa9c6a943`

## Qualification

| Check | Outcome |
| --- | --- |
| Scoped JVM tests, app/test assembly and paired signing | PASS |
| Android 10 / API29 | **4/4**, 0 failures, 0 errors, 0 skips |
| Android 15 / API35 | **4/4**, 0 failures, 0 errors, 0 skips |
| Standard JVM tests and both assemblies | PASS; 72 tasks executed, 6m 2s |
| Standard app signature verification | Verifies; APK Signature Scheme v2 true; one signer |
| Actual merge identity | PASS |

The two mounted cancellation methods start from edited photo-origin and video-origin GIF projects. They reach the fourth real packet with three of sixteen packets already indexed, click the enabled Cancel control, and forward the actual coroutine checker. The scan exits before processing the remaining packets. The canceled input never acquires a first-frame reader or replaces the current owner. Exact owner/history, actual Undo/Redo, named-record bytes and original bytes survive. A second real source is adopted with a displayed-pixel witness.

Each Android tier records one actual logcat witness for each origin:

`packets=16 checks=5 acceptedChecks=4 canceled=true returned=false nextOpened=true`

The other methods preserve the complete 120-packet B-frame timestamp membership and presentation order, and the existing literal VFR timestamps `[0,50,200,300,550]`, holds `[50,150,100,250,50]`, colors and source bytes. All 31 inherited departure-test bodies remain unchanged.

The four exact selectors are:

- `com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest#cancelingVideoIndexKeepsPhotoOwnerAndOpensNextSource`
- `com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest#cancelingVideoIndexKeepsVideoOwnerAndOpensNextSource`
- `com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest#ordinaryVideoIndexPreservesBFramePresentationTimes`
- `com.greenezone.gzphotoeditor.AndroidGifVariableRateProfileTest#variableSourceRatePreservesItsFiveDistinctHolds`

No application, fixture or CI retry was needed for this G01 scope or Standard run. Standard's Android jobs were not requested; device-runtime credit remains the separate signed scope above.

## Signed inputs and receipt audit

| Signed artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| App APK | 69558720 | `71dc210ff75edf20fa45e466e5c2964ddff7710da181d9d84a04fde745893ccd` |
| Test APK | 189599135 | `877fa51c2640019b442345285c41738cdeaa783c5404dd979ece875ea6df5a35` |

Matched signer SHA-256: `88cc09d64d7a746cf0df32d57611db7f604f145c37bb7917a855532c33d7ff99`.

- [Signed inputs artifact 16475033676](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48687185855/artifacts/16475033676)
- [API29 artifact 16475551767](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48687185855/artifacts/16475551767)
- [API35 artifact 16476435136](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48687185855/artifacts/16476435136)

Root and independent audits checked actual ZIP/APK bytes, archive digests and CRCs, paired signer attribution, exact raw/JUnit inventories, fresh user-0 installations, both cancellation witnesses per tier, and Android 15 durable guest completion. CI performed the cryptographic signature verification. The independent input audit also parsed the actual APK v2 certificate blocks.

The complete manifests, witness records, independent reviews and verifier scripts are preserved in this folder. [Original immutable READY](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/8d9e7ff858026140a0c2bc23a93a78c966123c1a/docs/pro-work/g01-index/READY.md), [Standard proof](STANDARD.json), [actual merge proof](FINAL.json), [receipt manifest](RECEIPTS.json).

## Carried evidence and limitations

#320 first-frame, fallback, late-cancel and other unaffected controls remain separately credited to app `e70c2d1ffae25c8ab5c543af5e8fee6fb6517966`, check `4d489acef6063ac44bcaa1098578f6e6c32f4273`, run [48446956633](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48446956633). Those ten-method receipts were not rerun or recounted as this four-method scope.

Cancellation is cooperative between native operations. It does not interrupt one blocked native call. The controlled fixtures establish correctness, not handset latency or long-video performance. This completes the assigned indexing-cancellation slice, not the whole G01 family.

The incoming grouped Collage Develop and standalone Regular Develop reviews remain conditional until their actual merges match the reviewed inputs. Their implementation and integration belong to Sol. No following named Pro/GIF assignment was present in the final inspected #251 snapshot; the canonical open queue remains visible in QUEUE.json. Resume by reading the current issue and ledger before selecting the next owned confirmed gap. The deferred Ellipse plan has not been activated.

Prior Pro/GIF receipts retain their original attribution. Sol owns the canonical ledger and integration. **The handset APK remains held.**
