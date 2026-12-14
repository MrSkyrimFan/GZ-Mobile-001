#!/usr/bin/env python3
"""Independent numerical reference for the licensed Raw PIXLS Sony #5417 fixture.

This program reads TIFF/CFA bytes itself. It imports no application source, image
decoder, color engine, or resize engine. NumPy supplies matrix solves only.
The declared camera/crop/Bradford/resize/transfer contract was inspected remotely
at immutable GZ commit 6a51c2c116599ac62a5d9af627d2fea5ccda156b.
RGB-primary matrices are independently derived from chromaticities, not copied
from the production XYZ-to-RGB constants. Bilinear Bayer values use color masks
over 3x3 measured neighborhoods. The primary oracle uses Float64; a separately
reported Float32-boundary calculation measures the contract's rounding effect.
"""

import argparse
import datetime
import hashlib
import json
import math
from pathlib import Path
import platform
import struct

import numpy as np


COMMIT = "6a51c2c116599ac62a5d9af627d2fea5ccda156b"
BASE = "https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/" + COMMIT + "/"
EXPECTED_RAW_SHA256 = "876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1"
EXPECTED_RAW_BYTES = 26533888
CAMERA_MATRIX = np.array([[.6912, -.2127, -.0469],
                          [-.4470, 1.2175, .2587],
                          [-.0398, .1478, .6492]], dtype=np.float64)
BRADFORD = np.array([[.8951, .2664, -.1614],
                     [-.7502, 1.7135, .0367],
                     [.0389, -.0685, 1.0296]], dtype=np.float64)
D65_XY = (.3127, .3290)
PRIMARIES = {"sRGB": ((.64, .33), (.30, .60), (.15, .06)),
             "DisplayP3": ((.68, .32), (.265, .69), (.15, .06))}
EXPOSURE_EV = .5
GAIN = 2 ** EXPOSURE_EV
OUT_SIZE = (1060, 708)
POINTS = ((0, 0), (25, 25), (250, 250), (750, 500), (1049, 699), (1059, 707))
PREVIOUS = (
    ((0, 0), (24005, 24445, 27518), (24084, 24431, 27254)),
    ((1, 0), (23776, 24795, 27595), (23961, 24762, 27344)),
    ((88, 92), (34739, 34242, 35701), (34651, 34259, 35582)),
    ((988, 992), (38751, 37278, 38448), (38495, 37329, 38370)),
    ((4160, 2792), (7841, 5187, 4979), (7434, 5293, 5055)),
    ((4161, 2793), (6674, 5529, 5531), (6484, 5570, 5552)),
)
RAW_CROSSCHECKS = {(12, 8): 1051, (13, 8): 1938, (12, 9): 1916,
                   (13, 9): 1631, (100, 100): 1635,
                   (1000, 1000): 1904, (4172, 2800): 562}
SOURCES = {
    "camera_record": {"url": BASE + "docs/REGULAR_RAW_CAMERA_VARIANTS.md#L193",
                      "blob": "25caac85586a2dcb7be080917f797f0d7cb762c1"},
    "calibration_and_bayer_contract": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/RegularRawCameraCapability.kt#L188",
                      "blob": "551eda25c426636a995789e3ec65262693412575"},
    "tag_schema": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/SonyTaggedArwSensor.kt#L63",
                      "blob": "09722e997bef7ae8b74cca54cd462c9c5aef6539"},
    "color_contract": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/DngColorTransform.kt#L309",
                      "blob": "5b7b633d7b9efd8f5dfe0d9f31256212f79f7695"},
    "linear_resize_contract": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/RegularPrecisionDelivery.kt#L189",
                      "blob": "e34e0d0f16a3999140cb758f8bc57b938acf55cc"},
    "fit_fill_bounds": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/ImageExportWriter.kt#L34",
                      "blob": "f019889d70d96873b155d25af52d6d3254ceb05f"},
    "previous_six_literal_anchors": {"url": BASE + "app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidRegularSonyA7sIiiArwRouteTest.kt#L336",
                      "blob": "9c765af7581d10ce7aeb55879bbb55ac23de6f93"},
    "icc_byte_contract": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/PrecisionWorkingProfiles.kt#L6",
                      "blob": "9cd9687863721eef1eb37c5305602bb04c4df65f"},
    "tiff_contract": {"url": BASE + "app/src/main/java/com/greenezone/gzphotoeditor/editor/PrecisionTiff16.kt#L122",
                      "blob": "f643152586962118aaf37d4c24ec91f6bb198dab"},
}


