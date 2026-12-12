## Why this change is needed

An otherwise eligible isolated Group repair target cannot sample a separate feathered root photo because the sampler rejects root membership. The existing renderer already supports that mask path.

## What changes

`ProCloneStackSample` admits unrotated feathered Rectangle, Ellipse and Freehand root donors when the repair target is inside an eligible isolated Group. Root-target admission keeps its previous boundary. Native placement, source ownership, precision, rotation, both Upright protections and participant/opaque/memory limits stay intact. Rendering and storage are unchanged.

`ProMaskedDonorTest` adds 24 mounted workflows covering all three shapes, both polarities, Clone/Heal and Current and below/Visible. Current and below uses a donor below the target Group; Visible uses a donor above it. Each case also independently renders both scopes and verifies excluded upper-root ownership. Literal geometry and partial-coverage witnesses distinguish the actual mask from its bounding box. The workflow covers source-mutation cancellation, opaque refusal, stored donor arrays, real mask inversion, Undo/Redo, frozen named reopen, explicit Clone resampling, Heal rearm, decoded PNG and original bytes.

Four inherited root-refusal assertions are replaced with admission controls. The complete 50-method scope includes their 24 affected inherited workflows and two existing rotated-root controls. All other inherited fixture bytes reconstruct exactly.

## Exact source and qualification

- Application: `3aab22b3bca94bc6341951b63a40970cc6dca206`, tree `8d43b9befd0f6d0a4f58384e5bb1533c66889ce3`.
- Application base: actual #364 `bc574efa54739fedcd97990c2da8e66f362ee7b4`.
- Check: `f306d76593885a59656228b36006be26fbb38e66`.
- [Signed qualification run 49019806116](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49019806116): **in progress**; runtime results must be filled from verified receipts before PR submission.
- Complete application/check binding, production, fixture and geometry reviews: CLEAR.
- Standard and actual merge remain pending Sol's serial integration.

The new root path needs two sequential full-artboard ARGB scratch surfaces. The unchanged 3,000,000-pixel canvas cap bounds their additional scratch at 24,000,000 bytes, below 32 MiB. Ordinary root feathers are not included in `groupScratchBytes`; the independent sampler cap supplies this bound. The existing child/ancestor Group calculation remains unchanged. This is an additional scratch proof, not total process-memory or physical-device capacity credit.

Prior Rectangle/Ellipse/Freehand receipts and failures retain their original inputs. Broader P09 and handset gates remain open. APK held.
