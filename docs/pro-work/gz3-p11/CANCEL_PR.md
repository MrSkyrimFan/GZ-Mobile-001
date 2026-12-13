## Problem

A retained Cancel callback from an earlier Saved action name draft, or a retained outer-library Close callback, could dismiss a later name draft. The user could lose the new name even though that callback belonged to an earlier view.

## Changes

Bind Save cancellation to its draft identity. The host ignores stale cancellation and rejects outer Close while a Save or removal confirmation is active. The current dialog button and Activity Back explicitly cancel the current draft; removal identity protection stays intact. The three-file successor preserves the action-capacity guidance already merged in #418.

The regression fixture starts with a populated two-photo document, both Undo and Redo entries, an existing named project and an existing saved action. It retains the actual old semantic callbacks, opens a separately named draft, and proves those callbacks cannot discard it. It then uses current Cancel, Activity Back, library Close and a fresh successful Save. Complete document/history, selected layer, revisions, saved target, prior named project, existing action bytes and original photo bytes remain intact.

## Evidence

Run [49172025491](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49172025491), attempt 1, passed required JVM/build and the one affected method on API29 and API35 (1/1 each, zero failures/errors/skips). Qualified app `4c8e2069257c741892b452ba74913782eac12da2`; check `88ee4804fff5330e1279f16f69172afff2b5a18b`. Both signed APKs, published archive hashes, raw method starts/completions, JUnit, clean package installs, heap receipts and required exits were independently reconciled. No runtime retry.

This route changes cancellation of a transient action-name draft. It does not alter rendering, project codecs or image export; no new pixel-output or whole-app qualification is claimed. Existing source, persistence and output evidence remains scoped to its original cases. The earlier guidance compile failure and correction remain in the #418 handoff.

Current-base READY [7682503060](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7682503060) binds exactly the three qualified leaves to actual #420 `c00c627e5858f4aa050293aadeea2c8366cf4b12`, head `0e41f8940b2152186979a857394576c5aa0b7f28`, tree `58208df8c86c4b230505f19cedba9dc6ba8ece34`. Root and independent review found no relevant changed dependency through #420's four GIF timing files; both Pro fixtures directly mount ProWorkspaceScreenContent and never enter those GIF routes. Full journey and carry limits are preserved in that receipt. Private runners and evidence stay off this PR. Sol alone owns Standard and integration. Handset, P09, Video and publication holds remain.
