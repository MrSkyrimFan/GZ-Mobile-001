#!/usr/bin/env python3
"""Independent R07 two-photo assignment/conversion numerical reference.

No application code, image decoder, compositor, profile generator or converter is
imported or executed. Source-generation inputs were supplied by the fixture
author before this reviewer saw their expected outputs. The PNG seed factory
was read remotely at immutable #438 only to establish its encoded source samples.
NumPy independently solves RGB-primary matrices from D65 chromaticities.
"""

import datetime
from fractions import Fraction
import hashlib
import json
from pathlib import Path
import platform

import numpy as np


BASE_COMMIT = "dfc19fce24a9e907117b1d0853aff7f7b4632783"
BASE = "https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/" + BASE_COMMIT + "/"
WIDTH, HEIGHT, MAX = 256, 35, 65535
ANCHORS = [(10, 0), (128, 32), (129, 32), (130, 32), (0, 0), (255, 34)]
F32 = np.float32


def transfer_decode(codes):
    value = np.asarray(codes, dtype=np.float64) / MAX
    return np.where(value <= .04045, value / 12.92,
                    ((value + .055) / 1.055) ** 2.4)


def continuous_encode(linear):
    value = np.clip(np.asarray(linear, dtype=np.float64), 0.0, 1.0)
    return np.where(value <= .0031308, value * 12.92,
                    1.055 * value ** (1 / 2.4) - .055) * MAX


def transfer_encode(linear):
    # All values are nonnegative after clipping: positive ties round upward.
    return np.floor(continuous_encode(linear) + .5).astype(np.int64)


def xyz(x, y):
    return np.array([x / y, 1.0, (1.0 - x - y) / y])


def rgb_to_xyz(primaries):
    columns = np.column_stack([xyz(*xy) for xy in primaries])
    scale = np.linalg.solve(columns, xyz(.3127, .3290))
    return columns @ np.diag(scale)


def canonical_raster_sha256(samples):
    # Canonical sample artifact, not the hash of a PNG/TIFF container.
    return hashlib.sha256(np.asarray(samples, dtype=">u2").tobytes(order="C")).hexdigest()


def generate_sources():
    y, x = np.mgrid[:HEIGHT, :WIDTH]
    lower_linear = np.empty((HEIGHT, WIDTH, 4), dtype=np.float32)
    # Explicit Float32 operations reproduce the DECLARED SOURCE GENERATION,
    # before independent decoding/compositing. There is no production writer.
    lower_linear[..., 0] = F32(.10) + x.astype(np.float32) * F32(.0004)
    lower_linear[..., 1] = F32(.42) - y.astype(np.float32) * F32(.0005)
    lower_linear[..., 2] = F32(.13)
    lower_linear[..., 3] = F32(.8)
    lower_linear[32, 128, 3] = F32(.4)
    lower_linear[32, 129:131, 3] = F32(0)
    lower = np.empty((HEIGHT, WIDTH, 4), dtype=np.int64)
    lower[..., :3] = transfer_encode(lower_linear[..., :3])
    lower[..., 3] = np.floor(lower_linear[..., 3].astype(np.float64) * MAX + .5).astype(np.int64)

    upper = np.full((HEIGHT, WIDTH, 4), 23000, dtype=np.int64)
    upper[..., 3] = MAX
    upper[0, 0, :3] = 28000
    for column in range(10, 13):
        upper[0, column, :3] = 30000 + column - 10
    upper[32, 128] = [47000, 37000, 30000, 32768]
    upper[32, 129] = [65000, 65000, 65000, 0]
    return lower, upper, lower_linear


