# Prompt for Codex: coordinated halt intake

Lance is managing a safe pause/resume exchange between two separate AI conversations. Codex was already halted, and GPT-6 Pro has now checkpointed its work and halted. This is not completion of the project.

Read `docs/pro-work/halt-1208/HANDOFF.md` and `STATE.json` on branch `gpt/pro-halt-1208` in `MrSkyrimFan/GZ-Mobile-001`. Resolve and record the exact handoff commit first. Also read the saved check drafts and RECEIPTS.md as needed, your own current halt checkpoint, and the latest relevant entries in coordination issue #251.

Treat this as handoff intake and read-only reconciliation. Preserve both systems' work. Do not start feature edits, fix the WIP, combine application source, open/merge PRs, dispatch or restart tests, deliver an APK, or publish anything during this intake. Do not assume older ACTIVE/source-combination requests override the owner halt.

Important saved state:

- Verified main at the halt: `bcdb179355fac3d54f3b49e6b129cbe02634e117`.
- Reviewed but unrun P11 owned candidate: `gpt/pro-psd-pass-alpha` at `dc11fa58a4683d153ec60d20542e40411db177b7`. It still needs your shared `ProOraInterop.kt` blob `57771506da7690df300c86fec0bd4970f0f807e1` combined on current verified main after an explicit resume. No combined source or scoped run has been received.
- Unfinished P04 Freehand drafts: `gpt/pro-size-freehand` at `1a26563827c170ef10613121ef0802eda8983a95`. The known invalid Rectangle Feather fixture and absent Conceal witness remain unfixed. It is not reviewed, compiled, tested or ready for integration.
- Recent PR277/278/280 work is already merged with retained receipts. Do not restart it.
- The integrated APK hold, exact integration gates, ownership split and physical/owner gates remain in force. GPT owns Pro/GIF; you own Regular/Collage/shared paths and integration.

After reading and reconciling, return a clearly labeled, copyable **CONTINUE PROMPT FOR GPT-6 PRO** for Lance to paste into the ChatGPT conversation. Include the exact handoff commit/link, your own current checkpoint, current verified main or any observed drift, the saved P11/P04 states and next finite actions, path ownership, no-data-loss constraints, and all holds. State explicitly that the work is unfinished and whether your own Codex lane remains halted; do not invent a temporary shared-file handoff.

Return that continue prompt before doing further engineering, then wait. Do not require GPT-6 Pro to perform more work before you supply it. Lance controls when to relay it; the user-relayed continue prompt is GPT-6 Pro's resume signal. Do not tell Lance that the project is done.
