# Qualified PSD resource review

**Both assigned methods passed on Android29 and35 in run49355105313, attempt1.** Runtime is bound to application **3a609650c1f35decaff69ff57b7e9e25a6e8b044**, tree **ea7853a4a24aa3219620ba1b898a00f358e8f65d**, sole parent actual#436. Exact signed inputs are in INPUTS.json; CHECK.json records the application and private wrapper. Root and an independent non-author reviewed the complete source and #436 applicability before publication7708818030.

## Production change

One block in ProPsdNativeBridge adds an explicit review note for each accepted non-ICC image resource. It states that the original bytes remain in the source PSD and are omitted from native saves and newly exported PSDs. This is disclosure and source-custody proof; it does not add native storage for arbitrary PSD resources.

Resource admission, count/byte bounds, profile and selection handling, native schema, host and store are unchanged. Feature leaves are bridge **1b33df5edf1280acdb03e4e411d772e58978841c** overb504d383b7fddfd2527c7861e79e1e141add364f, and new699-line fixture **7f6a8be63e6abbef01dfefe0fe0d5c1fbc8e33b9**. Every other #436 leaf is exact. Earlier sourcef52c5244/95c0df7b and unpublished checkca4510da remain historical; they are not this run.

## Exact journeys

**literalResourcesKeepIdentityOrderAndExistingAdmissionBounds** checks resource identity and order, opaque Pascal names, payload bytes and padding; unsigned IDs0/65535 and a255-byte name; no-extra-resource and ICC-only inputs;80ordinary resources plus selection at81records; and the exact1MiB combined boundary. Count, combined-size, individual-size, duplicate-ID and unsupported-profile refusals retain their limits. Original resource bytes remain in the original PSD.

**populatedResourceReviewPreservesCancelRefusalAndNamedExportRecovery** mounts a dirty two-photo document with both history directions, a prior named target, revisions and original bytes. Actual picker Cancel and duplicate-ID refusal preserve the full settled state. Valid import shows the exact ordered0x07D0/0x03F0 notices after adoption; the notice is Done-only. Actual Blend SetProgress to0.5 creates one history entry and supports Undo/Redo. Exact named Save and a fresh keyed Open retain the expected state. Export-review Cancel is followed by actual export.

The fixture independently decodes raw PSD resource, layer and selection records, every RGBA layer plane and the complete32×32 composite. It distinguishes red RGB255/127/127 with alpha128, blue RGB0/0/255 with alpha255, and outside white RGB with alpha0. Raw16×16 channel payloads are258bytes with flags8. Matte RGB and alpha are checked separately. Original source/native bytes remain unchanged.

## Evidence reconciliation

Each tier has exactly two raw starts and two passes, JUnit2/0/0/0 and all required exits0. Fresh app/test absence and installation succeed. Heaps are256m on API29 and192m on API35. All input/tier archives match published size, digest and CRC. Both actual APKs independently verify v2 signatures and protected content, and match the archived hashes/certificate/public key. Tier receipts bind the same check, application tree, methods and signed pair. API35 durable guest capture, dispatch and terminal0 are preserved.

Full original input/tier logs, raw instrumentation, JUnit and exact JSON proofs are alongside this report. No test was retried in this input.

## Limits and preserved history

Fresh composition is not process death. This does not establish arbitrary selection/history persistence or general compatibility with well-formed external unsupported masks. Earlier malformed four-bytevmsk and three-byte-profile inputs remain negative admission cases.

Previous PSD evidence remains separate:49192633162 has three passes plus one stale-assertion failure per tier;49195306467 has one corrected outbound pass;49197444809 stopped at Group compilation;49198876944 has one corrected Group pass. Those five distinct method passes are spread across three successful signed inputs. ORA49201051711 and native143/144 custody are unchanged; S03 remains separately owned and qualified.

The broader original P11 row stays open. Before a PR, reconcile actual current-base applicability and obtain Astra's named slot. No PR or integration is claimed by this qualification record.