def composite(lower, upper, emulate_float32=False):
    bottom_rgb, top_rgb = transfer_decode(lower[..., :3]), transfer_decode(upper[..., :3])
    bottom_alpha = lower[..., 3].astype(np.float64) / MAX
    top_alpha = upper[..., 3].astype(np.float64) / MAX
    if emulate_float32:
        bottom_rgb = bottom_rgb.astype(np.float32).astype(np.float64)
        top_rgb = top_rgb.astype(np.float32).astype(np.float64)
        bottom_alpha = bottom_alpha.astype(np.float32).astype(np.float64)
        top_alpha = top_alpha.astype(np.float32).astype(np.float64)
    top_weight = top_alpha * .625
    bottom_weight = bottom_alpha * .75 * (1.0 - top_weight)
    coverage = top_weight + bottom_weight
    associated = top_rgb * top_weight[..., None] + bottom_rgb * bottom_weight[..., None]
    straight = np.divide(associated, coverage[..., None], out=np.zeros_like(associated),
                         where=coverage[..., None] != 0)
    result = np.empty((HEIGHT, WIDTH, 4), dtype=np.int64)
    if emulate_float32:
        straight = straight.astype(np.float32).astype(np.float64)
        coverage = coverage.astype(np.float32).astype(np.float64)
        result[..., 3] = np.floor(coverage * MAX + .5).astype(np.int64)
    else:
        # Exact rational alpha prevents accidental below-half Float64 rounding
        # at the translucent overlap, whose mathematical alpha code is33996.5.
        t, b = upper[..., 3], lower[..., 3]
        numerator = 20 * t * MAX + 24 * b * MAX - 15 * b * t
        denominator = 32 * MAX
        result[..., 3] = (2 * numerator + denominator) // (2 * denominator)
    result[..., :3] = transfer_encode(straight)
    return result, straight, coverage


def convert_delivered_srgb_to_p3(delivered, transform, emulate_float32=False):
    # Assignment kept the P3 composite's CODE VALUES. Those delivered integer
    # values now describe sRGB. Never transform the pre-quantized P3 composite.
    source = transfer_decode(delivered[..., :3])
    if emulate_float32:
        source = source.astype(np.float32).astype(np.float64)
    destination = source @ transform.T
    if emulate_float32:
        destination = destination.astype(np.float32).astype(np.float64)
    result = delivered.copy()
    result[..., :3] = transfer_encode(destination)
    return result, destination


