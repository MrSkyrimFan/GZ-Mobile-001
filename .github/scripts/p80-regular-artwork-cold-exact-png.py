"""Independently read the actual portable artwork's exported RGB/RGBA PNG."""
import hashlib
import json
import struct
import sys
import zlib
from pathlib import Path

data = Path(sys.argv[1]).read_bytes()
assert 50 < len(data) < 1_000_000 and data[:8] == b"\x89PNG\r\n\x1a\n"
offset = 8
parts = []
width = height = channels = None
while offset + 12 <= len(data):
    size, kind = struct.unpack_from(">I4s", data, offset)
    start, end = offset + 8, offset + 8 + size
    assert end + 4 <= len(data)
    payload = data[start:end]
    assert zlib.crc32(kind + payload) & 0xffffffff == struct.unpack_from(">I", data, end)[0]
    offset = end + 4
    if kind == b"IHDR":
        width, height, bits, color, comp, filt, interlace = struct.unpack(">IIBBBBB", payload)
        assert (width, height, bits, comp, filt, interlace) == (64,64,8,0,0,0)
        channels = {2:3, 6:4}[color]
    if kind == b"IDAT":
        parts.append(payload)
    if kind == b"IEND":
        assert size == 0 and offset == len(data)
        break
assert channels and parts and kind == b"IEND"
stride = width * channels
decoder = zlib.decompressobj()
out = decoder.decompress(b"".join(parts), (stride + 1)*height + 1)
assert decoder.eof and not decoder.unused_data and len(out) == (stride + 1)*height

def paeth(a,b,c):
    x = a+b-c
    return min([(abs(x-a),0,a),(abs(x-b),1,b),(abs(x-c),2,c)])[2]

rows = []
above = bytearray(stride)
for y in range(height):
    begin = (stride + 1)*y
    mode = out[begin]
    assert 0 <= mode <= 4
    row = bytearray(out[begin+1:begin+1+stride])
    for i, value in enumerate(row):
        left = row[i-channels] if i>=channels else 0
        up = above[i]
        diag = above[i-channels] if i>=channels else 0
        prediction = (0,left,up,(left+up)//2,paeth(left,up,diag))[mode]
        row[i] = (value+prediction)&255
    rows.append(row)
    above = row
def at(x,y):
    return list(rows[y][x*channels:(x+1)*channels]) + ([255] if channels == 3 else [])
red, white = at(25,25),at(42,42)
assert red == [255,0,0,255] and white == [255,255,255,255], (red,white)
print(json.dumps({"width": width,"height":height,"red_at_25_25":red,"white_at_42_42":white,
                  "sha256":hashlib.sha256(data).hexdigest()},indent=2))
