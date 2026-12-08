#!/usr/bin/env python3
"""Check-only external PSD reader gate; no application dependency or source edits."""
from __future__ import annotations

import argparse
import hashlib
import importlib
import importlib.metadata as metadata
import io
import json
import platform
import re
import sys
import traceback
from pathlib import Path

READER_VERSION = "1.27.0"
UPSTREAM_COMMIT = "1135d3d878aea5f409ff3caa869d5d93c90ee466"
OPACITIES = [0, 1, 127, 128, 254, 255]
BACKDROP_ALPHAS = [0, 128, 255]
WIDTH, HEIGHT = 3, 2
FLOAT_ATOL = 1e-6
PIL_ALLOWANCE = 1
MANIFEST_CONSTANTS = {
    "schema": 1,
    "corpus": "gz-psd-pass-opacity",
    "width": WIDTH,
    "height": HEIGHT,
    "pixel_order": "row-major RGBA",
    "float_space": "premultiplied encoded-sRGB RGBA in [0,1]",
    "float_atol": FLOAT_ATOL,
    "float_rtol": 0.0,
    "round_half_up": "floor(clamp(x,0,1)*255+0.5)",
    "truncate": "floor(clamp(x,0,1)*255)",
    "pil_max_abs_error": PIL_ALLOWANCE,
    "zero_alpha_rgb": "ignore",
    "group_opacity_bytes": OPACITIES,
    "backdrop_alpha_bytes": BACKDROP_ALPHAS,
    "merged_preview_rgba8": [[255, 0, 255, 255]] * 6,
    "root_ids_bottom_to_top": [10, 20],
    "selected_ids": [40],
}
CASE_KEYS = {
    "file", "sha256", "group_opacity", "backdrop_alpha", "group", "layers",
    "premultiplied_rgba", "round_half_up_rgba8", "truncate_rgba8",
}
GROUP_KEYS = {
    "id", "name", "native_id", "record_blend", "section_blend", "opacity",
    "visible", "expanded", "child_ids_bottom_to_top",
}
LAYER_KEYS = {
    "id", "name", "native_id", "bounds", "blend", "rgba8", "opacity", "visible",
}
SOURCE_MODULES = (
    "psd_tools.composite.composite",
    "psd_tools.composite.blend",
    "psd_tools.api.psd_image",
    "psd_tools.api.layers",
    "psd_tools.api.pil_io",
    "psd_tools.api.numpy_io",
    "psd_tools.psd.tagged_blocks",
    "psd_tools.psd.image_resources",
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def same_json(actual, expected):
    if type(actual) is not type(expected):
        return False
    if isinstance(expected, dict):
        return set(actual) == set(expected) and all(same_json(actual[key], value)
                                                     for key, value in expected.items())
    if isinstance(expected, list):
        return len(actual) == len(expected) and all(same_json(a, b)
                                                   for a, b in zip(actual, expected))
    return actual == expected


def no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate JSON key: " + key)
        result[key] = value
    return result


def bad_json_constant(value):
    raise ValueError("Non-finite JSON number: " + value)


def identity(number):
    return "b1100000-0000-4000-8000-" + str(number).zfill(12)


def expected_group(opacity):
    return {
        "id": 20, "name": "Pass opacity", "native_id": identity(20),
        "record_blend": "norm", "section_blend": "pass", "opacity": opacity,
        "visible": True, "expanded": True, "child_ids_bottom_to_top": [30, 40],
    }


def expected_layers(alpha):
    return [
        {"id": 10, "name": "Backdrop", "native_id": identity(10),
         "bounds": [0, 0, 3, 2], "blend": "norm",
         "rgba8": [[255, 0, 0, alpha]] * 6, "opacity": 255, "visible": True},
        {"id": 30, "name": "Multiply", "native_id": identity(30),
         "bounds": [0, 0, 2, 2], "blend": "mul ",
         "rgba8": [[0, 255, 0, 255]] * 4, "opacity": 255, "visible": True},
        {"id": 40, "name": "Normal", "native_id": identity(40),
         "bounds": [1, 0, 3, 2], "blend": "norm",
         "rgba8": [[0, 0, 255, 255]] * 4, "opacity": 255, "visible": True},
    ]


def collect_environment(receipt):
    environment = receipt["environment"]
    environment["python"] = {
        "version": sys.version, "implementation": platform.python_implementation(),
        "executable": sys.executable,
    }
    versions = environment["package_versions"]
    for name in ("psd-tools", "numpy", "Pillow", "scipy", "aggdraw"):
        try:
            versions[name] = metadata.version(name)
        except metadata.PackageNotFoundError:
            versions[name] = None
    require(sys.version_info >= (3, 11), "The pinned reader requires Python >= 3.11.")
    require(versions["psd-tools"] == READER_VERSION,
            "Required psd-tools==1.27.0 is missing or has a different version.")
    require(all(versions[name] is not None for name in ("numpy", "Pillow", "scipy", "aggdraw")),
            "The pinned reader composite extra or its required dependencies are unavailable.")
    dist = metadata.distribution("psd-tools")
    info = environment["reader_metadata"]
    info.update({
        "name": dist.metadata.get("Name"),
        "version": dist.version,
        "license_expression": dist.metadata.get("License-Expression"),
        "license_field": dist.metadata.get("License"),
        "project_urls": dist.metadata.get_all("Project-URL") or [],
        "upstream_commit": UPSTREAM_COMMIT,
        "upstream_tag": "v1.27.0",
        "upstream_license_url":
            "https://github.com/psd-tools/psd-tools/blob/" + UPSTREAM_COMMIT + "/LICENSE",
        "upstream_license_git_blob": "0ddde68b9eaf78a88f1b990f5bc2fa2aff67c67f",
        "upstream_license": "MIT",
        "installed_license_files": [],
    })
    for relative in dist.files or []:
        if relative.name.lower() in {"license", "license.txt", "license.md"}:
            path = Path(dist.locate_file(relative))
            data = path.read_bytes()
            info["installed_license_files"].append({
                "distribution_path": str(relative), "sha256": sha256(data),
                "bytes": len(data),
            })
    require("MIT" in (info["license_expression"], info["license_field"]),
            "Pinned reader package does not report MIT license metadata.")
    # All third-party imports occur after the report exists.
    global np, PSDImage, float_composite
    np = importlib.import_module("numpy")
    PSDImage = importlib.import_module("psd_tools").PSDImage
    float_composite = importlib.import_module("psd_tools.composite").composite
    for module_name in SOURCE_MODULES:
        module = importlib.import_module(module_name)
        path = Path(module.__file__)
        data = path.read_bytes()
        environment["reader_source_files"].append({
            "module": module_name, "filename": path.name, "sha256": sha256(data),
            "git_blob_sha1": hashlib.sha1(
                b"blob " + str(len(data)).encode("ascii") + b"\0" + data
            ).hexdigest(),
            "bytes": len(data),
        })


def rgba_array(value, count, label, integer):
    require(isinstance(value, list) and len(value) == count,
            label + ": wrong row count")
    require(all(isinstance(row, list) and len(row) == 4 for row in value),
            label + ": expected row-major RGBA rows")
    flat = [item for row in value for item in row]
    if integer:
        require(all(type(item) is int and 0 <= item <= 255 for item in flat),
                label + ": expected byte integers")
        return np.asarray(value, dtype=np.int64)
    require(all(type(item) in (int, float) for item in flat),
            label + ": expected finite numeric samples")
    array = np.asarray(value, dtype=np.float64)
    require(np.isfinite(array).all() and ((array >= 0) & (array <= 1)).all(),
            label + ": float samples outside [0,1]")
    require((array[:, :3] <= array[:, 3:4] + 1e-12).all(),
            label + ": RGB is not premultiplied")
    require((array[array[:, 3] == 0, :3] == 0).all(),
            label + ": transparent premultiplied RGB must be zero")
    return array


def validate_manifest(manifest, directory):
    require(type(manifest) is dict, "Manifest must be an object.")
    require(set(manifest) == set(MANIFEST_CONSTANTS) | {"fixtures"},
            "Manifest keys differ from the agreed schema.")
    for key, expected in MANIFEST_CONSTANTS.items():
        require(same_json(manifest[key], expected), "Manifest policy differs: " + key)
    fixtures = manifest["fixtures"]
    require(isinstance(fixtures, list) and len(fixtures) == 18,
            "Exactly 18 fixture entries are required.")
    expected_inventory = {(alpha, opacity) for alpha in BACKDROP_ALPHAS for opacity in OPACITIES}
    inventory, filenames = set(), set()
    for fixture in fixtures:
        require(type(fixture) is dict and set(fixture) == CASE_KEYS,
                "Fixture keys differ from the agreed schema.")
        alpha, opacity = fixture["backdrop_alpha"], fixture["group_opacity"]
        require(type(alpha) is int and type(opacity) is int,
                "Fixture opacity and backdrop alpha must be integers.")
        pair = (alpha, opacity)
        require(pair in expected_inventory and pair not in inventory,
                "Unexpected or duplicate fixture case: " + str(pair))
        inventory.add(pair)
        filename = "pass-bg-" + str(alpha) + "-opacity-" + str(opacity) + ".psd"
        require(fixture["file"] == filename and filename not in filenames,
                "Fixture filename differs or is duplicated.")
        filenames.add(filename)
        require(isinstance(fixture["sha256"], str) and
                re.fullmatch(r"[0-9a-f]{64}", fixture["sha256"]) is not None,
                "Fixture SHA256 must contain 64 lowercase hexadecimal digits.")
        require(type(fixture["group"]) is dict and set(fixture["group"]) == GROUP_KEYS
                and same_json(fixture["group"], expected_group(opacity)),
                "Declared group metadata differs from the fixed corpus.")
        require(isinstance(fixture["layers"], list) and
                all(type(layer) is dict and set(layer) == LAYER_KEYS
                    for layer in fixture["layers"]) and
                same_json(fixture["layers"], expected_layers(alpha)),
                "Declared independent layer data differs from the fixed corpus.")
        rgba_array(fixture["premultiplied_rgba"], 6, filename + " float oracle", False)
        rgba_array(fixture["round_half_up_rgba8"], 6, filename + " half-up oracle", True)
        rgba_array(fixture["truncate_rgba8"], 6, filename + " truncate oracle", True)
    require(inventory == expected_inventory, "Fixture case inventory is incomplete.")
    actual_files = {path.name for path in directory.iterdir()
                    if path.suffix.lower() == ".psd"}
    require(actual_files == filenames, "PSD files differ from the exact manifest inventory.")
    return fixtures


def code(value):
    return value.value.decode("ascii")


def common_record(layer):
    native_id = layer.tagged_blocks.get_data(b"GZid")
    require(isinstance(native_id, bytes), "Missing raw GZid native identity.")
    protected = layer.tagged_blocks.get_data(b"lspf", 0)
    require(type(protected) is int and protected == 0, "Unexpected protection setting.")
    require(not layer._record.flags.transparency_protected, "Unexpected transparency lock.")
    require(not layer.has_mask(), "Unexpected user mask.")
    require(int(layer._record.clipping) == 0, "Unexpected clipping.")
    return {
        "id": layer.layer_id, "name": layer.name,
        "native_id": native_id.decode("ascii"),
        "opacity": layer.opacity, "visible": layer.visible,
    }


def pil_rgba(image, width, height, label):
    require(image is not None and image.size == (width, height),
            label + ": image dimensions differ")
    result = np.asarray(image.convert("RGBA"), dtype=np.int64)
    require(result.shape == (height, width, 4), label + ": RGBA shape differs")
    return result.reshape(-1, 4)


def metrics(actual, expected, tolerance, ignore_rgb=None):
    difference = np.abs(actual.astype(np.float64) - expected.astype(np.float64))
    if ignore_rgb is not None:
        difference[ignore_rgb, :3] = 0
    index = np.unravel_index(int(np.argmax(difference)), difference.shape)
    return {
        "max_abs_error": float(difference.max()),
        "mismatched_components": int(np.count_nonzero(difference > tolerance)),
        "worst_pixel_channel": [int(index[0]), int(index[1])],
        "allowed_abs_error": tolerance,
        "passed": bool((difference <= tolerance).all()),
    }


def check_case(fixture, directory, result):
    filename = fixture["file"]
    path = directory / filename
    require(path.is_file() and not path.is_symlink(), "Fixture is missing or is a symlink.")
    data = path.read_bytes()
    result["input"] = {"file": filename, "bytes": len(data), "sha256": sha256(data)}
    require(result["input"]["sha256"] == fixture["sha256"], "Fixture SHA256 differs.")
    # Parse the exact hashed bytes; do not reopen a mutable path.
    psd = PSDImage.open(io.BytesIO(data))
    require(psd.size == (WIDTH, HEIGHT) and psd.depth == 8 and int(psd.color_mode) == 3,
            "Expected a 3x2, eight-bit RGB PSD.")
    roots = list(psd)
    require([layer.layer_id for layer in roots] == [10, 20],
            "Root bottom-to-top IDs differ.")
    require(len(roots) == 2 and not roots[0].is_group() and roots[1].is_group(),
            "Root topology differs.")
    group = roots[1]
    children = list(group)
    require([layer.layer_id for layer in children] == [30, 40]
            and all(not layer.is_group() for layer in children),
            "Group child topology differs.")
    observed_group = common_record(group)
    observed_group.update({
        "record_blend": code(group._record.blend_mode),
        "section_blend": code(group.blend_mode),
        "expanded": group.open_folder,
        "child_ids_bottom_to_top": [layer.layer_id for layer in children],
    })
    result["group"] = observed_group
    require(observed_group == fixture["group"], "Actual folder records differ.")
    selected = psd.image_resources.get_data(1069, [])
    result["selected_ids"] = list(selected)
    require(result["selected_ids"] == [40], "Selected layer resource differs.")
    observed_layers = []
    for layer, expected in zip([roots[0]] + children, fixture["layers"]):
        actual = common_record(layer)
        actual.update({"bounds": list(layer.bbox), "blend": code(layer.blend_mode)})
        width = expected["bounds"][2] - expected["bounds"][0]
        height = expected["bounds"][3] - expected["bounds"][1]
        actual["rgba8"] = pil_rgba(
            layer.topil(apply_icc=False), width, height, "Independent layer"
        ).tolist()
        observed_layers.append(actual)
        require(actual == expected, "Raw independent layer differs: " + str(expected["id"]))
    result["layers"] = observed_layers
    require(psd.has_preview() and not psd.is_updated(), "Fresh stored-preview witness is unavailable.")
    expected_float = rgba_array(fixture["premultiplied_rgba"], 6, "Float oracle", False)
    expected_truncate = rgba_array(fixture["truncate_rgba8"], 6, "Truncate oracle", True)
    expected_half_up = rgba_array(fixture["round_half_up_rgba8"], 6, "Half-up oracle", True)
    # A stored merged preview and the default shortcut must both remain wrong.
    preview = pil_rgba(psd.topil(apply_icc=False), WIDTH, HEIGHT, "Stored preview")
    default = pil_rgba(psd.composite(apply_icc=False), WIDTH, HEIGHT, "Default preview shortcut")
    require(np.array_equal(preview, np.asarray(MANIFEST_CONSTANTS["merged_preview_rgba8"])),
            "Stored preview is not the deliberately wrong opaque-magenta witness.")
    require(np.array_equal(default, preview), "Default preview shortcut witness changed.")
    preview_float = preview.astype(np.float64) / 255.0
    preview_float[:, :3] *= preview_float[:, 3:4]
    preview_float_check = metrics(preview_float, expected_float, FLOAT_ATOL)
    preview_byte_check = metrics(default, expected_truncate, PIL_ALLOWANCE,
                                 expected_truncate[:, 3] == 0)
    result["preview"] = {
        "rgba8": preview.tolist(), "default_equals_stored": True,
        "against_float_oracle": preview_float_check,
        "against_truncate_oracle": preview_byte_check,
    }
    require(not preview_float_check["passed"] and not preview_byte_check["passed"],
            "The default-preview shortcut could satisfy an oracle.")
    color, shape, alpha = float_composite(
        psd, color=0.0, alpha=0.0, viewport=(0, 0, WIDTH, HEIGHT)
    )
    color = np.asarray(color)
    alpha = np.asarray(alpha)
    require(color.shape == (HEIGHT, WIDTH, 3) and alpha.shape == (HEIGHT, WIDTH, 1),
            "Low-level float reconstruction dimensions differ.")
    require(np.isfinite(alpha).all() and ((alpha >= 0) & (alpha <= 1)).all(),
            "Low-level alpha is non-finite or outside [0,1].")
    # Transparent output RGB is undefined and never contributes to the primary comparison.
    visible = np.broadcast_to(alpha > 0, color.shape)
    require(np.isfinite(color[visible]).all(), "Visible float RGB contains a non-finite value.")
    premultiplied = np.zeros(color.shape, dtype=np.float64)
    np.multiply(color, alpha, out=premultiplied, where=visible, dtype=np.float64)
    actual_float = np.concatenate((premultiplied, alpha.astype(np.float64)), axis=2).reshape(-1, 4)
    float_check = metrics(actual_float, expected_float, FLOAT_ATOL)
    reconstructed = pil_rgba(
        psd.composite(ignore_preview=True, apply_icc=False, color=0.0, alpha=0.0,
                      viewport=(0, 0, WIDTH, HEIGHT)),
        WIDTH, HEIGHT, "PIL reconstruction",
    )
    truncate_check = metrics(reconstructed, expected_truncate, PIL_ALLOWANCE,
                             expected_truncate[:, 3] == 0)
    half_up_diagnostic = metrics(reconstructed, expected_half_up, PIL_ALLOWANCE,
                                 expected_half_up[:, 3] == 0)
    result["reconstruction"] = {
        "float_color_dtype": str(color.dtype), "float_alpha_dtype": str(alpha.dtype),
        "shape_array_dimensions": list(np.asarray(shape).shape),
        "premultiplied_rgba": actual_float.tolist(),
        "expected_premultiplied_rgba": fixture["premultiplied_rgba"],
        "float_check": float_check,
        "pil_rgba8": reconstructed.tolist(),
        "expected_truncate_rgba8": fixture["truncate_rgba8"],
        "pil_truncate_check": truncate_check,
        "expected_round_half_up_rgba8": fixture["round_half_up_rgba8"],
        "round_half_up_diagnostic": half_up_diagnostic,
        "pil_allowance_reason": (
            "Fixed one-byte allowance for float32 arithmetic followed by the pinned "
            "reader's clipped uint8 truncation and opaque-alpha endpoint handling."
        ),
        "zero_alpha_rgb_policy": "Ignore RGB where the declared corresponding expected alpha is zero.",
    }
    if not float_check["passed"]:
        result["failures"].append("Premultiplied float reconstruction exceeds fixed atol=1e-6, rtol=0.")
    if not truncate_check["passed"]:
        result["failures"].append("PIL reconstruction exceeds the declared fixed one-byte truncate allowance.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    # Initialize the unconditional report before optional imports or file reads.
    receipt = {
        "schema": 1, "gate": "gz-psd-pass-opacity-external-reader", "status": "failed",
        "checker_source_sha256": None,
        "manifest": {"path": str(args.manifest), "sha256": None},
        "environment": {"python": {}, "package_versions": {}, "reader_metadata": {},
                        "reader_source_files": []},
        "policies": {"float_atol": FLOAT_ATOL, "float_rtol": 0.0,
                     "pil_max_abs_error": PIL_ALLOWANCE,
                     "pil_reference": "truncate_rgba8",
                     "round_half_up_is_diagnostic_only": True,
                     "no_tolerance_growth": True, "expected_cases": 18},
        "global_failures": [], "cases": [],
    }
    declared_count = 0
    try:
        receipt["checker_source_sha256"] = sha256(Path(__file__).read_bytes())
        collect_environment(receipt)
        manifest_bytes = args.manifest.read_bytes()
        receipt["manifest"]["sha256"] = sha256(manifest_bytes)
        receipt["manifest"]["bytes"] = len(manifest_bytes)
        manifest = json.loads(manifest_bytes, object_pairs_hook=no_duplicate_keys,
                              parse_constant=bad_json_constant)
        if isinstance(manifest, dict) and isinstance(manifest.get("fixtures"), list):
            declared_count = len(manifest["fixtures"])
        fixtures = validate_manifest(manifest, args.manifest.parent)
        receipt["manifest"]["case_inventory_valid"] = True
        for fixture in fixtures:
            result = {
                "file": fixture["file"], "group_opacity": fixture["group_opacity"],
                "backdrop_alpha": fixture["backdrop_alpha"], "passed": False, "failures": [],
            }
            receipt["cases"].append(result)
            try:
                check_case(fixture, args.manifest.parent, result)
            except Exception as failure:
                result["failures"].append(type(failure).__name__ + ": " + str(failure))
                result["traceback"] = traceback.format_exc(limit=8)
            result["passed"] = not result["failures"]
    except BaseException as failure:
        receipt["global_failures"].append(type(failure).__name__ + ": " + str(failure))
        receipt["traceback"] = traceback.format_exc(limit=8)
    finally:
        attempted = len(receipt["cases"])
        passed = sum(case["passed"] for case in receipt["cases"])
        receipt["counts"] = {
            "expected": 18, "declared": declared_count, "attempted": attempted,
            "passed": passed, "failed": attempted - passed, "unattempted": 18 - attempted,
            "global_failures": len(receipt["global_failures"]),
        }
        success = not receipt["global_failures"] and attempted == 18 and passed == 18
        receipt["status"] = "passed" if success else "failed"
        receipt["exit_code"] = 0 if success else 1
        args.receipt.parent.mkdir(parents=True, exist_ok=True)
        args.receipt.write_text(json.dumps(receipt, indent=2, allow_nan=False) + "\n",
                                encoding="utf-8")
        print(json.dumps({"status": receipt["status"], "counts": receipt["counts"],
                          "receipt": str(args.receipt)}, sort_keys=True))
    return receipt["exit_code"]


if __name__ == "__main__":
    sys.exit(main())
