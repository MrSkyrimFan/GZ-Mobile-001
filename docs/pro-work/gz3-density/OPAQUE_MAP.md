# Pro 3 — remaining P11 opaque-record custody

Source map on frozen density application d7592ab7a3f3ab1bbc9fd4c03f1b7f317238aa6c, tree2685638320d671ad120f8e3304c1091d2751962a; source only, no runtime result inferred.

The original P11 remaining-interchange child still requires safe inert records through native interchange. Existing raw ORA package read/write retains namespaced metadata and bounded unreferenced files (ProOraArchive blobef1a97a47debd3e6e2618df3d729b50769514f58). Existing raw PSD codec/model retains image-resource ID/name/payload (new ProPsdModel blobfdc65df2949abd20281340d600368545fe6eed30). Those are direct archive roundtrips.

At native materialization the temporary ProOraImportPlan.original is discarded from the durable model. ProOraInterop blob7a39d0dc64fb7f34b76f9004b96ca3da88be0a59 builds ProDocument from native layers/background/canvas/tree and explicitly leaves opaque records with the original archive. Native ORA export supplies only newly generated loss-report metadata. ProPsdNativeBridge blobc61bd83ad058b00f6d3af667b3e3d2f5fdab9db8 likewise leaves additional resources with the original PSD and exports the generated sRGB profile. Root independently checked these actual declarations and the current ProDocument fields.

ProDocument/ProLayer (ProModel77c2f4fb820bf8767774a59be7abd7a415da3f9c) have no foreign-record field. ProStore01a0df4485ff1fa6fa6fab507b182cbe7293d5e9 SavedProject carries document/reset plus NativeManifestRef, which is a typed content pointer. NativeProState carries the same ProDocument. NativeWorkCodec c02a83a35690a7b6fdd5467eeafd0966b591a1d4 delegates Pro serialization to ProStore. EmbeddedProProjectFile d571d4b0ce45a5c41f8b905b894ab18afebb3648 has no generic foreign-record slot. ProOraSourceStore c4511df8785f8fdc6d0a8ced971b8fceea0c4b5a is a verified PNG image store, not an arbitrary opaque payload store. No hidden sidecar or image-chunk workaround is proposed.

## Required owner boundary

A native carrier contract needs the Pro-native model/store owner, with schema/compatibility/lifecycle/portability reviewed before any adapter write. At minimum ProModel.kt and ProStore.kt are involved; current native142/140/141 work belongs to Pro6 and remains untouched. Pro3 can own the later dedicated interchange adapter once a reviewed carrier exists. No new version, path claim, component or run is authorized by this map; the density candidate/run remain frozen and continue separately.

## Decisive first acceptance outcome

The already admitted ORA metadata/external.txt literal fixture is a concrete starting record. Import→named native Save→destroy import plan/remove original external URI→fresh named Open→legitimate native edit→ORA export must preserve exact opaque bytes, alongside independently expected image output and original/named custody. Independent ZIP inspection is required; direct raw codec equality alone cannot close this boundary. Keep essential unsupported-content refusal and existing byte/count limits. First select records that remain inert under native edits; do not blindly re-emit stale or active records.

## Existing proof bounds

AndroidProOraArchiveTest#independentRasterStackKeepsItsSignedPlacementOrderMetadataSelectionAndResources covers direct archive metadata/resources. ProPsdCodecTest#writerEmitsAdobeSectionsAndRoundTripsExactPixelsIdsResourcesAndNoFlattening covers direct PSD resource equality. AndroidProOraInteropTest#nativeLayeredExportImportsVerifiedSourcesWithoutChangingOriginalAndMatchesPixels and AndroidProPsdNativeBridgeTest#adoptedPsdLayersKeepStraightEncodedSourcesNativeOrderPlacementAndPixels cover native layers/sources/pixels, without opaque post-reopen output assertions. These are source descriptions of retained tests, no new execution.

A separate source-only question is checking whether Group raster-mask density has an existing native-backed dedicated route. No implementation claim or blanket P11 hold follows from the carrier dependency.
