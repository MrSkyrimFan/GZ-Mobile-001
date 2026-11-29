# Regular camera RAW variants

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