def xyz_from_xy(xy):
    x, y = xy
    return np.array([x / y, 1.0, (1 - x - y) / y], dtype=np.float64)


def independently_derived_rgb_to_xyz(primaries):
    unscaled = np.column_stack([xyz_from_xy(xy) for xy in primaries])
    return unscaled @ np.diag(np.linalg.solve(unscaled, xyz_from_xy(D65_XY)))


def read_ifd(data, offset):
    count, = struct.unpack_from("<H", data, offset)
    assert 0 < count <= 128
    result = {}
    widths = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 7: 1, 8: 2, 9: 4, 10: 8}
    formats = {1: "B", 3: "H", 4: "I", 8: "h", 9: "i"}
    for index in range(count):
        at = offset + 2 + index * 12
        tag, typ, size, indirect = struct.unpack_from("<HHII", data, at)
        assert tag not in result and typ in widths
        length = size * widths[typ]
        start = at + 8 if length <= 4 else indirect
        assert 0 <= start <= len(data) - length
        payload = data[start:start + length]
        if typ in formats:
            value = list(struct.unpack("<" + str(size) + formats[typ], payload))
        elif typ == 2:
            value = payload.rstrip(b"\0").decode("ascii")
        elif typ in (5, 10):
            fmt = "I" if typ == 5 else "i"
            pairs = struct.unpack("<" + str(size * 2) + fmt, payload)
            value = [list(pairs[i:i + 2]) for i in range(0, len(pairs), 2)]
        else:
            value = payload.hex()
        result[tag] = {"type": typ, "count": size, "entry_offset": at,
                       "data_offset": start, "values": value}
    return result


def encode_sdr16(linear):
    clipped = np.clip(np.asarray(linear, dtype=np.float64), 0.0, 1.0)
    encoded = np.where(clipped <= .0031308, 12.92 * clipped,
                       1.055 * np.power(clipped, 1 / 2.4) - .055)
    # Kotlin roundToInt rounds positive half ties upward, not ties-to-even.
    return np.floor(encoded * 65535 + .5).astype(np.int64)


