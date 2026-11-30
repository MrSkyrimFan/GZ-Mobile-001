#!/usr/bin/env python3
"""Report method code units from the exact signed APK used for the picker check."""

from hashlib import sha256
import json
from pathlib import Path
import re
from struct import unpack_from
import sys
from zipfile import ZipFile


OWNER = b"Lcom/greenezone/gzphotoeditor/ui/PhotoEditorScreenKt;"
METHODS = {b"PhotoEditorScreen", b"RegularPhotoSourcePicker"}
BASELINE_UNITS = 33022
BASELINE_SHA256 = "f9b0b91a6d5a2d6fc330f775aa6ab100ca4279fc88450e119188ddfa53b12e27"


def code_units(dex):
    def u4(offset):
        return unpack_from("<I", dex, offset)[0]

    def leb(offset):
        value = 0
        for shift in range(0, 35, 7):
            byte = dex[offset]
            offset += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, offset
        raise ValueError("Invalid DEX ULEB128")

    if dex[:4] != b"dex\n" or not 35 <= int(dex[4:7]) <= 40 or u4(40) != 0x12345678:
        raise ValueError("Expected a standard little-endian DEX version 035–040")
    strings, types, methods, classes = (u4(pos) for pos in (60, 68, 92, 100))

    def symbol(index):
        _, start = leb(u4(strings + 4 * index))
        return dex[start:dex.index(b"\0", start)]

    for index in range(u4(96)):
        item = classes + 32 * index
        if symbol(u4(types + 4 * u4(item))) != OWNER:
            continue
        offset = u4(item + 24)
        if not offset:
            raise ValueError("Editor class has no class data")
        counts = []
        for _ in range(4):
            count, offset = leb(offset)
            counts.append(count)
        for _ in range(2 * (counts[0] + counts[1])):
            _, offset = leb(offset)
        for count in counts[2:]:
            method_index = 0
            for _ in range(count):
                delta, offset = leb(offset)
                _, offset = leb(offset)
                code, offset = leb(offset)
                method_index += delta
                method = symbol(u4(methods + 8 * method_index + 4))
                if method in METHODS and code:
                    yield method.decode("ascii"), u4(code + 12)


apk = Path(sys.argv[1])
methods = {}
with ZipFile(apk) as archive:
    for member in archive.namelist():
        if re.fullmatch(r"classes(?:[0-9]+)?\.dex", member):
            for method, units in code_units(archive.read(member)):
                if method in methods:
                    raise SystemExit("Duplicate compiled method " + method)
                methods[method] = {"dex": member, "code_units": units}
if set(methods) != {method.decode("ascii") for method in METHODS}:
    raise SystemExit("Both the editor and the separate source picker must exist")
current_units = methods["PhotoEditorScreen"]["code_units"]
with apk.open("rb") as reader:
    apk_sha = sha256()
    for segment in iter(lambda: reader.read(128 * 1024), b""):
        apk_sha.update(segment)
print(json.dumps({
    "baseline_apk_sha256": BASELINE_SHA256,
    "baseline_editor_code_units": BASELINE_UNITS,
    "apk_sha256": apk_sha.hexdigest(),
    "compiled_methods": methods,
    "editor_code_units_removed": BASELINE_UNITS - current_units,
}, sort_keys=True, indent=2))
if current_units >= BASELINE_UNITS:
    raise SystemExit("The extracted editor method did not get smaller")
