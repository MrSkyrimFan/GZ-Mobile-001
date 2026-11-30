# Paired DNG and verified GIF source timing

November 29, 2026. The two scoped changes are queued outside the active [combined candidate](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46343008309).

The focused application `55f37a408165379392daf421282633447dd9b2bb` has tree `0622e43bdc0de91c21ff34f908ac74025934a016`. Workflow wrapper `98527d79cacfeb3c64255c8c48a26585829197eb` verified both values. The exact focused run passed 12/12 mounted DNG, 1/1 verified GIF output and 42/42 targeted JVM checks per API. JVM coverage includes five DNG color transform, 31 DNG sensor and six native Regular source checks. [Focused run](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46344068104).

| Evidence | Android 10 | Android 15 |
| --- | --- | --- |
| Raw archive | [15342709737](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46344068104/artifacts/15342709737) | [15343787510](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46344068104/artifacts/15343787510) |
| Verified archive SHA-256 | `0b79589e872244fafdff826823bb0abd636f91c662c6c164379ce2d60b271bb4` | `bcae173c8e2450c2c61004db91e5b5b057fc2053d3e34bd729b082e5add0f104` |
| Archive bytes | 27,310 | 32,396 |
| Source verification | 23 ms | 35 ms |
| Export start to app picker request | 6,044 ms | 4,866 ms |
| Fixture registry reached | 6,813 ms | 5,559 ms |
| Completion observed | 7,073 ms | 5,754 ms |

Regular's native DNG path now conditionally admits two distinct named Standard A, D55 or D65 calibrations. It checks paired calibration matrices, interpolates using reciprocal color temperature and requires convergence for captured neutral. The fitted white-point range is 1,000–15,000 K. The existing single-calibration and ForwardMatrix exposure paths retain their prior conventions. The independent oracle covers both endpoints and a reversed-order interior point in linear sRGB and Display P3. The mounted route checks paired forward and camera calibration, unchanged work on incomplete replacement, independently decoded PNG16 and byte-identical named re-export. Triple, custom and other camera profile variants remain outside the focused scope. [Adobe DNG specification](https://helpx.adobe.com/content/dam/help/en/photoshop/pdf/DNG_Spec_1_7_1_0.pdf).

The GIF fixture used the existing 1080 × 1920 video with an authenticated source fingerprint. Both runs verified 80 GIF frames and 2,670 ms total hold time, independently decoded frame witnesses and the checked provider result. Both output sizes were 995,576 bytes. The recorded milestones distinguish source verification, the app's picker request and the fixture's activity-result registry. F03 still requires the historical or equivalent physical handset, provider, source and recipe evidence with actual picker visibility. This scope grants no handset, integrated candidate, workspace or release approval.
