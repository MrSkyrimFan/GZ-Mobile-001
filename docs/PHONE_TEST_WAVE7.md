> **Historical successor checkpoint — November 25, 2026.** The historical intake used the [GPT-6.2 Sol Ultra successor handoff](NEW_CHAT_HANDOFF_2026-11-25.md), [work ledger](WORK_LEDGER.md) and [PR #37 / 0.12.11 Test evidence and focused phone script](B1_WORKSPACE_VERIFICATION.md). That task was read-only successor onboarding and review standby. Original text below retains its dated evidence; its “current”, “next”, delivery, engineering and test commands are historical, not fresh instructions. Do not replay completed intake, question exchanges, builds or phone scripts. The [November 25 review brief](coordination/GPT_6_PRO_REVIEW_BRIEF_2026-11-25.md) records the brief used at that checkpoint. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for new entries and [the #251 index](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7708488650) for carried decisions and holds and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source.

# GZ Editor Pro 0.8 — one combined Android phone test

**Use only the green, merged-main v0.8 APK**, artifact `gz-editor-pro-debug`. This is a debug app, not the paid final release. Keep your source photos untouched.

1. Launch the app. Confirm **GZ Editor Pro** appears top-left, **Open media** and **Create collage** are available, and © 2026 Greenezone Software LLC remains bottom-left.
2. Choose **Create collage**. Select 2 pictures. Under **Layouts**, try Side by side, Grid, Featured. Both images should appear, uncropped or cropped according to Style → Fit/Fill.
3. Under **Photos**, select Photo 1 → **Edit selected**. Use Exposure or a Look; optionally add text or a black privacy bar. Tap **Done**. Repeat a different edit on Photo 2. Only each respective tile should change.
4. Add more pictures, up to 20 if convenient. Try Mosaic, Filmstrip, Magazine, layout Aspect (4:5 or 9:16), spacing, outside margin, rounded corners, background and Style Fit/Fill. Select a tile directly by tapping it; reorder a few and use Undo/Redo to restore an earlier arrangement. Under Photos, also check that **New collage** asks before clearing, and Undo can restore the old collage.
5. Save the collage as **Test Collage**; use **Saved collages** to open it. Confirm the individual tiles still retain their own editable adjustments. Replace a photo if needed.
6. Export one JPEG or PNG, open in your gallery and examine whether all tiles are present with correct layout and no watermark. A high-res export may take longer on 20 photos. Original source files must be unchanged.
7. Return to normal **Open media** editor. In **Crop → Freeform**, tap the image to hide the bottom UI. The **crop box and corner handles must stay visible and draggable**. Do the same for a blur rectangle, text box and brush guide. Tap again to restore controls.
8. Verify the old Looks, simple photo export, and Privacy opaque bar still function. No need to retest the 56 sliders.

**Send one report:** whether 2-photo and 20-photo layouts worked, tile editing/save/export passed, crop/blur active guides stayed usable, plus any crash, lag, clipping or bad pixels. Attach screenshots only of actual defects.

Note: collages contain local URI references to source photos. If an image provider revokes access, the affected tile may need to be replaced. Do not delete source photos until you are finished.
