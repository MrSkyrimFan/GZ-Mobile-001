"""Read the actual exported RGB16 PNG without using any app code."""
import hashlib
import json
import struct
import sys
import zlib
from pathlib import Path

WIDTH, HEIGHT = 3456, 2304
path = Path(sys.argv[1])
assert 128 < path.stat().st_size < 64_000_000
data = path.read_bytes()
assert data[:8] == b"\x89PNG\r\n\x1a\n"
offset = 8
pieces = []
have_header = False
srgb = False
while offset < len(data):
    size, name = struct.unpack_from(">I4s", data, offset)
    start = offset + 8
    end = start + size
    assert end + 4 <= len(data)
    sample = data[start:end]
    assert (zlib.crc32(name + sample) & 0xFFFFFFFF) == struct.unpack_from(">I", data, end)[0]
    offset = end + 4
    if name == b"IHDR":
        assert not have_header and struct.unpack(">IIBBBBB", sample) == (WIDTH, HEIGHT, 16, 2, 0, 0, 0)
        have_header = True
    if name == b"sRGB":
        assert sample == b"\x00"
        srgb = True
    if name == b"IDAT":
        pieces.append(sample)
    if name == b"IEND":
        assert not sample and offset == len(data)
        break

assert have_header and srgb and pieces and name == b"IEND"
row_width = WIDTH * 6 + 1
decoder = zlib.decompressobj()
rows = decoder.decompress(b"".join(pieces), row_width * HEIGHT + 1)
assert decoder.eof and not decoder.unused_data and len(rows) == row_width * HEIGHT
assert all(rows[y * row_width] == 0 for y in range(HEIGHT))
reference = json.loads(Path(sys.argv[2]).read_text())
results = {}
for key, spaces in reference.items():
    x, y = map(int, key.split(","))
    actual = struct.unpack_from(">3H", rows, y * row_width + 1 + x * 6)
    expected = spaces[0]
    assert all(abs(a-b) <= 1 for a, b in zip(actual, expected)), (key, expected, actual)
    results[key] = list(actual)

print(json.dumps({
    "width": WIDTH, "height": HEIGHT, "bits": 16, "colorType": 2, "srgb": srgb,
    "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data), "samples": results
}, indent=2, sort_keys=True))
