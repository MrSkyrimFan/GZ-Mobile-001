# First input — retained S01 passes and native phase failure

Terminal49193080480 attempt1, pushgpt/gz2-check-root, application17e55b1644b14b9f06eb56b4450265580a6ca26c/treec5413bad892fd9816ff1b314e6a30156534f167b, check1b21754de650c3a8658c00ee0e055a0b8c492130. Terminal binding01:56:08UTC. Build/job151332610040 passed full required JVM/build/signing (6m13s). Both APKs' actual v2 RSA signatures and chunked content digests independently verified; manifest/package/version and signer binding agree with receipts.

Input213000603bytes, archiveSHA5fa9e8e0246d89df88e481970cc807a8839cbeb77fd6755b19db5b6ca69969a6, artifact16709750868. AppSHA959da169df8b72b5e9a9585b64eb9cc4812545fbfb969477e3144709ef6822c3; testSHAc66cb5d47c8c64c0dd9aa13cb796e2ae8d3878227ce0cb958942061bf9e15558. Signerdeb517c78d63d9e138e5ef73882a3a8acf61e0aea980bae0fa95f70c557669e9; public key719806943737e5592232fab517aef05408614406fc7b8d9586a5a3bb3bdca04a. Eight exact input entries, ZIP CRC, source/tree/check/selectors and SHA manifests verified.

API29 artifact16709324206,416941bytes, SHA dfe37d49716a8afd83acc13593be7ab36b2f2863342beb0fe2bfbd476e4fa999. API35 artifact16709129889,1197407bytes,SHA16df34285aceb6d3e21980b47e663ce276eab2a182a43c83f24757295b2b9bfa. Both actual archive CRC/size/SHA verified, exact original heaps256m/192m, clean package absence/install, identical APK/signature/pin receipts. Raw2starts/1pass/1failure each; JUnit2tests/1failure/1 aggregate-converter error/0skip. Ordinary ADB/capture/guest exits0, including API35 durable dispatch/terminal; ordinary runnerstatus1 correctly rejects aggregate.

## Retained actual pass

GifPhotoRelinkTest#sameLocatorOriginalRestoresPreviewWithoutAnEdit passed once on API29 and once onAPI35. Full actual exact-URI Cancel/refusal/success preview before navigation; preserved authored state; realUndo/Redo/Save/freshnamedreopen; byte-identical actual GIF and independentpixels/frameorder/delays/repeat assertions passed. Preserve these at the exact signed input; do not replay the method merely to make the aggregate green.

## Original first failure and reached/unreached boundaries

The new private phase helper executed `adb exec-out run-as ... cat files/gz2-root-phase.json` on a freshly installed package. The SDK exec-out transport reported exit0 for the missing-file command. The helper incorrectly interpreted transport success as file existence and threw **AssertionError: Fresh seed already has a readiness receipt** before its Popen instrumentation launch.

Both seed-proof.json records have no seed command, PID, ready record or candidate publication: no seed ran. The following ordinary native resume selector failed at GifRootPublishTest.kt:102 requiring the absent state directories/ready receipt. Every native publication, stop, recovery, edit and output assertion was unreached. This is a private harness fault; there is no observed native transaction defect and no process-stop pass.

Exact full job logs, raw messages, JUnit, seed failures and independently parsed evidence are preserved beside this record. Original app/check/component refs remain immutable.

## Bounded correction and retry applicability

Use `adb shell -T run-as ... cat` for remote exit semantics and binary-safe no-PTY capture. Fresh absence must be a nonzero remote exit plus the exact path and missing-file error, not a successful ADB transport. All candidate/previous/pending and readiness reads receive the same correction. The new pending-phase helper incorporates that lesson before dispatch, records its command exits and archives actual files.

Next compatible input selects only unreached GifRootPublishTest and new GifPendingRootTest, preserving both S01 passes. Original native fixture/production-probe blobs stay exact. Pending restore has separately claimed GIF host/controller changes and a new journey proving the newer native record alongside older frozen export through an edit and restart. Review composition and every phase call before dispatch. No assertion/time/heap/budget reduction. Do not count intentionally stopped seed/edit processes as completed tests.

Request starts: discovery01:39:00; status01:42:18; status01:45:15 (2m57s, recorded cadence error; future calls now enforce180seconds); status01:49:35; required failure-evidence transition01:49:55; terminal binding01:56:08. No further monitoring of this terminal run is needed.

## Tooling integrity

A local evidence packaging command exceeded process argument length and was rejected before execution. It made no source/ref/run changes. Recovery split full job logs into direct file writes and passed only small download metadata to the local process; actual downloads are independently verified above. No secrets/presigned URLs are retained in these notes.
