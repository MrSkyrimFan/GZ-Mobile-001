"""Record full masked Bayer dimensions and selected original values using dcraw's independent PGM."""
import hashlib
import json
import struct
import sys
from pathlib import Path

raw = Path(sys.argv[1]).read_bytes()
meta = json.loads(Path(sys.argv[2]).read_text())
parts = raw.split(b"\n", 3)
assert parts[0] == b"P5", parts[0]
width, height = map(int, parts[1].split())
samples = parts[3]
assert len(samples) == 2*width*height and width == 3516 and height == 2328, (len(samples), width, height)
def sample(x, y):
    return struct.unpack_from(">H", samples, 2*(x + width*y))[0]

anchors = [(0,0), (51,18), (52,19), (100,100), (1000,500), (1757,1), (1758,1),
           (1757,1000), (1758,1000), (3507,2322), (3515,2327)]
print(json.dumps({
    "original": meta["sha256"], "sensor_width": width, "sensor_height": height,
    "bayer_big_endian_sha256": hashlib.sha256(samples).hexdigest(),
    "maximum_pgm": int(parts[2]), "samples": [[x, y, sample(x, y)] for x, y in anchors],
    "as_shot": meta["as_shot_color_data1"],
}, indent=2))
