# Isolated-group brightness range evidence

November 29, 2026. This is the scoped proof for brightness restrictions on an ordered point effect in an isolated Pro group. The existing sampler evaluates the range on the pixels entering that effect after preceding stages. The group retains separate Apply and Cancel, a guarded selection, and editable native ownership. The v65 native record requires a valid group brightness range. Existing v63/v64 records and layer RGB controls retain their prior form. Group RGB ranges, effect masks, spatial effects and pass-through remain outside this scope.

Exact tested application `63ed05b34c4890db4ea6c1aa33204be88a811780`, tree `40c9f884d2aa86c4ef374ce2e8433c2f4ce84e0c`, based on frozen integrated candidate `e771d75e78c192c00b83444b508564b392420765`. Wrapper `ab9929ebcc18fcb7bc3e214e6429a65a470fdd22` selected five ordinary mounted and codec tests and four targeted JVM tests on each API. All 5/5 and 4/4 passed. [Focused run](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46355876940).

| API | Raw archive | Verified SHA-256 |
| --- | --- | --- |
| Android 10 | [15348367753](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46355876940/artifacts/15348367753) | `5646a86a53caf9028dae9ca9686e6accd8ea564a68cbf25109c540bc2963139d` |
| Android 15 | [15347569859](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46355876940/artifacts/15347569859) | `80da8031e64acd48f3e27340975c09ab44f21246bed97c2a37bfb23b2a13704b` |

The actual group route distinguishes Threshold → ranged Invert from ranged Invert → Threshold with independently decoded black, white and transparent PNG pixels. It verifies Cancel, a stale Move action during the range draft, a single Apply checkpoint, exact decoded output after named reopen and the unchanged original. The v65 focused test verifies strict wire, exact legacy reset and rejection of older or malformed range claims. The inherited ordered v64 and layer RGB routes also passed. Clear was reviewed in source. The active canonical candidate does not include this staged increment.
