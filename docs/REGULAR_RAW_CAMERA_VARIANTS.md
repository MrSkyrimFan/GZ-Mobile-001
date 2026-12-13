# Regular camera RAW variants

## Catalog and native Batch

Catalog → **Import camera RAW…** uses the recorded make and model to select a registered NEF or CR2 decoder. Catalog v20 and native sRGB PNG16 Batch v18 retain the camera variant and original identity. The mounted Nikon D1H workflow verifies named edits, protected PNG16 export and retry, backup, authenticated relink, and mixed NEF/LinearRaw journal reopen at original and preset sizes. [PR #189](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/189) · [Android 10](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47646834443/artifacts/15986494378) · [Android 15](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47646834443/artifacts/15986459442).

## Nikon D1H uncompressed 12-bit NEF

Regular exposes **Open Nikon D1H NEF…** in the photo workspace Options. Pick a file created in the Nikon D1H uncompressed 12-bit RAW mode. Regular keeps the original file and develops the verified sensor rows using the existing high-precision photo controls. The admitted variant is `NIKON_D1H_UNCOMPRESSED_12`. [Nikon D1H technical specifications](https://www.nikonusa.com/p/d1h/25203/overview)

| Scope | Admitted variant |
| --- | --- |
| Camera identity | `NIKON CORPORATION` and `NIKON D1H` TIFF make/model fields |
| RAW layout | Big-endian classic TIFF, one full-resolution uncompressed BGGR CFA SubIFD, one unsigned packed 12-bit sample per stored pixel, bounded sequential strips |
| Geometry | 2012 × 1324 stored samples, normal orientation, 2000 × 1312 output after a six-pixel inset on each side |
| Scene data | Black level 0, white level 4095, bilinear demosaic in the full sensor neighborhood, recorded Nikon type-1 maker-note white-balance ratios |
| Color | Single Nikon D1H reference XYZ-to-camera matrix, parsed as-shot white adapted to D65 with Bradford, then linear sRGB or Display P3 |
| Native custody | Original content URI plus SHA-256, byte count and output dimensions. Native format `NIKON_D1H_NEF`, manifest version 8. The 16-bit sRGB PNG request uses `nikon-d1h-nef-to-srgb-png16-v1`. |
| Admitted size | At most 8 MiB before decode, with checked ranges and bounded directory entries. |
| Explicit limits | Other Nikon models, Nikon compressed RAW, arbitrary orientations, non-BGGR sensors, alternate maker-note white-balance encodings, and multi-image directory chains require additional support. DNG has its own mode and decoder. |

The color coefficients are the nine scalar values from Dave Coffin’s Nikon D1H record in dcraw 9.28, copyright 1997–2018 by Dave Coffin. The original notice permits all uses of the unrestricted material. The app uses that one numeric record. The TIFF parser and Bayer implementation are original Kotlin. Nikon’s embedded thumbnail and tone-processing settings are outside this sensor pipeline. [Original dcraw notice](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L17) · [Original D1H coefficients](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L7606) · [Nikon maker-note tag reference](https://exiftool.org/TagNames/Nikon.html)

## Physical sample and numerical witness

The automated Android proof uses one unchanged, camera-produced file in the test APK. The original sample repository record 5364 offers the fixture under CC0 1.0. The sample is 4,082,468 bytes with SHA-256 `d110b80a8b10a3a67b5cd1c15ef33f1a6397557b73d5d3f4e565739f0c072571` and Git blob `f34ebd1f2d599600b9645081e353c8fd4ef17100`. Its exact source archive records include the CCD RAW strips, a separate 160 × 120 RGB thumbnail, and four white-balance ratios 550/256, 319/256, 256/256, and 256/256. [Raw PIXLS sample index](https://raw.pixls.us/json/getrepository.php) · [Sample 5364](https://raw.pixls.us/getfile.php/5364/nice/Nikon%20-%20D1H%20-%2012bit%2012bit%20uncompressed%20%283%3A2%29.NEF) · [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)

An independent reader decoded each sensor code directly from its bit position. Independent interpolation, matrix inversion, white adaptation and 16-bit sRGB output calculations established the following +0.50 EV witnesses, among the seven used in the Android test.

| Cropped x, y | 16-bit sRGB |
| --- | --- |
| 0, 0 | 11991, 12375, 10186 |
| 55, 14 | 17822, 18779, 14167 |
| 1000, 654 | 56889, 44457, 35693 |
| 1999, 1311 | 57329, 56733, 54311 |

The APK runtime evidence has a separate gate. The Android test covers the actual picker, rejected compression marker, cancellation, exposure history, named reopen, rejection of a readable same-file destination alias, source preservation and final PNG samples. The targeted JVM tests cover strict packed values, bounds and cancellation.

## Nikon D2H uncompressed 12-bit NEF

Regular also exposes **Open Nikon D2H NEF…** in the photo workspace Options. This path supports only the registered D2H 12-bit uncompressed sensor variant. [Nikon D2H User's Manual](https://www.nikonusa.com/pdf/manuals/dslr/D2H_en.pdf)

| Scope | Admitted variant |
| --- | --- |
| Camera identity | `NIKON CORPORATION` and `NIKON D2H` TIFF make/model fields |
| RAW layout | Big-endian classic TIFF, one uncompressed GBRG CFA SubIFD, one unsigned packed 12-bit sample per pixel, bounded nonoverlapping strips. |
| Geometry | 2496 × 1648 stored samples, normal orientation. Regular centers the 2464 × 1632 Nikon nominal output frame at sensor x=16, y=8, keeping the Bayer phase and full-sensor interpolation neighbors. |
| Scene data | Full unsigned 12-bit code normalization at 4095 and bilinear demosaic. This code bound is not a measurement of the sensor's saturation point. |
| White balance | Big-endian Nikon type-2 maker note, ColorBalance revision 0102, bounded 264-byte field. Four unencrypted RGGB ratios; identical positive green values are required by this route. |
| Color | Nikon D2H reference XYZ-to-camera matrix, shot white adapted to D65 with Bradford, then linear sRGB or Display P3. |
| Native custody | Original content URI plus SHA-256, byte count and exact dimensions. Native format `NIKON_D2H_NEF`, manifest version 9. The 16-bit sRGB PNG request uses `nikon-d2h-nef-to-srgb-png16-v1`. |
| Limits | 8 MiB input, exact format geometry, bounded directories and read ranges. D2Hs, other camera models, compressed D2H, unsupported MakerNote revisions and alternate sensor layouts require their own evidence. |

The nine D2H calibration values are from the corresponding Dave Coffin dcraw 9.28 reference record under the same original unrestricted notice as the D1H record. The byte-order and channel mapping for the maker note also match the ExifTool primary implementation. The centered output crop is specific to this app. [D2H matrix in dcraw](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L7614) · [Nikon maker-note implementation](https://raw.githubusercontent.com/exiftool/exiftool/master/lib/Image/ExifTool/Nikon.pm#L2645)

The camera-produced D2H fixture is Raw PIXLS record 5632, offered under CC0 1.0. It is 6,351,288 bytes, with SHA-256 `27927b15a7145ceae6236b30472b533875d42e7bb2d8bf6f38e3a1babd80cd5b` and Git-blob identity `c2e8be070d99ebfcaa019d3422dd1f218b1371c4` for the complete original bytes. The physical TIFF has 97 strips of up to 17 rows, 63,648 bytes in a full strip, and 59,904 bytes in the final strip. ColorBalance values are RGGB `466,256,256,463`. The fixture is test evidence. It does not ship with the app's runtime assets. [Raw PIXLS sample index](https://raw.pixls.us/json/getrepository.php) · [Sample 5632](https://raw.pixls.us/getfile.php/5632/nice/Nikon%20-%20D2H%20-%2012bit%2012bit%20uncompressed%20%283%3A2%29.NEF) · [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)

An independent reader measured physical sensor codes and computed high-bit +0.50 EV values for the declared sRGB export, including low signed channels clipped only at SDR encoding, native crop boundaries, and pixels with all three color channels.

| Cropped x, y | 16-bit sRGB |
| --- | --- |
| 0, 0 | 19516, 21628, 0 |
| 1349, 201 | 65535, 64279, 26360 |
| 2343, 536 | 17461, 25004, 25479 |
| 2414, 804 | 31156, 30986, 25765 |
| 2463, 1631 | 16658, 17306, 0 |

## Canon EOS 350D lossless 12-bit CR2

In Regular, open **Options → Open Canon EOS 350D CR2…** and choose the camera original. Regular develops the registered sensor data and retains the source unchanged. [Canon EOS 350D manual](https://files.canon-europe.com/files/soft29409/Manual/EOS_350D_hardware_Eng_toc.pdf)

| Scope | Registered variant |
| --- | --- |
| Native format | `CANON_350D_CR2`, native manifest version 10 and exact sRGB PNG16 retry recipe `canon-350d-cr2-to-srgb-png16-v1` |
| Original | Little-endian CR2 v2, TIFF make `Canon` and model `Canon EOS 350D DIGITAL`, normal orientation |
| Bayer | 3,516 × 2,328 unsigned 12-bit samples, RGGB on the stored sensor, two vertical slices, exact SOF3 frame and scan, exact file end |
| Active output | 3,456 × 2,304, from the verified in-camera active bounds x=52, y=19. The original CFA phase and full-sensor interpolation neighbors remain in use. |
| Color | Model reference black 255 and white 4095. ColorData1 As Shot red, first green and blue and the reference XYZ-to-camera coefficients feed ICC Bradford adaptation. |
| Output | Actual original-size RGB16 sRGB PNG and managed Display P3 TIFF, retaining separate native history and named source identity |
| Explicit limits | Alternate model tags, orientation, sensor geometry, compression or ColorData encoding remain outside this registered variant. Verified crop dimensions are required for imported lens calibration. |

The CFA, black and white reference and matrix values match the primary RawSpeed camera record. The ColorData1 field and coefficient order match its implementation. The nine scalar values also appear in the unrestricted dcraw record. The app uses the existing Kotlin lossless JPEG and color pipelines. [RawSpeed camera record](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/data/cameras.xml) · [RawSpeed ColorData1](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/src/librawspeed/decoders/Cr2Decoder.cpp) · [dcraw data and notice](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/)

Raw PIXLS record 758 is the exact camera-produced CC0 source. It is 10,586,467 bytes with SHA-256 `8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38`. The diagnostic test APK only receives this exact source after host verification. The independent masked Bayer array is SHA-256 `78a48b8796257c32e92d5c8b6c79036f5cda65d232f5a6258eb3bbefe4dca9c5` from dcraw 9.28 and the existing Kotlin decoder with registered shape. Actual Android 10 and 15 checks compare ten separately derived pixel locations from the mounted source, including both sides of the original slice boundary, through native PNG16 and P3 TIFF16. [Original 758](https://raw.pixls.us/getfile.php/758/nice/Canon%20-%20EOS%20350D%20-%20RAW%20%283%3A2%29.CR2) · [CC0](https://creativecommons.org/publicdomain/zero/1.0/) · [Reference Bayer](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46249775829/artifacts/15305770408) · [Android 10](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46251832929/artifacts/15306667140) · [Android 15](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46251832929/artifacts/15306607665)

## Canon EOS 450D lossless 14-bit CR2

In Regular, choose **Options → Open Canon EOS 450D CR2…**. The registered mode develops the captured Bayer samples and retains the unchanged camera original. [Canon EOS Rebel XSi/EOS 450D manual](https://gdlp01.c-wss.com/gds/3/0300000933/01/EOSRXSi-EOS450D_EN.pdf).

| Scope | Registered variant |
| --- | --- |
| Native custody | `CANON_450D_CR2`, manifest version 11 and exact sRGB PNG16 retry recipe `canon-450d-cr2-to-srgb-png16-v1`. The owner records source identity, size and output dimensions. |
| Original | Little-endian CR2 v2, TIFF make `Canon`, model `Canon EOS 450D` and normal orientation. Up to 24 MiB with verified read ranges. |
| Sensor | 4,312 × 2,876 RGGB physical samples at 14 bits. Two complete 1,440-column slices and one 1,432-column slice. Exact unit-sampled, two-component lossless JPEG scan and exact RAW end. |
| Output | 4,272 × 2,848 nominal crop at sensor x=32, y=23. The demosaic keeps the full-sensor phase and surrounding samples. |
| Color | Canon ColorData4 version 5. Subtract each RGGB site's stored black before interpolating and use the stored normal white. Different as-shot green entries require a different calibration and are refused. Apply the verified as-shot neutral and camera matrix with the existing Bradford and D65 working spaces. |

Raw PIXLS record 1353 supplies the 17,582,091-byte camera original under CC0 1.0. The original SHA-256 is `e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a`. Independent dcraw decoding matched all 12,401,312 raw sensor codes. The row-major unsigned 16-bit big-endian code stream hashes to `9c4b8c80682d7f9d87888cb5c8c4a9bb96135e61cfd79f33e2404a3bbae0c32a`. The measured RGGB blacks are 1024/1023/1025/1025. Normal white is 15319 and the captured white-balance integers are 2114/1024/1024/1515. The nine calibration scalars follow the original unrestricted dcraw reference record. [Source registry](https://raw.pixls.us/json/getrepository.php) · [CC0 camera original](https://raw.pixls.us/getfile.php/1353/nice/Canon%20-%20EOS%20450D%20-%20RAW%20%283%3A2%29.CR2) · [dcraw reference source](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/) · [Independent sensor receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46255546039/artifacts/15307837023).

The actual Android Develop test verifies captured-source identity, wrong-model refusal, unequal-green refusal, Cancel, exposure history, exact named reopen, eleven independently calculated RGB16 sRGB PNG and Display P3 TIFF locations and unchanged originals. Both Android CI lanes provision the two registered Canon originals with exact hashes for instrumentation. The fixture assets stay outside the application APK. [Exact Android 10 raw receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46256658845/artifacts/15309170250) · [Exact Android 15 raw receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46256658845/artifacts/15309210193).

## Canon EOS 400D DIGITAL lossless 12-bit CR2

Choose **Options → Open Canon EOS 400D CR2…** to develop this camera original in Regular. The source stays unchanged and remains the owner of the native editing and export recipe. [Canon EOS Rebel XTi specifications](https://downloads.canon.com/cpr/software/camera/PWSHT_Line_SpringSum08.pdf)

| Scope | Registered variant |
| --- | --- |
| Native custody | `CANON_400D_CR2`, manifest version 12 and sRGB PNG16 retry recipe `canon-400d-cr2-to-srgb-png16-v1`. |
| Original | Little-endian Canon CR2 v2, model `Canon EOS 400D DIGITAL`, normal orientation, at most 16 MiB and a MakerNote at most 80 KiB. |
| Sensor | 3,948 × 2,622 RGGB physical samples, unsigned 12-bit, two 1,974-column slices, unit-sampled two-component lossless JPEG predictor 1. |
| Output | Nominal MakerNote crop of 3,888 × 2,592 at sensor x=52, y=23. Demosaic uses the stored sensor phase and original neighbors. |
| Color | The 796-word ColorData3 version 1 carries As Shot RGGB starting at word 63. This variant requires matching green gains. Reference black is 255 and white is 3726. Working color uses the pinned camera matrix and Bradford adaptation. |
| Explicit limits | Other model tags, orientation, compression, geometry and ColorData revisions require additional evidence. |

Raw PIXLS record 1764 provides the 10,968,989-byte original under CC0 1.0. Its exact SHA-256 is `0e752ddaf81795885efc6443c78e5fee4d5f8f00c8d979ef20e235424f98d595`. Its 76,646-byte MakerNote ends before the RAW directory. The decoder reads only the bounded directory and the two typed fields used for this profile. The measured As Shot RGGB gains are 2479/1024/1024/1393. Nikon and the other registered Canon variants retain their own reference data. [CC0 camera original](https://raw.pixls.us/getfile.php/1764/nice/Canon%20-%20EOS%20400D%20-%20RAW%20%283%3A2%29.CR2) · [License listing](https://raw.pixls.us/json/getrepository.php) · [RawSpeed ColorData reference](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/src/librawspeed/decoders/Cr2Decoder.cpp) · [Unrestricted dcraw calibration](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L17741)

An independent lossless JPEG reader counted all 10,351,656 physical Bayer codes. Their row-major, unsigned 16-bit big-endian stream has SHA-256 `b08a2cd6275bca1f37cf26459403065a94c86f0be4af0653d6ebe918ddc8ef91`. Independent Bayer interpolation, normalized color matrices, white adaptation and SDR transfer established eleven RGB16 anchors. They include the odd-origin crop edges and both sides of the slice seam. The owner-path test verifies the exact original, wrong-model and wrong-calibration refusal, Cancel, history, named reopen, and native 16-bit sRGB PNG and Display P3 TIFF. The original is provisioned into the Android test APK only.

## Canon EOS 40D full RAW

| Property | Supported boundary |
| --- | --- |
| Original | Raw PIXLS record 2101, camera-produced 3:2 full RAW, CC0 1.0. The original is fetched only for the Android test APK. |
| Sensor | 3,944 × 2,622 physical 14-bit RGGB samples. Unit-sampled two-component lossless JPEG, predictor 1, point transform 0, and physical slice widths 1,952 and 1,992. |
| Active crop | The camera's SensorInfo records origin (40, 23) and inclusive opposite corner (3,927, 2,614), producing 3,888 × 2,592 pixels. The renderer retains the physical CFA phase. |
| File bounds | Little-endian CR2 v2 with the exact recognized model and normal orientation, bounded ColorData version 3 with 692 words and matching greens, original no larger than 16 MiB. The validated JPEG strip excludes the camera's one terminal zero alignment byte. The padding allowance is confined to an odd strip end on this layout. |
| Calibration | RawSpeed's fixed black 1,021 and dcraw 9.28's white 16,224 and XYZ-to-camera matrix. The attached full RAW's As Shot RGGB gains are 1,921 / 1,171 / 1,171 / 2,241. |
| Excluded captures | EOS 40D sRAW, alternate sampling, crop or ColorData layouts, unsupported orientation, and trailing bytes beyond the admitted word alignment. |

The 10,931,826-byte source SHA-256 is `775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be`. An independent Huffman and predictor decode of all 10,341,168 Bayer samples yielded row-major unsigned big-endian 16-bit SHA-256 `28cc4f74b967f945d0c2d1542d810c5cdba242d464c37bbc7685bbb1f15ee963`. The run measured optical-black sample means of about 1,024.4–1,025.0 by channel. The calibration uses the published fixed black above. [Raw PIXLS registry](https://raw.pixls.us/json/getrepository.php) · [CC0 camera original](https://raw.pixls.us/getfile.php/2101/nice/Canon%20-%20EOS%2040D%20-%20RAW%20%283%3A2%29.CR2) · [Original EXIF receipt](https://raw.pixls.us/getfile.php/2101/exif/_MG_0153.CR2.exif.txt) · [RawSpeed sensor and ColorData](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/data/cameras.xml#L317) · [Unrestricted dcraw calibration](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L17721).

The Android fixture checks the full sensor digest, corrupt alignment refusal, the mounted Open command and source ownership, exposure Undo and Redo, a fresh Activity and named reopen, and eleven independently calculated 16-bit sRGB PNG and Display P3 TIFF anchors. The RGB16 anchors cover both sides of the physical slice seam and both active crop corners. The mounted EOS 40D case passed on Android 10 in app `87b18f842d88cb5a3f3134d133b4ffc136931982` and on Android 15 in app `b0db727a143ab6636e984fcb58dee934ec920274`. The final Android 15 run verified the same 10,931,826-byte CR2 before both opens, a fresh named owner after Activity recreation, exact saved project identity, and both 3888 × 2592 native exports. The test checks all eleven samples within one 16-bit code value per channel and rereads the unchanged original. The Android 15 raw archive `15362036970` rehashed SHA-256 `8cbfaee5d08b18998632badb21d085a3876ac610a3c201ea5cb069cf013c4dd5`. [Android 10 proof](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46381037310/job/141721617517) · [Final Android 15 proof](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46388072452).
  
Earlier Android 15 attempts separately recorded a named-owner timeout, an initial Open timeout on the app-private fixture route, and a PNG destination refusal after the actual named owner had committed. The final test uses the existing supported Downloads output route and preserves the private-source destination guard. The follow-on integration still requires its full exact candidate and merge qualification. [Initial attempt](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46381037310/job/141721617494) · [Owned-input diagnostic](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46383345631) · [Publication diagnostic](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46385745554).

## Canon EOS 30D lossless 12-bit CR2

In Regular, choose **Options → Open Canon EOS 30D CR2…** for normal-orientation full RAW. Canon specifies 12-bit RAW at 3504 × 2336. The application retains the exact original and uses its captured active rectangle. [Canon EOS 30D specifications](https://global.canon/en/c-museum/product/dslr792.html)

| Item | Registered scope |
| --- | --- |
| Native custody | `CANON_30D_CR2`, manifest version 15 and exact sRGB PNG16 retry recipe `canon-30d-cr2-to-srgb-png16-v1` |
| Sensor and crop | 3596 × 2360 RGGB storage, active rectangle (84, 19), 3504 × 2336 |
| Lossless encoding | Normal-orientation little-endian CR2 v2. Two unit-sampled JPEG components, 12-bit predictor 1, point transform 0, one 1798-wide slice and one 1798-wide remainder. The verified RAW strip ends at EOF. |
| Color | ColorData revision 1, 796 words, As Shot RGGB 2009/1024/1024/1783. Fixed black 127, white 3398, and the XYZ-to-camera matrix for this model. |

Raw PIXLS record 1791 offers the camera original under CC0 1.0. It is 9,254,110 bytes with SHA-256 `fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f`. Only the Android test APK provisions the negative, after checking that digest. RawSpeed publishes the fixed black/white record and the same calibration matrix as unrestricted dcraw 9.28. The app's active rectangle comes from the negative's SensorInfo and matches Canon's output dimensions. [Raw PIXLS license and hash registry](https://raw.pixls.us/json/getrepository.php) · [Original 1791](https://raw.pixls.us/getfile.php/1791/nice/Canon%20-%20EOS%2030D%20-%20RAW%20%283%3A2%29.CR2) · [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) · [RawSpeed EOS 30D record](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/data/cameras.xml#L267) · [dcraw 9.28 coefficients](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/#L17719)

An independent canonical Huffman and predictor calculation decoded all 8,486,560 Bayer codes. The row-major unsigned 16-bit big-endian lattice SHA-256 is `1615eed825767d9d715271295d648da4050836135d84e988563547c49d60eba8`. Masked-column channel means are 127.98–128.08. Eleven independently calculated sRGB and Display P3 RGB16 witnesses cover the output corners, both sides of the slice boundary and colored interior points at +0.5 EV. The mounted test exercises the real picker, wrong-camera refusal, Cancel, exposure edit, exact named source after Activity recreation, and independent PNG/TIFF output readers. The bounded full-RAW route passed the retained Android 10 method and the separate corrected Android 15 method. The earlier Android 15 restored-editor timeout remains in the record. [Android 10 scoped result](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46449449313) · [Android 15 affected check](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46452288164). Lens-calibration qualification remains separate.

## Canon EOS 1000D lossless 12-bit CR2

Choose **Options → Open Canon EOS 1000D CR2…** for the declared full RAW variant. The 1000D original remains the native owner. It develops to 3,888 × 2,592 using the existing PNG16 sRGB and TIFF16 Display P3 writers. [Canon EOS 1000D specifications](https://global.canon/en/c-museum/product/dslr798.html).

| Property | Supported boundary |
| --- | --- |
| Model and custody | Exact `Canon EOS 1000D` Model and Canon Make, normal orientation, native version 16, sRGB retry recipe `canon-1000d-cr2-to-srgb-png16-v1`. The protected writer verifies the original and refuses a provider alias. |
| Sensor and active crop | 3,948 × 2,622 12-bit RGGB codes, Camera SensorInfo origin (52, 23) and inclusive corner (3,939, 2,614). |
| Lossless scan | Two unit-sampled components, predictor 1, point transform zero, slice fields `1, 1964, 1984`, precise JPEG EOI and no trailing file material. |
| Calibration | 1,227-word ColorData4 v5, As Shot gains, equal green gains, and median black level independently measured from the first 41 masked sensor columns for each RGGB site. The 12-bit sensor does not use the higher-scale black and white metadata fields. White is dcraw's 3,651 setting. The nine XYZ-to-camera numbers match RawSpeed and dcraw. |
| Excluded inputs | Untested regional aliases, other makers and camera tags, non-normal orientation, alternate geometry, ColorData revisions, unequal green gains, and compressed formats other than the registered lossless scan. |

The CC0 Raw PIXLS item 1616 is 10,994,015 bytes with SHA-256 `08b0843a7968315b68bd3c71a96c952ebf275d5b5eba4b6094ae8b103522584c`. Test preparation verifies that hash. Production carries the Kotlin decoder and camera characterization. The specimen is provisioned as an Android test asset. [Registry and specimen license](https://raw.pixls.us/json/getrepository.php) · [Original 1616](https://raw.pixls.us/getfile.php/1616/nice/Canon%20-%20EOS%201000D%20-%20RAW%20%283%3A2%29.CR2) · [RawSpeed camera data and masked area](https://raw.githubusercontent.com/darktable-org/rawspeed/develop/data/cameras.xml#L1273) · [Unrestricted dcraw record](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/).

The independently decoded 10,351,656-code row-major big-endian sensor lattice has SHA-256 `7cd016f8b9e6fe23b12612170a3c81e555c76dfddfdd36134077cea9964c1f24`. The captured gain values are 2503/1024/1024/1407 and the masked-site medians are 256/255/256/256. Eleven independent RGB16 anchors at +0.5 EV include both sides of the slice seam, corners and chromatic interior positions. The mounted test covers actual picker adoption, same-output-dimensions wrong-model refusal, Cancel, named Activity recreation, protected PNG retry, TIFF delivery and original-byte custody. The declared full-RAW route passed both Android tiers in the focused run and retained integrated scope. [Focused check](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46616648399) · [Integrated result](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/96). The distinct named-open diagnostic and lens-calibration scope retain their own evidence.

## Canon EOS 20D lossless 12-bit CR2

Choose **Options → Open Canon EOS 20D CR2…** to develop this full-resolution RAW. Named work retains the original content URI, SHA-256, byte count and output size. [Canon EOS 20D specifications](https://global.canon/en/c-museum/product/dslr786.html)

| Property | Registered scope |
| --- | --- |
| Identity and bounds | Canon Make, exact `Canon EOS 20D` Model, normal orientation, little-endian CR2 v2 with an original no larger than 16 MiB. |
| Native custody | `CANON_20D_CR2`, native manifest version 18, protected sRGB PNG16 retry recipe `canon-20d-cr2-to-srgb-png16-v1`, and managed Display P3 TIFF16. |
| Sensor and crop | 3596 × 2360 stored 12-bit RGGB samples with the captured 3504 × 2336 rectangle at (84, 19). Interpolation retains the original CFA phase and sensor neighbors. |
| Lossless scan | One unsliced 1798 × 2360 SOF3 frame with two unit-sampled components, predictor 1, point transform 0 and exact JPEG EOI. |
| Footer | MakerNote `0x0083` locates the 160-byte Original Decision Data v2 footer at the end of the tagged RAW strip. The reader checks its four ranges against the strip and the TIFF orientation and metadata-offset fields. The footer reaches EOF and its authentication values are opaque. |
| Color | 582-word ColorData1, As Shot RGGB at word 25 with matching greens, fixed reference black 126 and white 4095, and the EOS 20D XYZ-to-camera matrix. |
| Excluded inputs | Other camera models and orientations, sliced or alternate RAW geometries, different ColorData layouts, and other footer layouts. |

Raw PIXLS record 1018 supplies the **7,489,116-byte** camera original under **CC0 1.0**. Its SHA-256 is `db78660d48589130d99e0bc621424851eb0f84df052634fb5bc89c7a02fe7033`. The fixture provisioning script verifies the size and digest and stages the original only in Android test assets. [Raw PIXLS registry](https://raw.pixls.us/json/getrepository.php) · [Original 1018](https://raw.pixls.us/getfile.php/1018/nice/Canon%20-%20EOS%2020D%20-%20RAW%20%283%3A2%29.CR2) · [EXIF receipt](https://raw.pixls.us/getfile.php/1018/exif/IMG_3893.CR2.exif.txt) · [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)

An independent Huffman and predictor decode counted all 8,486,560 raw codes. The row-major unsigned big-endian 16-bit sensor lattice has SHA-256 `fdf70777cc5e703d2b6da417d4926da3fe0bafe08d9efb1bb1c48711c14073a3`. The specimen records gains 1774/1144/1144/2487 and masked-site medians 128/128/128/128. The renderer uses the published fixed reference black 126. The nine matrix coefficients come from the unrestricted dcraw 9.28 record and agree with RawSpeed. [RawSpeed camera record](https://github.com/darktable-org/rawspeed/blob/develop/data/cameras.xml#L249-L270) · [dcraw calibration and notice](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/) · [ExifTool footer reference](https://raw.githubusercontent.com/exiftool/exiftool/master/lib/Image/ExifTool/Canon.pm#L11413)

Independent bilinear interpolation, Bradford adaptation and SDR transfer at +0.50 EV produced eleven RGB16 witnesses. Both Android versions verified the camera original through source admission and refusal, Activity recreation, named reopen, a protected destination retry, PNG16 and P3 TIFF16, and exact source custody. The EOS 20D method also passed in the later 990-method integrated candidate. [Android 10](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47067527602/artifacts/15701220658) · [Android 15](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47067527602/artifacts/15700251825) · [Integrated candidate](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47459672737).

| Cropped x, y | sRGB PNG16 | Display P3 TIFF16 |
| --- | --- | --- |
| 0, 0 | 35266, 27257, 21728 | 34016, 27571, 22498 |
| 1714, 1150 | 16581, 15571, 17232 | 16407, 15606, 17107 |
| 3503, 2335 | 17589, 12978, 16775 | 16875, 13161, 16548 |

## Sony A7S III uncompressed 14-bit ARW

Choose **Options → Open Sony A7S III ARW…**. The registered route accepts the tagged ILCE-7SM3 full-frame uncompressed variant at normal orientation. Its little-endian 14-bit samples occupy 16-bit words in a single 4288 × 2848 strip. The active crop starts at (12, 8) and delivers 4240 × 2832.

Regular reads the plain RGGB black-level and as-shot gain records and the declared TIFF WhiteLevel. Sample #5417 has black 512, as-shot gains 2554 / 1024 / 1024 / 1472 and declared white 16383. The color conversion uses the Sony ILCE-7SM3 numeric XYZ-to-camera reference in the pinned LibRaw table. The decoder uses the tagged native sensor strip.

The camera original is 26,533,888 bytes with SHA-256 `876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1`. Raw PIXLS licenses record #5417 CC0 1.0. The fixture is provisioned only for tests. [Raw PIXLS camera original](https://raw.pixls.us/getfile.php/5417/nice/Sony%20-%20ILCE-7SM3%20-%2014bit%2014bit%20uncompressed%20%283%3A2%29.ARW) · [Pinned LibRaw calibration table](https://github.com/LibRaw/LibRaw/blob/db16f5e6c681b37225c7ab5c1f6fa987a0b630ad/src/tables/colordata.cpp).

The signed proof checks normal import, unsupported compressed encoding refusal, named v26 reopen, independent RGB16 samples in sRGB PNG and Display P3 TIFF, and the original digest after delivery. Other Sony encodings and camera models remain outside this registered variant. [API 29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47719224567/artifacts/16016853618) · [API 35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47719224567/artifacts/16017615488).

Lens calibration accepts exact active crops for the registered Sony A7S III ARW and six additional Canon CR2 variants. Both Android tiers exercise the actual Sony original, uncropped-grid refusal, editable calibration, named reopen and independently decoded PNG16. The new Canon admission paths retain their exact crop–size checks and require their own mounted coverage. [API 29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47726081952/artifacts/16019624407) · [API 35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47726081952/artifacts/16019908401).

## Canon EOS 500D, Rebel T1i and Kiss X3 full RAW

Regular exposes **Open Canon 500D, T1i or Kiss X3 CR2…** for the registered full-RAW camera identities. It develops the sensor samples through the existing high-precision controls and preserves the verified original and named edits. [Canon EOS 500D specifications](https://asia.canon/en/support/6200041100)

| Scope | Admitted format |
| --- | --- |
| Camera and container | `Canon` and one of `Canon EOS 500D`, `Canon EOS REBEL T1i` or `Canon EOS Kiss X3`, little-endian CR2 v2, normal orientation, RAW strip ending at file end |
| Sensor lattice | 4832 × 3204 stored RGGB sites, active crop origin (72, 31), 4752 × 3168 developed pixels |
| RAW scan | 14-bit lossless JPEG SOF3, 1208 × 3204 with four unit-sampled components, predictor 1, point transform 0, slice widths 1616, 1616 and 1600 |
| Color | Registered ColorData4 version 7, per-site black and normal white levels, captured white balance and D65-adapted camera matrix |
| Custody | Exact original URI, SHA-256, length and crop in standalone native manifest v39. The declared source ceiling is 24 MiB. |

Raw PIXLS sample 911 is a CC0 1.0 camera original. Its 19,156,997 bytes hash to `0b57eb8b0dece6f63d4ea61660279488121c9a0aa250113852fa84c051c6da3e`. The original contains as-shot gains 2351/1024/1024/1382, black levels 1023/1024/1024/1024 and normal white 14000. The build fixture verifies both length and digest. Independent lossless decoding checked every sensor code through the exact scan end. Seven color anchors on the 528 × 352 output span both slice boundaries using the shipped geometric and color policy. [Raw PIXLS sample 911](https://raw.pixls.us/getfile.php/911/nice/Canon%20-%20EOS%20500D%20-%20RAW%20%283%3A2%29.CR2) · [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) · [ExifTool ColorData4](https://github.com/exiftool/exiftool/blob/master/lib/Image/ExifTool/Canon.pm#L8599-L8617) · [dcraw 9.28 reference matrix](https://sources.debian.org/src/dcraw/9.28-2/dcraw.c/)

The final mounted result on both Android tiers covers the actual file picker, wrong-model refusal, exposure, exact named reopen, and independent RGB16 values from the sized sRGB PNG and Display P3 TIFF. The 40D control also passed. Representative handset memory and sustained performance require physical evidence. [Affected Android result](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48270398889)

Regional originals use the same verified crop, CFA layout, scan geometry and v39 format. Each fixture retains the captured calibration and independent resized sRGB/Display P3 anchors.

| CC0 original | Exact bytes | SHA-256 | As-shot RGGB |
| --- | ---: | --- | --- |
| [Rebel T1i 1222](https://raw.pixls.us/getfile.php/1222/nice/Canon%20-%20EOS%20Rebel%20T1i%20-%20RAW%20%283%3A2%29.CR2) | 23,440,801 | `19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3` | 2180 / 1024 / 1024 / 1389 |
| [Kiss X3 1258](https://raw.pixls.us/getfile.php/1258/nice/Canon%20-%20EOS%20Kiss%20X3%20-%20RAW%20%283%3A2%29.CR2) | 22,438,430 | `bf089ee834e39316d803488b404ca39846e4ba65a6d65603ffc57052cfdebd3e` | 2260 / 1024 / 1024 / 1383 |

Both files use per-site black 1023 / 1023 / 1024 / 1024 and normal white 14000. Independent decoding checked 15,481,728 CFA codes and exact scan end per source. Six resized color anchors per source cover both slice boundaries. The mounted results use the actual Android picker, authored Exposure, exact original and named reopen, verified custom dimensions and independently decoded sRGB PNG16 and Display P3 TIFF16. Provider-byte verification permits reuse of a same-source mounted sensor on named reopen without a second decoded allocation. [Android 10](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48280662608/artifacts/16273401620) · [Android 15](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48280662608/artifacts/16272668100). Physical handset memory and sustained performance remain unmeasured by these receipts.