def build_icc_contract(space):
    """Pack the published ICC contract for a literal-byte hash, without app code.

    This is metadata guidance, not part of the independent pixel oracle. Tests
    should inspect the exported ICC and use this literal hash; they must not call
    PrecisionWorkingProfiles.bytes to manufacture their expected profile.
    """
    columns = {"sRGB": ((28576, 14581, 912), (25239, 46983, 6361), (9375, 3972, 46788)),
               "DisplayP3": ((33759, 15807, -69), (19135, 45366, 2745), (10296, 4363, 51385))}[space]
    def fixed(kind, values, function=None):
        head = kind.encode("ascii") + bytes(4)
        if function is not None:
            head += struct.pack(">HH", function, 0)
        return head + struct.pack(">" + "i" * len(values), *values)
    def localized(value):
        text = value.encode("utf-16be")
        return b"mluc" + bytes(4) + struct.pack(">II", 1, 12) + b"enUS" + struct.pack(">II", len(text), 28) + text
    curve = fixed("para", (157286, 62119, 3417, 5072, 2651), 3)
    desc = "GZ Editor Pro " + ("Display P3" if space == "DisplayP3" else "sRGB")
    tags = [("desc", localized(desc)), ("cprt", localized("Copyright 2026 Greenezone Software LLC")),
            ("wtpt", fixed("XYZ ", (63190, 65536, 54061))),
            ("chad", fixed("sf32", (68674, 1502, -3291, 1939, 64912, -1119, -606, 988, 49262)))]
    tags += [(name, fixed("XYZ ", values)) for name, values in zip(("rXYZ", "gXYZ", "bXYZ"), columns)]
    tags += [(name, curve) for name in ("rTRC", "gTRC", "bTRC")]
    offsets, cursor = {}, 132 + 12 * len(tags)
    for _, payload in tags:
        if payload not in offsets:
            offsets[payload] = cursor
            cursor += (len(payload) + 3) // 4 * 4
    data = bytearray(cursor)
    struct.pack_into(">I", data, 0, cursor)
    struct.pack_into(">I", data, 8, 0x04300000)
    data[12:24] = b"mntrRGB XYZ "
    struct.pack_into(">6H", data, 24, 2026, 11, 28, 0, 0, 0)
    data[36:40] = b"acsp"
    struct.pack_into(">3i", data, 68, 63190, 65536, 54061)
    struct.pack_into(">I", data, 128, len(tags))
    for i, (name, payload) in enumerate(tags):
        struct.pack_into(">4sII", data, 132 + i * 12, name.encode("ascii"), offsets[payload], len(payload))
        data[offsets[payload]:offsets[payload] + len(payload)] = payload
    profile_id = hashlib.md5(data).digest()
    data[84:100] = profile_id
    struct.pack_into(">I", data, 44, 1)
    struct.pack_into(">I", data, 64, 1)
    return {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
            "profile_id_md5_hex": profile_id.hex(), "version": "4.3",
            "class": "mntr", "data_space": "RGB ", "pcs": "XYZ ",
            "signature": "acsp", "flags": 1, "rendering_intent": 1,
            "d50_s15fixed16": [63190, 65536, 54061],
            "colorant_columns_s15fixed16": columns,
            "chad_s15fixed16": [68674, 1502, -3291, 1939, 64912, -1119, -606, 988, 49262],
            "parametric_trc_type": 3, "trc_s15fixed16": [157286, 62119, 3417, 5072, 2651],
            "tag_table": [{"signature": name, "offset": offsets[payload], "bytes": len(payload)} for name, payload in tags],
            "status": "Independent packing of declared immutable metadata contract; not an exported-file observation"}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--raw", type=Path, default=Path(__file__).with_name("sony5417.arw"))
    parser.add_argument("--out", type=Path, default=Path(__file__).with_name("ARW_REF.json"))
    args = parser.parse_args()
    data = args.raw.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    assert digest == EXPECTED_RAW_SHA256 and len(data) == EXPECTED_RAW_BYTES
    assert data[:4] == b"II*\0"
    root = read_ifd(data, struct.unpack_from("<I", data, 4)[0])
    raw_offset = root[330]["values"][0]
    tags = read_ifd(data, raw_offset)
    v = lambda tag: tags[tag]["values"]
    assert root[271]["values"] == "SONY" and root[272]["values"] == "ILCE-7SM3"
    assert root[274]["values"] == [1]
    assert [v(t)[0] for t in (259, 258, 262, 277, 284)] == [1, 14, 32803, 1, 1]
    sensor_w, sensor_h = v(256)[0], v(257)[0]
    crop_x, crop_y = v(50719)
    width, height = v(50720)
    assert (sensor_w, sensor_h, crop_x, crop_y, width, height) == (4288, 2848, 12, 8, 4240, 2832)
    assert v(33421) == [2, 2] and v(33422) == [0, 1, 1, 2]
    strip, length = v(273)[0], v(279)[0]
    assert length == sensor_w * sensor_h * 2 and strip + length <= len(data)
    mosaic = np.frombuffer(data, dtype="<u2", count=sensor_w * sensor_h, offset=strip).reshape(sensor_h, sensor_w)
    black = np.asarray(v(0x7310), dtype=np.float64).reshape(2, 2)
    white = v(50717)[0]
    gain_words = v(0x7313)
    assert black.tolist() == [[512, 512], [512, 512]] and white == 16383
    assert gain_words == [2554, 1024, 1024, 1472]
    gains = np.array([gain_words[0] / np.mean(gain_words[1:3]), 1.0,
                      gain_words[3] / np.mean(gain_words[1:3])])
    neutral = 1.0 / gains
    measured = [{"sensor_xy": list(p), "measured": int(mosaic[p[1], p[0]]), "prior_literal": n}
                for p, n in RAW_CROSSCHECKS.items()]
    assert all(p["measured"] == p["prior_literal"] for p in measured)

    camera_to_xyz = np.linalg.solve(CAMERA_MATRIX, np.eye(3))
    source_white = np.linalg.solve(CAMERA_MATRIX, neutral)
    source_white_unit_y = source_white / source_white[1]
    cone_scales = (BRADFORD @ xyz_from_xy(D65_XY)) / (BRADFORD @ source_white_unit_y)
    adaptation = np.linalg.solve(BRADFORD, np.diag(cone_scales) @ BRADFORD)
    rgb_to_xyz = {name: independently_derived_rgb_to_xyz(p) for name, p in PRIMARIES.items()}
    transforms = {name: np.linalg.solve(matrix, adaptation @ camera_to_xyz @ np.diag(neutral))
                  for name, matrix in rgb_to_xyz.items()}
    cfa = np.asarray(v(33422)).reshape(2, 2)

    def camera_pixel(x, y):
        sx, sy = x + crop_x, y + crop_y
        yy, xx = np.mgrid[sy - 1:sy + 2, sx - 1:sx + 2]
        raw_patch = mosaic[yy, xx].astype(np.float64)
        floor = black[yy % 2, xx % 2]
        normalized = (raw_patch - floor) / (white - floor)
        colors = cfa[yy % 2, xx % 2]
        channel_values = []
        for channel in range(3):
            # A measured center is retained. Missing channels average only their
            # nearest color sites in the 3x3 CFA neighborhood.
            sites = normalized[colors == channel]
            value = normalized[1, 1] if colors[1, 1] == channel else np.mean(sites)
            channel_values.append(value)
        return np.asarray(channel_values, dtype=np.float64) * gains

    def develop(x, y, space, float32_boundaries):
        balanced = camera_pixel(x, y)
        if float32_boundaries:
            balanced = balanced.astype(np.float32).astype(np.float64)
        linear = transforms[space] @ balanced
        return linear.astype(np.float32).astype(np.float64) if float32_boundaries else linear

    previous_results = []
    for point, srgb_expected, p3_expected in PREVIOUS:
        entry = {"developed_xy": list(point), "sensor_xy": [point[0] + crop_x, point[1] + crop_y], "spaces": {}}
        for space, expected in (("sRGB", srgb_expected), ("DisplayP3", p3_expected)):
            values = {"float64_rgb16": encode_sdr16(develop(*point, space, False) * GAIN).tolist(),
                      "float32_contract_rgb16": encode_sdr16(develop(*point, space, True) * GAIN).tolist(),
                      "prior_literal_rgb16": list(expected)}
            values["float64_delta_to_prior"] = (np.asarray(values["float64_rgb16"]) - expected).tolist()
            values["float32_delta_to_prior"] = (np.asarray(values["float32_contract_rgb16"]) - expected).tolist()
            entry["spaces"][space] = values
        previous_results.append(entry)

    resized = []
    max_encoded_error = 0.0
    for x, y in POINTS:
        sx, sy = (x + .5) * width / OUT_SIZE[0] - .5, (y + .5) * height / OUT_SIZE[1] - .5
        assert sx == 4 * x + 1.5 and sy == 4 * y + 1.5
        x0, y0 = math.floor(sx), math.floor(sy)
        inputs = ((x0, y0), (x0 + 1, y0), (x0, y0 + 1), (x0 + 1, y0 + 1))
        psx, psy = x0 + crop_x - 1, y0 + crop_y - 1
        entry = {"output_xy": [x, y], "developed_source_xy": [sx, sy],
                 "developed_neighbors": [list(p) for p in inputs], "weights": [.25] * 4,
                 "sensor_patch_origin_xy": [psx, psy],
                 "sensor_patch_4x4": mosaic[psy:psy + 4, psx:psx + 4].astype(int).tolist(), "spaces": {}}
        for space in PRIMARIES:
            pure = np.mean([develop(*p, space, False) for p in inputs], axis=0) * GAIN
            rounded = (np.mean([develop(*p, space, True) for p in inputs], axis=0) * GAIN).astype(np.float32).astype(np.float64)
            pure_codes, rounded_codes = encode_sdr16(pure), encode_sdr16(rounded)
            entry["spaces"][space] = {"float64_linear_after_exposure": pure.tolist(),
                                      "float32_contract_linear_after_exposure": rounded.tolist(),
                                      "float64_rgb16": pure_codes.tolist(),
                                      "float32_contract_rgb16": rounded_codes.tolist(),
                                      "rounded_minus_float64_codes": (rounded_codes - pure_codes).tolist()}
            # Use transfer values without integer quantization to bound cast error.
            def continuous_codes(a):
                a = np.clip(a, 0, 1)
                return np.where(a <= .0031308, a * 12.92, 1.055 * a ** (1 / 2.4) - .055) * 65535
            error = float(np.max(np.abs(continuous_codes(pure) - continuous_codes(rounded))))
            entry["spaces"][space]["max_continuous_code_cast_error"] = error
            max_encoded_error = max(max_encoded_error, error)
        resized.append(entry)

    previous_ok = all(max(abs(v) for v in space[key]) <= 1
                      for item in previous_results for space in item["spaces"].values()
                      for key in ("float64_delta_to_prior", "float32_delta_to_prior"))
    resized_ok = all(max(abs(v) for v in space["rounded_minus_float64_codes"]) <= 1
                     for item in resized for space in item["spaces"].values())
    report = {
        "status": "VALIDATED" if previous_ok and resized_ok else "FAILED",
        "generated_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "oracle_script_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        "runtime": {"python": platform.python_version(), "numpy": np.__version__},
        "fixture": {"path": str(args.raw), "bytes": len(data), "sha256": digest,
                    "acquisition_receipt": json.loads(args.raw.with_name("fixture_receipt.json").read_text()),
                    "root_tags": {str(t): root[t] for t in (271, 272, 274, 330)},
                    "raw_ifd_offset": raw_offset, "raw_tags": tags,
                    "raw_crosschecks": measured},
        "scope": {"source_size": [width, height], "output_size": OUT_SIZE,
                  "source_crop_origin": [crop_x, crop_y], "exposure_ev": EXPOSURE_EV,
                  "exposure_gain": GAIN, "extra_edits": "none; no lens, tone, sharpening, or metadata effect",
                  "geometry": "Fit and Fill coincide at this exact 1/4 aspect-preserving size; source (4*x+1.5,4*y+1.5)",
                  "resampling": "Four bilinear developed linear RGB sites, weights 1/4. Not 4x4 area averaging or encoded RGB resizing.",
                  "alpha": "RAW is opaque. Transparent export background gives RGBA with alpha16=65535 at all output sites; opaque matte gives RGB and the same anchors."},
        "sources": SOURCES,
        "math": {"camera_xyz_to_rgb_reference": CAMERA_MATRIX.tolist(), "as_shot_gains": gains.tolist(),
                 "as_shot_neutral": neutral.tolist(), "black_rggb": black.tolist(), "white": white,
                 "source_white_xyz": source_white.tolist(), "source_white_unit_y": source_white_unit_y.tolist(),
                 "bradford": BRADFORD.tolist(), "cone_scales": cone_scales.tolist(),
                 "adaptation": adaptation.tolist(), "d65_xy": D65_XY, "primaries_xy": PRIMARIES,
                 "derived_rgb_to_xyz": {k: v.tolist() for k, v in rgb_to_xyz.items()},
                 "derived_balanced_camera_to_output": {k: v.tolist() for k, v in transforms.items()},
                 "quantization": "Clamp final linear to [0,1]; IEC sRGB transfer (also Display P3); floor(code*65535+0.5)."},
        "prior_full_resolution_anchor_crosscheck": previous_results,
        "resized_anchors": resized,
        "precision": {"recommended_rgb16_tolerance": 1, "alpha_tolerance": 0,
                      "max_continuous_resized_code_cast_error": max_encoded_error,
                      "float32_boundaries": "WB-balanced camera channels; transformed linear channels; resized/exposed delivered channels. Matrix arithmetic, interpolation and transfer are Float64.",
                      "source_independence": "No production decoder, resizer, matrix engine or generated image used. CFA samples parsed from actual fixture; math independently implemented using NumPy solves and CFA color masks."},
        "icc_contract_guidance": {name: build_icc_contract(name) for name in PRIMARIES},
        "tiff_guidance": {"byte_order": "II", "magic": 42, "width_tag_256": 1060,
                          "height_tag_257": 708, "bits_tag_258": "all 16", "compression_259": 1,
                          "photometric_262": 2, "orientation_274": 1, "planar_284": 1,
                          "sample_format_339": "all unsigned integer=1", "icc_tag_34675_type": 7,
                          "extra_samples_338": "2 (unassociated) iff transparent/RGBA; alpha16 65535",
                          "sample_address": "Use declared RowsPerStrip, StripOffsets and StripByteCounts; read little-endian uint16. Do not assume a fixed ICC offset or one strip."},
        "failed_numeric_attempts": [],
        "limits": "This is a reference oracle, not a new runtime, signed-output or device pass. ICC hashes are independently packed contract bytes, not observed export bytes. The known acquisition selector failure remains in the nested acquisition receipt."
    }
    if args.out.exists():
        previous_report = json.loads(args.out.read_text())
        report["failed_numeric_attempts"] = previous_report.get("failed_numeric_attempts", [])
        if previous_report.get("status") != "VALIDATED":
            report["failed_numeric_attempts"].append(previous_report)
    args.out.write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({"status": report["status"], "output": str(args.out),
                      "full_resolution_literal_crosscheck": previous_ok,
                      "resized_precision_crosscheck": resized_ok,
                      "max_continuous_code_cast_error": max_encoded_error,
                      "anchors": [{"xy": item["output_xy"], **{space: v["float64_rgb16"] for space, v in item["spaces"].items()}} for item in resized],
                      "icc": {space: {k: value[k] for k in ("bytes", "sha256", "profile_id_md5_hex")} for space, value in report["icc_contract_guidance"].items()}}, indent=2))
    if not (previous_ok and resized_ok):
        raise SystemExit("Numerical crosscheck failed; failed report preserved in ARW_REF.json")


if __name__ == "__main__":
    main()
