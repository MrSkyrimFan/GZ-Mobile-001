"""Read all original 14-bit Bayer samples through independent dcraw's masked output."""
import hashlib
import json
import struct
import sys
from pathlib import Path

source = Path(sys.argv[1]).read_bytes()
shape = json.loads(Path(sys.argv[2]).read_text())
head, dimensions, maximum, raw = source.split(b"\n", 3)
assert head == b"P5" and maximum == b"65535"
width, height = map(int, dimensions.split())
reported = shape["sensor_info"]["value"]
assert (width, height) == tuple(reported[1:3]) and len(raw) == 2 * width * height
left, top, right, bottom = reported[5:9]
assert 0 <= left <= right < width and 0 <= top <= bottom < height
slice_info = shape["raw_tags"]["c640"]["value"]
seam = slice_info[1]
assert 0 < seam < width
samples = [(0,0), (left,top), (left+1,top), (left,top+1), (1000,500),
           (seam-1,1), (seam,1), (seam-1,1000), (seam,1000), (right,bottom),(width-1,height-1)]
def sample(x, y):
    return struct.unpack_from(">H", raw, 2 * (y * width + x))[0]
def median(values):
    values = sorted(values)
    return values[len(values)//2]
dark_edge = [sample(x,y) for y in range(40,height-40,16) for x in range(2, min(left-4,20),2)]
assert dark_edge
print(json.dumps({
    "source_sha256": shape["sha256"],
    "stored_width": width, "stored_height": height,
    "nominal_maker_active": [left,top,right,bottom],
    "dcraw_raw_sha256": hashlib.sha256(raw).hexdigest(),
    "raw_points": [[x,y,sample(x,y)] for x,y in samples],
    "measured_dark_edge_median": median(dark_edge),
    "raw_slices": slice_info,
}, indent=2))
