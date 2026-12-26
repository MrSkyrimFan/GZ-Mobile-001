# Parallel pre-Video handoff

<!-- gz-workflow sha256=4d594f6afe57d19cc22b8c68ecaa56c3ba2ff373260b357726da367b498d9c8c -->

Use the [unified operating agreement][workflow] for shared policy and [repository instructions][agents] for engineering gates. This guide assigns responsibility for handoffs, shared paths, and the single Standard queue. Check [#463][board], [#251 and its carried decisions][index], and the [active work ledger][ledger] for current authority, ownership, and evidence. The current owner release establishes who may work and on what. Use rosters and qualified baselines as reference evidence. Route shared wording changes through [Astra’s synchronization procedure][sync], with repository readback and exact integration owned by Main Sol.

## Operating roles

| Role | Responsibility |
| --- | --- |
| Lance | Sole human owner. Decides product scope, safeguards, halt and resume, workspace locks, acceptance, APK delivery, spending, and publication. |
| Astra | Owns delivery oversight, priorities, staffing, cross-team conflicts, exceptions, and improvement. Verifies material decisions against primary evidence, including whether the proposed answer resolves Lance’s full request. [Blueprint authority][blueprint-authority]. Routes owner decisions to Lance. Maintains the independent hourly audit, including review of Astra’s own decisions. |
| Main Sol Ultra | Owns authorized engineering through verified integration. Leads difficult work and shared changes, independently verifies worker returns, and owns canonical repository records, the Standard queue and CI, PR submission, and exact merges. Releases shared paths to named writers. |
| Sol 2 Ultra | When activated, owns disjoint engineering and review in the assigned scope, including released GIF or Pro routes. Verifies its returns and sends tested READY to Main Sol. |
| Astra 6.3 Pro | Provides independent expertise on a specific question from Astra. Returns findings and recommendations through the advisory handoff. |
| Workers and independent auditor | Own distinct assigned outcomes through handoff. Engineering workers return to their Sol lead. The auditor returns to Astra and examines management, engineering, evidence, safeguards, and the effectiveness of prior corrections. |

### Standard staffing

Use [Standard][standard] and the [standing roster][roster] within the current release. Main Sol alone controls the Standard queue. Astra may activate Sol 2 when the release allows it and a distinct delivery has verified ownership, independent review, and an actual start. A Main-only release keeps Sol 2 parked. Astra may use up to three scoped helpers, including the independent auditor. Give each activated worker a useful assignment with a verifiable end. Keep parked roles undisturbed.

### Codex helper profiles

| Assignment | Model | Reasoning effort |
| --- | --- | --- |
| Main Sol primary | `gpt-6.2-sol` | Max (`max`) |
| Main Sol’s two other roles | `gpt-6.2-sol` | Extra High (`xhigh`) |
| Sol 2’s three workers, when activated | `gpt-6.2-sol` | High (`high`) |
| Astra’s scoped helpers, including the independent auditor | `gpt-6.3-astra` | Extra High (`xhigh`) |

Astra and both Sol leads use Ultra. Lance controls the separate Pro model setting. For a new worker, use a short bare `task_name`, `fork_turns="none"`, the explicit `model` and `reasoning_effort`, and a focused assignment. Use the returned qualified path to address that worker. Verify the actual Desktop model, effort, and parent at assignment or reuse, in a standalone Desktop execution with exactly one profile lookup for that worker. Confirm actual pickup and preserve independent review. If a profile differs or cannot be verified, preserve work at its safe boundary, transfer sole custody before replacement, and report the discrepancy to Astra. [Owner profile direction][profiles].

## Branch and file rules

### Source and custody

- Start from verified live `main` or an exact approved dependency. Record the base, paths, writer, and independent reviewer in [#463][board] before editing. Use the assigned `codex/*` branch. Keep GitHub as the source workspace and preserve local intake, original media, recovery state, and delivered APKs. Retired `gpt/gz3-*` refs retain their historical evidence. A carry from earlier work requires an explicit handoff of the exact source, owner, and evidence custody.
- Mixed files are shared. Main Sol owns common hosts, routing, provider and identity code, cross-workspace fixtures, build, manifest and signing inputs, and canonical instructions. Examples include `MainActivity.kt`, `EditorWorkspaceHeader.kt`, `EditorDock.kt`, `ProPrecisionBridge.kt`, `NativeWorkCodec.kt`, `CreativeRaster.kt`, `ImagePipeline.kt`, and `PendingExportJournal.kt`. Sol 2 works on assigned private paths. Silent GIF may use the existing `VideoGif*` paths within its release. Video remains subject to the owner gates below.
- Send a **SHARED REQUEST** to Main Sol with the exact path, contract, affected checks, dependency, and reason. Main writes the change or names the writer and release boundary in the existing claim before work starts. Review the composed change with the affected owners. The requester advances eligible disjoint work during the dependency. [Engineering direction][engineering-direction].

### Evidence before Standard

Apply [Plan → Preflight → Execute → Verify → Deliver and end][proof] in one existing claim for the original user outcome. Review the complete affected route, including compiled callers, imports, readiness, recovery, and unreached steps. A nonauthor verifies the cumulative change against the exercised baseline and the latest delta against its predecessor. Match a successful case and a credible wrong result to the actual inputs, actions, observations, and evidence. Keep a material objection with the affected decision until primary evidence resolves it. Compare independently observed controls with planned expectations, then use the returned [checked arguments][tools] directly once against the same fresh lease. Review the full composed diff before dispatch.

Bind the exact application, test source, checkout, build inputs, runner, selector, and supported environment. Verify the executable and actual SDK path used by the job, the action’s decoded inputs and delivered command, and the runner’s start and first exit. For a line-dispatching emulator action, use a literal script with verified bytes and Bash syntax and pass one complete invocation with a quoted path. For each signed APK verify the unique package declaration, required version fields, signer, runner, target, and installed digest. Accept an empty test APK version code when the supported tool emits it. For targeted Android qualification, bind the applicable signed API 29 and API 35 routes. Reconcile raw selected-method starts and completions, JUnit results, exits, and phase receipts separately for each required tier. Main owns canonical workflows, signing, and CI. Keep runner-only workflows and scripts on check refs.

Use the real user route, original source and ownership boundaries, and the applicable geometry, accessibility, and performance checks. For an owned Compose fixture, prove an attached frame on the expected Activity and a current owner before input. Invoke the existing action once and verify the result on the same host and intended owner. Label any post-failure observation with its actual timing. Flush snapshots on Main and await the private Recomposer off Main within the existing deadline. Before deleting owned inputs, establish view disposal, typed Recomposer shutdown, parent-job completion, and retirement of separate readers and writers. Preserve the first failure and any unresolved custody. Use the [shared control contracts][controls] for technical procedures.

### Single Standard slot

1. **Claim.** Main checks actual `main`, open PRs, current #463 and edits in #251, and outstanding holds or reservations. Take an eligible verified READY with exact current inputs and necessary evidence. Honor an occupied slot and acknowledged reservations. Reconcile any priority conflict through Astra.
2. **Open.** Main checks open PRs and both issue intervals again immediately before opening. For each issue, overlap its own last verified update, read all pages, and compare IDs, updated times, and bodies, including edits in the same second and findings inside mixed updates. Carry older unresolved findings and release conditions. Match the full machine-returned commit ID, tree, and parents to the approved input before any consequential ref or PR action. Record both issue intervals and their last reviewed IDs with the PR and READY link.
3. **Merge.** Main repeats the issue reconciliation immediately before merging and saves the covered intervals. Verify the actual base, expected head, non-draft state, release conditions, successful applicable Standard result, checkout, tree, and parents. Recheck preparation on actual `main` if it moved. Attribute success, refusal, and recovery evidence to the actual inputs and reuse valid signed evidence where those inputs match.
4. **Hold.** For a confirmed blocker, Astra converts the affected PR to draft, verifies number, head, and draft state, and promptly tells Main the release condition recorded in #463. If that action fails or races a merge, confirm the actual PR and `main`. Keep an open blocked PR held. For a merge that already happened, record the exposed revision, keep the APK held, and qualify a correction on the actual base. Astra may reserve the next free slot for the correction while preserving an unrelated occupied slot. Main restores readiness after qualification and release of the hold.
5. **Verify delivery.** Main verifies the actual merged head, ordered parents, and live tree against the Standard checkout and all qualified paths. Record the exact result in the canonical ledger and transfer any outstanding dependency. Astra verifies material integration evidence. Apply the [release gate][release] to the integrated result.

## Live coordination and lane completion

Keep one active record per original in [#463][board], with [#251][prior] decisions and unresolved holds carried forward. Label active notices **SOL**, **SOL 2**, **ASTRA**, or **PRO ADVISORY**. Link the original requirement, current evidence, and exact PR or run. Reconcile both issue streams at intake, consequential shared-path and Standard decisions, and material qualification and handoff milestones.

| Record | Required decision information |
| --- | --- |
| **ACTIVE** | Original requirement and expected user result, exact base and current state, paths, writer, protected behavior, independent reviewer, likeliest failure, and the check that would expose it. The writer owns the affected work through recovery and integration or verified transfer. |
| **BLOCKED** | Exact unmet prerequisite, remaining uncertainty, accountable owner, release event, and any eligible independent outcome. |
| **READY** | Exact tested revision and base, changed paths, signed app, test and build inputs, observed results and applicable refusal and recovery evidence, with remaining risks or external gates. Sol 2 verifies and records READY in #463, then sends Main the primary evidence and exact next decision. Main verifies applicability and records the actual Standard disposition. |
| **PRO ADVISORY HANDOFF** | The [#470][advice] question, material sources, findings, Astra’s verification, and resulting decision. Record operational assignments and dependencies in #463. |

Prepare eligible independent work before a current task ends or a long operation starts. Name its input, owner, expected result, independent check, and release condition. At the first safe boundary take Max’s return first, then other ready decisions before optional preparation.

An engineering worker sends the actual output, exact evidence, material limits, and any remaining custody to its Sol Ultra, then ends the turn immediately. An Astra helper sends its output to Astra and ends the turn. The receiving Sol Ultra lead owns verification and actual pickup for each return. The lead or Astra verifies the evidence and the worker’s actual end before releasing custody, authorizing a correction or dispatching a new assignment. Astra verifies the same lifecycle for her helpers. After verifying the return and assessing independence, dispatch prepared eligible work promptly. Verify the assigned profile and actual pickup before relying on it. Leave a closed assignment parked until another distinct outcome is authorized.

Send a consequential cross-team release, dependency, correction, or READY directly to the receiving lead with the primary record and exact decision. Check actual pickup or the precise blocker and escalate a missed pickup to Astra. Establish the receiver’s action from the claim, assignment, work, or primary blocker evidence. [Direct handoff procedure][transfer].

Each active lead sends Astra material decisions promptly by direct message. The target is seven minutes and the hard limit is ten minutes per lead from verified activation, explicit resume, or Astra’s last substantive receipt for that lead. Send a due update before a long call or optional work, allowing any in-flight write to stop safely. Only actual receipt of a substantive direct report resets the clock. Include the evidence, effect or blocker, responsible owner, and next event. Give the owner’s question and any consequential finding the depth needed to resolve it. [Reporting and contact policy][people].

Astra investigates a missed deadline immediately and verifies actual recovery. Keep the existing foreground deadline, single fallback heartbeat, and independent active-hour audit anchored to the start or explicit resume of oversight. Staffing changes and delayed wakes leave existing obligations in force. The independent auditor checks Astra, the active leads and workers, any active consultation, the last correction and material handoffs. Return authorized corrections through the existing owner, verify readback, and end the audit. On any one CI run, its named evidence owner reads at meaningful milestones or the established three-to-five-minute default when completion notifications are unavailable. Transfer the run and remaining obligations explicitly.

For a failed operation or material objection, retain the actual attempt, effect, affected scope by tier, first failed condition and observed values, and any cause still unknown in the existing record. Verify the decisive evidence before retry or reliance. Keep passing evidence where applicable, explain the material basis for another operation, and preserve all unresolved holds. Correct the cause at its source under [recovery and improvement][recovery] and the [repository batching gates][repo-batching].

<a name="gpt-6-pro-browser-turns"></a>

## Astra 6.3 Pro browser turns

Astra uses the one authorized advisory conversation for a specific question when independent expertise can improve a decision. Send Lance’s full question, relevant evidence, and the intended outcome. Give Pro room to challenge assumptions, identify missing evidence, and develop all material findings and alternatives at the depth the question requires. Ground any constraint in current authority or a demonstrated technical necessity. Record the authorized scope and honor any explicit owner cutoff that applies to the assignment. Keep routine engineering and integration with the Sol leads.

Check current authority and intervening turns before sending. Verify the exact delivered prompt and actual acknowledgment or matching work. Reconcile uncertain delivery read-only and recover the same authorized question after verified non-delivery when a permitted route is available. Preserve those effects in the existing advisory record. Use [#470][advice] for the question, findings, and Astra’s evidence-based decision, including any material uncertainty. Keep private routing and Lance’s model control in the role guide. Astra verifies sources, applicability, and any consequential objection before issuing a bounded engineering decision. The consultation ends after handoff and parks until another authorized request. A Pro-only stop leaves separately authorized engineering in its existing state.

## Safe halt and resume

On Lance’s project halt, Astra contacts the active leads and any active Pro consultation. Freeze active engineering, oversight, monitoring, scheduled actions, and launches. Preserve parked roles’ verified checkpoints without waking them. Take only a write already in flight to its permitted integrity-safe boundary, or the exact finish-first boundary Lance specifies. Already submitted CI may finish on its existing inputs.

Each active lead stops its workers, timers, and polling, then sends Astra the checkpoint from last verified effects. Preserve known main, saved refs, open PRs, run IDs, results, failures, worker dispositions, custody, pending effects, and the first safe read in #463. Astra pauses the existing heartbeat and verifies `PAUSED`. Confirm actual stops for the active leads, workers, oversight helpers, and consultation. Track an unconfirmed stop through the established route and involve Lance if needed. Preserve existing permissions and evidence.

Resume only on Lance’s explicit direction through Astra. Reconcile actual main, saved heads, open work, effects and holds on a read-only basis first. Restore only authorized roles and verify their actual starts. Restore the existing heartbeat and verify `ACTIVE` when the release authorizes active oversight. Restore lead contact and the hourly audit for the resumed scope. A documentation release leaves production authority at its recorded boundary. [Halt and resume policy][start].

## Delivery and owner decisions

Deliver the full pre-Video requirements on the actual integrated revision. The signed APK remains held pending complete engineering qualification for Regular, Pro, Collage, and GIF, shared reliability, the four workspace dossiers, and the focused handset script. Track physical B2/F03, provider/RV5, OEM and accessibility, and sustained-workload findings explicitly. Require Lance’s four workspace locks before Video. Require all-five editing acceptance before final bilingual onboarding, and a functioning app and website before Play Console. Lance alone approves publication. [Release gate][release] · [Completion blueprint][blueprint].

## Historical starting checkpoint

The historical baseline was the exact PR #250 merge `36c154b90bc0e0566c90201fd8fa34c0cdda6764`. That revision pins the source, Android tests and build inputs credited at the start of parallel work. [PR #250](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/250) · [Candidate standard CI](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47996816197).

- PR #247 qualified compact Collage at 200% text, including a single physical Options tap, 48 dp targets and source custody. It also added shared adaptive GIF diffusion with a reset-sensitive check. [PR #247](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/247) · [Scoped Android results](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47987421151).
- PR #248 qualified native tiled TIFF16 import, including orientation, padded edge tiles, named reopen and exact original bytes. [PR #248](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/248) · [Scoped Android results](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47988316433).
- PR #249 qualified nested isolated Group Transform with linked and fixed masks, unchanged parent/sibling ownership and outside clip refusal. [PR #249](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/249) · [Corrected Android results](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47992158055).
- PR #250 qualified GIF timed bar opacity and associated-alpha tiled TIFF16. Named GIF reopen restores a different saved opacity and retains exact staged/output bytes. Regular reopens the byte-identical TIFF original and exports straight RGBA16. [GIF Android results](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47994590707) · [TIFF Android results](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47995005390).

These are historical scoped API 29 and API 35 receipts. The handoff credited the full integrated pass at PR #143 and recorded 1,179 planned ordinary methods for its starting source. Use the work ledger for newer outcomes, failures and planned inventory. The full exact candidate, exact-merge rules, integrated signed handset package and owner gates still govern delivery. [Work ledger](WORK_LEDGER.md#active-batch) · [Release gates](RELEASE_GATE.md).

## Historical lane inventory

At the original handoff, the child disposition tables contained 238 rows across the 77 retained capability families. The audit found 37 pre-Video workspace engineering or qualification rows, seven shared engineering rows and three exact integration and delivery rows. Twenty-one pre-Video device-evidence rows were recorded separately from engineering credit. Use the current child dispositions for live scope and receipts. [Capability matrix](CAPABILITY_MATRIX.md) · [Child dispositions](PRE_VIDEO_CHILD_EVIDENCE.md#current-child-dispositions) · [Completion blueprint](PRE_VIDEO_COMPLETION_BLUEPRINT.md).

| Owner | Workspace engineering and qualification | Shared responsibility |
| --- | --- | --- |
| GPT-6 Pro | **17 workspace rows** across native Pro and GIF. Close the remaining Pro composition, masks, transform, retouch, effects, interchange/actions and representative qualification work. Finish GIF sources, palette and output, recovery, assembly and timed overlays. | Own Pro-only and GIF-only adapters, tests and evidence within S01–S05, S07 and S08. Preserve G08 B2/F03 evidence and record handset requirements. Deliver per-workspace evidence and operations for the eventual Pro and GIF dossiers. |
| Codex | **20 workspace rows** across Regular and Collage. Close remaining native photo development, RAW, color/HDR, optics, merges, catalog/batch, typography/creative/export and Collage tile/recovery/capacity work. | Own Regular-only and Collage-only adapters, shared R1 changes including S06 Bring, common headers and routing, global CI inputs, active ledgers, merge queue and Q01 integrated qualification/delivery. Prepare Regular and Collage dossier evidence and the combined phone script. |

- **GPT-6 Pro, Pro queue.** P03 compositor parity and cache evidence, P04 extent/resampling, P05 mask ownership and refinement, P06 perspective/inverse mapping, P09 retouch, P10 effects and masks, P11 interchange and actions as two tracked children, P15 object removal and P16 reshaping/material evidence.
- **GPT-6 Pro, GIF queue.** G01 source and decode policy, G03 palette/dither corpus, G04 durable recovery, G05 legacy and missing-source qualification, G06 native assembly and two G07 rows for range/order qualification and remaining overlays/output.
- **Codex, Regular queue.** R02 tone and Looks, R04 high-bit format integration, R05 DNG, R06 vendor RAW, two R07 profile/HDR rows, R08 optics/detail, R09 merge ownership, R10 Catalog/metadata, R11 backup and sync, two R12 batch/export rows, R13 typography, R14 creative/transform, R15 privacy, R17 assets and R18 delivery.
- **Codex, Collage queue.** C01 independent tile editing and history, C03 compatible Regular inheritance and C04 lifecycle/provider/capacity proof.
- **Shared queue.** S01 provider/source identity, S02 schemas/migration, S03 recovery, S04 transients, S06 Bring, S07 portability and S08 actual controls remain tracked. Each lane handles its workspace-private routes. Codex owns changes that affect shared files, S06 and final Q01 integration. Each lane records rights/dependency evidence for assets introduced during its own work.

### First batches recorded at the original handoff

The entries below record the assignments at the PR #250 handoff. Use the live issue and active ledger for current assignments.

- **GPT-6 Pro starts P05/P10.** Deliver the first independently editable effect mask on one existing pointwise effect in an isolated Pro Group. The Group tree currently excludes per-effect `maskId`. Establish the effect owner and render ordering before adding the mounted Mask route. Preserve independent Group composition coverage, other effects, original bytes, Undo/Redo and named reopen. Compare preview and independently decoded PNG on API 29 and 35. Continue the Pro and GIF queues after this slice. If a necessary implementation path is reserved as shared, send Codex its exact path and dependency, then continue an unblocked Pro or GIF slice.
- **Codex starts R10.** Expose IPTC Object Name as a selectable Catalog Title from eligible original JPEG and TIFF16 packets, through the existing field review. Keep headline and title independent. Exercise the selected item, the named source and sibling, and verify original bytes.

### Historical technical receipts

The earlier SDK setup, APK badging, command-transport, and mounted Regular lifetime failures remain evidence for their original attempts. [SDK setup][sdk-history] · [APK badging][badge-history] · [Command delivery][command-history] · [Mounted Regular lifetime][lifetime-history]. The earlier [reporting clarification][reporting-history] is retained with its issue history.

[workflow]: WORKFLOW.md
[people]: WORKFLOW.md#people-and-handoffs
[sync]: WORKFLOW.md#one-change-across-every-surface
[start]: WORKFLOW.md#start-resume-and-stop
[proof]: WORKFLOW.md#engineering-and-proof
[tools]: WORKFLOW.md#offline-tools
[controls]: WORKFLOW.md#shared-controls-and-their-limits
[recovery]: WORKFLOW.md#recovery-and-improvement
[agents]: ../AGENTS.md
[repo-batching]: ../AGENTS.md#batching-and-verification
[board]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463
[prior]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251
[index]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7708488650
[advice]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/470
[standard]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7749011927
[blueprint-authority]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7663148720
[engineering-direction]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7681962964
[reporting-history]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7661191597
[roster]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7751317425
[profiles]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7661125283
[transfer]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463#issuecomment-7758747728
[ledger]: WORK_LEDGER.md#active-batch
[release]: RELEASE_GATE.md
[blueprint]: PRE_VIDEO_COMPLETION_BLUEPRINT.md
[sdk-history]: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49882479621
[badge-history]: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49885308254
[command-history]: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49888410677
[lifetime-history]: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49892179861