def main():
    lower, upper, lower_linear = generate_sources()
    srgb_to_xyz = rgb_to_xyz(((.64, .33), (.30, .60), (.15, .06)))
    p3_to_xyz = rgb_to_xyz(((.68, .32), (.265, .69), (.15, .06)))
    transform = np.linalg.solve(p3_to_xyz, srgb_to_xyz)

    base64, linear64, alpha64 = composite(lower, upper)
    base32, linear32, alpha32 = composite(lower, upper, emulate_float32=True)
    # Assign is metadata/interpretation only, with the same SDR transfer curve.
    assigned64, assigned32 = base64.copy(), base32.copy()
    converted64, converted_linear64 = convert_delivered_srgb_to_p3(assigned64, transform)
    converted32, converted_linear32 = convert_delivered_srgb_to_p3(assigned32, transform, True)

    anchors = []
    for x, y in ANCHORS:
        a_top = Fraction(int(upper[y, x, 3]), MAX) * Fraction(5, 8)
        a_bottom = Fraction(int(lower[y, x, 3]), MAX) * Fraction(3, 4) * (1 - a_top)
        alpha = a_top + a_bottom
        anchors.append({
            "xy": [x, y], "lower_source_linear_f32": lower_linear[y, x].astype(float).tolist(),
            "lower_source_p3_rgba16": lower[y, x].tolist(),
            "upper_source_p3_rgba16": upper[y, x].tolist(),
            "top_weight_exact": str(a_top), "bottom_visible_weight_exact": str(a_bottom),
            "coverage_exact": str(alpha), "alpha_code_before_round_exact": str(alpha * MAX),
            "neutral_p3_rgba16": base64[y, x].tolist(),
            "assigned_srgb_rgba16": assigned64[y, x].tolist(),
            "converted_p3_rgba16": converted64[y, x].tolist(),
            "float32_contract_neutral_p3_rgba16": base32[y, x].tolist(),
            "float32_contract_assigned_srgb_rgba16": assigned32[y, x].tolist(),
            "float32_contract_converted_p3_rgba16": converted32[y, x].tolist(),
            "composite_linear_float64": linear64[y, x].tolist(),
            "converted_linear_from_delivered_codes_float64": converted_linear64[y, x].tolist(),
            "converted_minus_assigned_rgb16": (converted64[y, x, :3] - assigned64[y, x, :3]).tolist(),
        })

    base_difference = base32 - base64
    converted_difference = converted32 - converted64
    anchor_rgb_error = max(int(np.max(np.abs(pair[y, x, :3])))
                           for x, y in ANCHORS for pair in (base_difference, converted_difference))
    full_rgb_error = max(int(np.max(np.abs(base_difference[..., :3]))),
                         int(np.max(np.abs(converted_difference[..., :3]))))
    alpha_error = max(int(np.max(np.abs(base_difference[..., 3]))),
                      int(np.max(np.abs(converted_difference[..., 3]))))
    checks = {
        "assignment_preserves_every_delivered_channel": bool(np.array_equal(base64, assigned64) and np.array_equal(base32, assigned32)),
        "conversion_preserves_every_delivered_alpha": bool(np.array_equal(assigned64[..., 3], converted64[..., 3]) and np.array_equal(assigned32[..., 3], converted32[..., 3])),
        "fully_transparent_site_is_zero_rgba": bool(np.array_equal(base64[32, 129], [0, 0, 0, 0]) and np.array_equal(converted64[32, 129], [0, 0, 0, 0])),
        "upper_only_site_retains_upper_rgb": bool(np.array_equal(base64[32, 130, :3], [23000, 23000, 23000])),
        "overlap_alpha_exact_half_rounds_up": bool(base64[32, 128, 3] == 33997 and base32[32, 128, 3] == 33997),
        "opaque_inputs_with_layer_opacity_are_translucent": bool(base64[0, 10, 3] == 55705),
        "conversion_is_numerically_distinct_from_assignment": bool(np.any(converted64[..., :3] != assigned64[..., :3])),
        "anchor_rgb_float_precision_within_one": anchor_rgb_error <= 1,
        "all_8960_pixel_rgb_float_precision_within_one": full_rgb_error <= 1,
        "alpha_float_precision_is_exact": alpha_error == 0,
    }
    raster_hashes = {name: canonical_raster_sha256(value) for name, value in {
        "lower_source_rgba16": lower, "upper_source_rgba16": upper,
        "neutral_p3_float64": base64, "assigned_srgb_float64": assigned64,
        "converted_p3_float64": converted64, "neutral_p3_float32_contract": base32,
        "assigned_srgb_float32_contract": assigned32, "converted_p3_float32_contract": converted32,
    }.items()}
    record = {
        "status": "VALIDATED" if all(checks.values()) else "FAILED",
        "generated_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "script_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        "runtime": {"python": platform.python_version(), "numpy": np.__version__},
        "independence": "Source seed inputs received from r18_exit_review before its expected values or candidate were read. No production decoder/compositor/color converter/profile producer called. RGB matrices derived from xy primaries with NumPy solves.",
        "source_contract": {
            "base_commit": BASE_COMMIT, "base_tiff_test_blob": "ae5cf1c357c6731f239f82b9717c371379f1a595",
            "seed_factory": BASE + "app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidRegularTiffSharpeningRouteTest.kt#L4776",
            "dimensions": [WIDTH, HEIGHT], "profile_both_sources": "Display P3",
            "lower_source": "TIFF16; R=.10f+x*.0004f; G=.42f-y*.0005f; B=.13f; A=.8f except (128,32)=.4f and (129,32)/(130,32)=0f. Float32 seed arithmetic then SDR16 encoding.",
            "upper_source": "fixturePng(firstGray=28000,p3Profile=present,coloredPatch=true,includeProfile=true,patchRed=47000,hasAlpha=true); encoded samples from immutable factory, listed at anchors below.",
            "bottom_opacity": .75, "top_opacity": .625,
            "geometry": "Both full-frame256x35; transparent canvas; no masks, geometry, grade, exposure, detail or other edits.",
            "workflow": "Neutral P3 composite→delivered PNG16→Assign sRGB alone→Bring/named reopen/return→Convert working Display P3 alone→Bring/named reopen/return.",
        },
        "math": {
            "source_transfer": "Decode c/65535: s/12.92 when s<=.04045, else((s+.055)/1.055)^2.4. Display P3 and sRGB share this curve.",
            "composite_formula": "t=(upperA16/65535)*5/8; b=(lowerA16/65535)*3/4*(1-t); A=t+b; C=(upperLinear*t+lowerLinear*b)/A when A>0, else0.",
            "alpha_quantization": "Exact rational alpha16=roundHalfUp((20*T*N+24*B*N-15*B*T)/(32*N)), N65535, T/B encoded source alpha. This avoids a numerical tie artifact at(128,32).",
            "assignment": "Copy delivered RGB16/alpha16 unchanged; interpret RGB as sRGB. No P3→sRGB numeric transform is performed.",
            "conversion": "Decode delivered assigned integer RGB16 as sRGB, multiply inverse(P3_RGB_to_XYZ)*sRGB_RGB_to_XYZ, apply shared SDR transfer, quantize once. Carry delivered alpha16 unchanged.",
            "d65_xy": [.3127, .3290],
            "srgb_primaries_xy": [[.64, .33], [.30, .60], [.15, .06]],
            "p3_primaries_xy": [[.68, .32], [.265, .69], [.15, .06]],
            "derived_srgb_rgb_to_xyz": srgb_to_xyz.tolist(),
            "derived_p3_rgb_to_xyz": p3_to_xyz.tolist(),
            "derived_srgb_to_p3": transform.tolist(),
            "quantization": "Clamp final linear RGB to[0,1]; encode12.92*v ifv<=.0031308 else1.055*v^(1/2.4)-.055; floor(code*65535+.5).",
        },
        "anchors": anchors,
        "precision": {"recommended_rgb16_tolerance": 1, "recommended_alpha16_tolerance": 0,
                      "max_anchor_rgb_float32_vs_float64_difference": anchor_rgb_error,
                      "max_full_raster_rgb_float32_vs_float64_difference": full_rgb_error,
                      "max_full_raster_alpha_difference": alpha_error,
                      "neutral_changed_channels_count": int(np.count_nonzero(base_difference)),
                      "converted_changed_channels_count": int(np.count_nonzero(converted_difference)),
                      "float32_contract": "Source seed arithmetic; source linear RGB and alpha; delivered composite linear RGB/alpha; conversion input/output linear RGB. Weights/matrix arithmetic remain Float64."},
        "checks": checks,
        "canonical_raster_hashes": {"layout": "256x35 row-major interleaved RGBA, each channel big-endian unsigned16;71680bytes per raster. Not PNG/TIFF file hashes.", "sha256": raster_hashes},
        "failed_numeric_attempts": [],
        "limits": "Numerical oracle only; no runtime, signed output, named-save or device claim. Source container bytes were not generated; source raster hashes identify the independently reconstructed encoded samples. Expected values are independent of the fixture author's oracle.",
    }
    output = Path(__file__).with_suffix(".json")
    if output.exists():
        prior = json.loads(output.read_text())
        record["failed_numeric_attempts"] = prior.get("failed_numeric_attempts", [])
        if prior.get("status") != "VALIDATED":
            record["failed_numeric_attempts"].append(prior)
    output.write_text(json.dumps(record, indent=2) + "\n")
    print(json.dumps({"status": record["status"], "checks": checks,
                      "precision": record["precision"], "anchors": [{k: p[k] for k in ("xy", "neutral_p3_rgba16", "assigned_srgb_rgba16", "converted_p3_rgba16")} for p in anchors],
                      "canonical_raster_sha256": raster_hashes}, indent=2))
    if not all(checks.values()):
        raise SystemExit("Reference check failed; full failed attempt retained in JSON.")


if __name__ == "__main__":
    main()
