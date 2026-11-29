"""Read the pinned, CC0 Canon fixture's container and lossless JPEG headers."""

import hashlib
import json
import struct
import sys
from pathlib import Path

source = Path(sys.argv[1]).read_bytes()
sha = hashlib.sha256(source).hexdigest()
assert sha == "e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a"
assert len(source) < 24 * 1024 * 1024 and source[8:12] == b"CR\x02\x00"
order = "<" if source[:2] == b"II" else ">"
assert source[:2] in (b"II", b"MM") and struct.unpack_from(order + "H", source, 2)[0] == 42

def read(fmt, p):
    return struct.unpack_from(order + fmt, source, p)[0]

def directory(p):
    assert 8 <= p < len(source) - 2
    count = read("H", p)
    assert count <= 1024 and p + 2 + 12 * count <= len(source)
    types = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 7: 1, 8: 2, 9: 4, 10: 8}
    tags = {}
    for i in range(count):
        at = p + 2 + 12*i
        tag, fmt, n = struct.unpack_from(order + "HHI", source, at)
        size = types.get(fmt, 0) * n
        off = at + 8 if size <= 4 else read("I", at + 8)
        payload = None
        if size > 0 and 0 <= off <= len(source) - size:
            if fmt == 2:
                payload = source[off:off + size].rstrip(b"\0").decode("ascii", errors="replace")
            if fmt in (3, 4) and n <= 40:
                payload = list(struct.unpack_from(order + str(n) + ("H" if fmt == 3 else "I"), source, off))
        tags[tag] = {"type": fmt, "count": n, "offset": off, "value": payload}
    return tags

base = directory(read("I", 4))
raw_pos = read("I", 12)
raw = directory(raw_pos)
exif = directory(base[0x8769]["value"][0])
maker_pos = exif[0x927c]["offset"]
maker = directory(maker_pos)
start, length = raw[273]["value"][0], raw[279]["value"][0]
end = start + length
assert 0 < start < end <= len(source) and source[start:start+2] == b"\xff\xd8"
p = start + 2
segments = []
while p + 4 < end:
    assert source[p] == 255
    p += 1
    while source[p] == 255:
        p += 1
    marker = source[p]
    p += 1
    size = struct.unpack_from(">H", source, p)[0]
    assert 2 <= size <= end - p
    data = source[p+2:p+size]
    details = {}
    if marker == 0xc3:
        precision, height, width, components = struct.unpack_from(">BHHB", data)
        details = dict(precision=precision, height=height, width=width, components=components, table=list(data[6:]))
    if marker == 0xda:
        details = {"header": list(data), "entropy_offset": p + size}
    segments.append({"marker": f"{marker:02x}", "length": size, "details": details})
    p += size
    if marker == 0xda:
        break

print(json.dumps({
    "source": "https://raw.pixls.us/getfile.php/1353/nice/Canon%20-%20EOS%20450D%20-%20RAW%20%283%3A2%29.CR2",
    "license": "https://creativecommons.org/publicdomain/zero/1.0/",
    "sha256": sha, "bytes": len(source), "byte_order": order, "make": base[271], "model": base[272],
    "orientation": base.get(274), "raw_ifd": raw_pos, "raw_tags": {f"{x:04x}": y for x, y in raw.items()},
    "sensor_info": maker.get(0x00e0), "color_data": maker.get(0x4001), "jpeg_markers": segments,
    "color_data_header_words": list(struct.unpack_from(order + "12H", source, maker[0x4001]["offset"])),
    "white_balance_candidate_126": list(struct.unpack_from(order + "4H", source, maker[0x4001]["offset"] + 126)),
    "jpeg_tail": source[end - 6:end].hex(),
}, indent=2))
