# SSD backup map

GitHub is the engineering workspace. An SSD copy is a backup of a named repository revision and its selected artifacts. Use a short root such as `D:\GZ` if that drive is the intended SSD. The drive letter is an example.

## Naming rule

Use at most **28 characters per file or folder name**, including a file's dot and extension. Use the same ceiling for new project names, including fixture names entered in Save dialogs. Prefer short letters, digits and hyphens for generated backup names. Leave room for a suffix when similar names need to be distinguished. For the whole path, include the drive, extraction root and folder separators in the length check. Windows' legacy path limit applies to the whole path. [Microsoft path rules](https://learn.microsoft.com/en-us/windows/win32/fileio/maximum-file-path-limitation)

## Where things live

| Backup path under `GZ` | Canonical source | Contents and purpose |
| --- | --- | --- |
| `src` | Exact GitHub commit and Git tree | Application, tests, build configuration and repository docs for reproducible engineering. |
| `apk` | Passed signed Android package from the delivery receipt | Owner-installable APK, source revision and SHA-256 in the index. A name such as `gz-v42-a1b2c3d.apk` identifies version and commit. |
| `doc` | `docs` and root `AGENTS.md` | Readable copies of the active handbook, scope, roadmap, release gates and handoff. Keep historic material in `hist`. |
| `ev` | Exact GitHub CI run, artifact and PR references | Signed verification receipts, approved test evidence and the APK identity record. |
| `hist` | Historical GZ handoffs, public evidence and owner-authorized copies of existing intake | Prior instructions and source records kept as evidence. Index the repository path or original source identity for each copy. |
| `media` | Owner-authorized photo, GIF and calibration originals | Source originals associated with test or personal project files. Keep the original bytes and record the license or private owner source in the appropriate index. |
| `proj` | User-selected editable app projects | Named native exports and their associated media references. This is separate from the app source tree and the signed APK. |
| `map.tsv` | Created for the exact backup snapshot | Reversible file-by-file index of the short backup path, canonical source, size and SHA-256. |

## Repository source map

These are the canonical locations when someone restores the exact code layout.

| GitHub location | Purpose |
| --- | --- |
| `app/src/main/java` | Application source. The `editor` package owns models, codecs, rendering and durable state. The `ui` package owns mounted screens, controls and their interaction wiring. |
| `app/src/main/res` and `app/src/main/assets` | Android resources and application assets. |
| `app/src/test` | JVM fixtures and editor-engine checks. |
| `app/src/androidTest` | Mounted Android workflows and instrumentation fixtures for the two supported CI API tiers. |
| `.github/workflows` and `.github/scripts` | CI workflows, signed test inputs and shared verification scripts. |
| `app/build.gradle.kts`, root Gradle files and `gradle` | Build inputs and Gradle configuration associated with the exact application revision. |
| `scripts` | Repository engineering scripts and focused evidence helpers. |
| `docs/PRODUCT_SPEC.md`, `docs/CAPABILITY_MATRIX.md` and `docs/GZ_ENGINEERING_ROADMAP.md` | Product contract, all 77 capability families and their implementation order. |
| `docs/PRE_VIDEO_COMPLETION_BLUEPRINT.md` and `docs/WORKSPACE_UX_BLUEPRINT.md` | Required editor workflows and shared interface conventions. |
| `docs/WORK_LEDGER.md` and `docs/PRE_VIDEO_CHILD_EVIDENCE.md` | Active checkpoint, exact evidence, failure history and remaining work. |
| `docs/RELEASE_GATE.md` | APK qualification, handset gates, workspace approvals and release order. |
| `docs/coordination` | Dated instructions, receipts and GPT-6 Pro review handoffs. The active ledger identifies the controlling records. |
| Root `README.md` and `AGENTS.md` | Entry points and engineering instructions. |

## Copy and restore

1. Record the GitHub repository, full commit SHA, Git tree SHA and the exact package or evidence IDs in the backup index. Use one index row per copied file.
2. Keep short canonical names when they fit. Assign a short alias for each long name or case-insensitive collision. For example, store `PRE_VIDEO_COMPLETION_BLUEPRINT.md` as `doc\pre-video-plan.md` and retain the full Git path in its row. A numeric alias such as `f000001.kt` works for a long source filename that has no natural short form.
3. Use distinct aliases inside each folder. Every row records the short relative path, original relative path or artifact identity, byte count and SHA-256. Preserve extensions when they describe the file type. Keep credentials and signing keys out of the backup.
4. On the finished archive or copy, verify the path ceiling and every file hash after extraction. To restore an editable source tree, reconstruct the canonical paths from the index and verify the referenced Git revision.

The current owner APK, intake and history retain their existing paths. This map applies when an SSD copy is requested.
