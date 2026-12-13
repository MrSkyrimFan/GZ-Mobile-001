# All-unavailable Saved actions: source-only reachability disposition

Astra question: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7681846394
Root acknowledgment: 7681887039. Reviewed on exact #417 2a5cfe9ae4b788bc4a556fdf53750537901c7ae6; #418 changes only the already qualified explanations, not the storage/codec contract.

## Conclusion and boundary

No supported current-app operation was found that creates a persistent library of 64 unavailable actions. The all-unavailable fixture deliberately constructs dialog entries; it establishes honest UI guidance for a protected compatibility/error state, not current-writer reachability. No new product edit, fixture, test run, deletion, capacity change or migration is justified by this review. All helper source work is complete and stopped.

A truly unreadable or unsupported record currently has no removal command in Saved actions. Its bytes are intentionally retained. External edits, a sufficiently newer library copied into an older reader, corruption or persistent storage failure could produce unavailable records, but those conditional scenarios were not established through supported current app operations. The review does not promise recovery of arbitrary corruption.

## Actual count and current routes

ProActionLibrary.kt blob a88cb979c716570b24ed40b4737ecd03790493cc:
- Lines 34–51: Save receives a typed pattern, rereads the library, refuses at 64, and publishes the encoded record durably.
- Lines 54–60: deletion requires the exact decoded Available action.
- Lines 63–74: capacity counts distinct valid UUID record identities across all recognized durable suffixes, not just Available entries and not each sidecar file. More than 64 identities refuses the folder.
- Lines 77–99: publication recovery precedes strict bounded UTF-8/JSON decoding; unsupported or unreadable records become Unavailable.
- Lines 124 onward: writer versions 1–17 correspond to current decoder versions, step spellings, scopes and ordered combinations. No writer/reader mismatch was found.
- Line 28 explicitly documents preservation of unavailable versions.

Root traced StartSave, Save, Select, StartRemove and Remove in the released Pro host, and the dedicated dialog events. No action-file import route is present in the reviewed API/UI. Normal Save writes the supported typed pattern through the current codec.

A valid action whose current target is incompatible remains an Available stored record; target preflight is separate. Changes to selection, document, lock state or source do not convert the source-independent action into Unavailable. The user can still explicitly remove an Available record to free a slot.

The configured native FileProvider excludes pro-actions-v1 (native_work_paths.xml f16aa64b6617bb6754fb821592cae1f30d109678); manifest fea8437840625c4577c5b88dddbd04749ebc571b sets allowBackup=false. These facts do not assert universal OEM/external-transfer behavior.

## Existing recovery

NamedProjectIdentity.kt e9990fa160cd912ededf169c35ee20b78be2b41e publishes bounded bytes with verified previous/next hashes, a durable marker, AtomicFile and sync, verified result, and rollback/recovery. Unfinished publication is resolved before an action is decoded. Prior records are restored from verified previous bytes; an aborted new record is removed when rollback completes.

readLocked enumerates identities before per-record recovery. A new record removed by successful recovery can therefore yield an Unavailable entry for that enumeration. Reopening/re-reading enumerates again and removes that transient entry. This source-level observation is not a new runtime proof, nor a claim that re-reading repairs genuinely unsupported/corrupt records.

## Existing fixture and compatibility evidence

AndroidProEffectActionRouteTest.kt dd6e9f93d58e076f9c0e8525fc6c601d1bf20c63:
- 81–107 directly writes an unknown perspective step, proves explicit refusal and unchanged original bytes alongside a supported Save.
- 1253–1262 round-trips legacy versions 1–3 exactly.
- 2003–2028 saves actual version 12, round-trips it, rejects a falsely lowered version, and preserves the valid older version route.
- 2305–2320 directly writes four supported legacy records plus a synthetic future-step record; only the latter is unavailable.
- 3398–3412 directly writes four supported records plus synthetic version 18, again preserving supported compatibility.
- 3436–3469 saves actual version 17 through the app, checks exact decoded action, source-independent bytes and refusal of malformed order/version/blend/source/opacity records.

Root independently read these anchors. Existing source assertions retain their historical evidence scope; none was rerun or claimed as a fresh pass. The new mixed-capacity fixture's unsupported second step is also deliberately written into fixture storage. The new all-unavailable fixture supplies Unavailable model entries directly.

PRE_VIDEO_COMPLETION_BLUEPRINT.md 94d39df4406434fb96a394dd5653b21ec4c214db, P11 lines 123–127, requires preservation of safe opaque unsupported records, recoverable refusal of incompatible essential content, explicit unsupported steps and preserved originals. This finding does not close all P11 action/interchange support.

## Disposition

Close this bounded source question as a protected compatibility/error state with no confirmed current-user dead end. Preserve #418 and the separately qualified Cancel successor exactly. No delete-unavailable action, reset advice, invented migration, widened limit or exploratory CI.
