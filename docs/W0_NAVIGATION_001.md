> **Historical successor checkpoint — November 25, 2026.** The historical intake used the [GPT-6.2 Sol Ultra successor handoff](NEW_CHAT_HANDOFF_2026-11-25.md), [work ledger](WORK_LEDGER.md) and [PR #37 / 0.12.11 Test evidence and focused phone script](B1_WORKSPACE_VERIFICATION.md). That task was read-only successor onboarding and review standby. Original text below retains its dated evidence; its “current”, “next”, delivery, engineering and test commands are historical, not fresh instructions. Do not replay completed intake, question exchanges, builds or phone scripts. The [November 25 review brief](coordination/GPT_6_PRO_REVIEW_BRIEF_2026-11-25.md) records the brief used at that checkpoint. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for new entries and [the #251 index](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7708488650) for carried decisions and holds and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source.

# W0 navigation correction 001

This document records the W0 navigation work. Follow [current product requirements](PRODUCT_SPEC.md) for the explicit Regular-to-Pro handoff and current Masks/Text ownership. Earlier automatic seeding described below is historical W0 behavior.

Implementation head `3a40059ae7bf8faa7a1de88b80f393bed2073e37` passed [run #191](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/45080614667). Later W0 head `d2036e19bcca8fd572220acf0736a6ca94297a1c` enabled predictive Back in the manifest and exercised app Back via AndroidX dispatcher in [run #200](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/45097321859). The 98 cases passed on each API. Physical-device qualification and final acceptance remain open.

Baseline: `main` at `1b995e8987ae96a841bf56dd22910deb784af054` (tree `026267872f3f1a98fa840effde4357378334a47e`).

## User problem and protected scope

Android Back must return one meaningful internal step without losing or silently applying work. The v0.12.2 shell uses three independent workspace booleans, so Regular → Pro → GIF → Back returns to Regular instead of Pro. Loaded standalone Regular has no internal Back owner. Embedded Collage tile Back calls the same function as Done and therefore commits a dirty tile without a decision.

This correction must preserve the existing dark image-first layout, top-right workspace selector, commands, project formats, renderers, exports and original-media protections. It does not authorize a reskin, a Navigation Compose migration, a Pro grading redesign, RAW work, Video work or W8 onboarding.

## Bounded implementation

- Replace the three top-level workspace flags with one `WorkspaceNavigation` value containing the active `WorkspaceMode` and the actual caller stack.
- Opening the active workspace is a no-op. Disabled Video cannot enter the stack.
- Back preview is read-only; only a committed Back returns a new navigation value.
- Keep all Regular, Pro, Collage and GIF documents in their existing owner. Workspace navigation moves no pixels and converts no document.
- Retain each mounted workspace's stable session state in the host: Pro selected layer/tool/transform/viewport/history and tool preferences; Collage selected tile/control/history/tool visibility; GIF route/tool/frame or tab/playhead/history. Playback resumes paused. Preview bitmaps, pointer drafts, dialogs and jobs remain screen-local.
- Mark the first established Pro revision explicitly. An intentionally empty Pro document with Undo history is not mistaken for an unused slot and cannot be silently seeded from an unrelated Regular photo.
- Finalize slider/timing history against the exact latest emitted document before a route pop, even when Back follows the last pointer value before recomposition. Report a meaningful notice instead of silently swallowing Back while Pro, Collage or GIF is busy/exporting.
- Keep exact viewport test data under an internal typed semantics key. TalkBack receives the human description, never a machine-formatted test token.
- A loaded clean Regular photo returns to the existing empty photo start instead of leaving the task.
- Dirty Regular Back offers Save project, Discard or Keep editing. A successful project save establishes the new clean baseline before closing. A failed or dismissed save keeps the photo intact.
- Embedded Collage tile Back is separate from Done. Its immutable entry `CollagePhoto` is the transaction baseline, so replacement-source loads and standalone project saves cannot make the tile falsely clean. Clean Back cancels without modifying the parent. Dirty Back offers Apply, Discard or Keep editing. Busy/exporting tile work keeps Back ownership and reports why it cannot leave.
- Collage-root system Back, visible Back and workspace switching use the same guard. Preview rendering or export cannot fall through and remove the workspace.
- Pro hidden-chrome Back, Help article → topic list behavior, GIF export ownership, all render/persistence code and all existing project codecs remain unchanged.

## Existing ownership inventory for following slices

The current Pro route is seeded from the in-memory Regular source URI and recipe only when the Pro layer list is empty. An existing Pro document wins. This is one-way implicit seeding, not the explicit saved Regular ↔ Pro exchange required later. The seeded layer receives source aspect while a new Pro document retains its independent default canvas. This PR deliberately preserves that compatibility behavior and only records it.

Pro's Tone & color entry adapts the shared grade deck to a selected Pro object. Existing Pro v1–v5 records embed legacy grade data through the current Pro model/store/renderer. The revision-2 owner rule moves new full-photo development to Regular while requiring old Pro grades to render and remain editable. No shared grade code, stored field or public Pro route is removed in this correction.

Regular owns photographic Looks, Mix, Grading, Curves, RAW, optics, catalog and batch. Pro owns layers, selections, masking authoring, transforms, retouching and compositing. Preserve historical Regular mask data and render behavior.

## Automated evidence required

The JVM route-policy suite must prove:

- PHOTO → PRO → GIF commits Back to PRO, then PHOTO.
- Choosing the active destination does not duplicate history.
- Previewing Back does not mutate committed navigation.
- Empty PHOTO root delegates to Android and unavailable Video does not route.

The Android API 29 and API 35 suites exercise application Back ownership through the AndroidX dispatcher. The emulator cases check:

- loaded Regular → Pro → GIF → Back → Pro → Back → the same loaded Regular, including Regular dirty history, Pro selected layer, active tool and non-default viewport, plus an Undo/Redo operation that changes the actual Pro document;
- a paused video-backed GIF returns from Pro to the same active tab and exact playhead; a separate actively playing round trip resumes paused, and Undo/Redo changes the actual Reverse state;
- Collage host remount restores the Spacing control, selected second tile and exact slider Undo owner; Undo restores the prior layout and the subsequent selected-tile edit changes only tile two;
- photo-sequence GIF host remount restores its photo route, Timing tool, second frame and exact timing history; Undo restores the prior duration and the next frame command targets frame two;
- a no-op visit to empty Pro still allows a later loaded Regular photo to seed the first Pro revision;
- an intentionally empty established Pro revision is not reseeded from a newly loaded Regular photo, and its Undo restores the prior Pro document;
- a real orientation change retains the Pro route, selected layer, active tool, viewport and Undo history;
- clean loaded Regular → empty photo start without modifying source bytes;
- dirty loaded Regular supports Keep editing and Discard without modifying source bytes;
- clean Collage tile Back cancels without Apply;
- dirty Collage tile Discard does not invoke Done;
- dirty Collage tile Apply invokes Done exactly once;
- replacing a tile source remains dirty relative to the entry tile;
- replacement Discard leaves the real parent document unchanged, including its neighbor tile and layout;
- Keep editing retains the replacement and a later Apply changes only the selected parent tile;
- visible Done commits exactly once to the selected real parent tile;
- saving an independent Regular project does not make a dirty embedded tile clean, and Discard still leaves the parent unchanged.

The complete pre-existing instrumentation suite remains required. With sixteen added Android tests, the expected suite count is 98 per emulator if no existing test is removed or skipped. The exact XML case list, failures, errors and skips must be inspected at the tested commit.

## Recorded automated evidence

Implementation head `3a40059ae7bf8faa7a1de88b80f393bed2073e37` passed GitHub Actions run `#191` (`45080614667`).

- `verify` job `137387723540`: passed.
- Android API 29 job `137387723330`: 98 tests, 0 failures, 0 errors and 0 skipped.
- Android API 35 job `137387723574`: 98 tests, 0 failures, 0 errors and 0 skipped.
- The API 29 and API 35 XML case sets were identical.
- `AndroidBackNavigationTest`: 15/15 on both APIs.
- `AndroidBackRotationTest`: 1/1 on both APIs.
- API 29 receipt digest: `sha256:37142b24217638c51c82d4a42694d4366deb54a49f083855e98078768974906f`.
- API 35 receipt digest: `sha256:0b699497454ac443d2a32ce16cf3bb94a1a3c7e00202cda9eb4f15a436862720`.

This automated evidence does not close any physical predictive-Back, OEM picker/IME, document-provider copy, process-death, durable-persistence or final product-acceptance gate.

## Evidence that remains open

Automated key events and a pure side-effect-free preview model do not prove a real predictive edge gesture. Physical-device qualification remains open for both gesture edges, half-cancel, one committed pop, rapid double Back, OEM picker/IME precedence, and Back during an irreversible document-provider copy. The first phone gate also needs matched protected-screen evidence. These items must not be reported as accepted from green CI alone.

Activity recreation/process-death draft recovery, persistent Collage tile IDs, delayed picker/reorder targeting, per-entry snapshots for repeated-mode cycles, explicit saved Regular ↔ Pro exchange and durable autosave are required following slices. The in-memory host sessions in this correction are not serialized into the saved-instance-state bundle. These items are not silently claimed by this bounded correction.
