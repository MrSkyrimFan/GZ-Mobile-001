"""Independent end-to-end color anchors from the CC0 camera sensor and registered calibration."""
import hashlib
import json
import math
import struct
import sys
from pathlib import Path

pgm = Path(sys.argv[1]).read_bytes().split(b"\n", 3)
assert pgm[0] == b"P5" and pgm[1] == b"4312 2876" and pgm[2] == b"65535"
raw = pgm[3]
assert len(raw) == 4312 * 2876 * 2
assert hashlib.sha256(raw).hexdigest() == "9c4b8c80682d7f9d87888cb5c8c4a9bb96135e61cfd79f33e2404a3bbae0c32a"

def matvec(matrix, vector):
    return [sum(a * b for a, b in zip(row, vector)) for row in matrix]

def inverse(matrix):
    work = [row[:] + [float(i == j) for j in range(3)] for i, row in enumerate(matrix)]
    for i in range(3):
        pivot = max(range(i, 3), key=lambda r: abs(work[r][i]))
        work[pivot], work[i] = work[i], work[pivot]
        coeff = work[i][i]
        work[i] = [v / coeff for v in work[i]]
        for r in range(3):
            if r != i:
                gain = work[r][i]
                work[r] = [a - gain * b for a, b in zip(work[r], work[i])]
    return [row[3:] for row in work]

bradford = [[.8951,.2664,-.1614],[-.7502,1.7135,.0367],[.0389,-.0685,1.0296]]
from_cones = inverse(bradford)
inv_camera = inverse([[.5784,-.0262,-.0821],[-.7539,1.5064,.2672],[-.1982,.2681,.7427]])
neutral = [1024 / 2114, 1.0, 1024 / 1515]
scene_white = matvec(inv_camera, neutral)
normalized_white = [v / scene_white[1] for v in scene_white]
d65 = [.3127 / .3290, 1., (1.-.3127-.3290) / .3290]
adapt = [dst / src for dst, src in zip(matvec(bradford, d65), matvec(bradford, normalized_white))]
xyz_to_srgb = [[12831/3959,-329/214,-1974/3959],[-851781/878810,1648619/878810,36519/878810],[705/12673,-2585/12673,705/667]]
xyz_to_p3 = [[446124/178915,-333277/357830,-72051/178915],[-14852/17905,63121/35810,423/17905],[11844/330415,-50337/660830,316169/330415]]

black_q = ((1024, 1023), (1025, 1025))

def sample(x, y):
    code = struct.unpack_from(">H", raw, (y * 4312 + x) * 2)[0]
    black = black_q[y % 2][x % 2]
    return (code - black) / (15319 - black)

def channel(x, y):
    return ((0, 1), (1, 2))[y % 2][x % 2]

def native_camera(x, y):
    own = channel(x, y)
    result = []
    for c in range(3):
        if c == own:
            v = sample(x, y)
        else:
            taps = [sample(nx, ny) for ny in range(y - 1,y + 2) for nx in range(x - 1,x + 2)
                    if channel(nx,ny) == c]
            v = sum(taps) / len(taps)
        result.append(v)
    return result

def encode(linear, ev):
    v = min(1., max(0., linear * 2.**ev))
    srgb = v * 12.92 if v <= .0031308 else 1.055 * v**(1/2.4) - .055
    return math.floor(srgb * 65535 + .5)

results = {}
for x,y in [(0,0),(1,0),(0,1),(71,26),(1407,981),(1408,981),(2847,1500),(2848,1500),
            (2077,456),(2692,1600),(4271,2847)]:
    camera = native_camera(x+32,y+23)
    linear_xyz = matvec(inv_camera, camera)
    cones = matvec(bradford, linear_xyz)
    display_xyz = matvec(from_cones, [value * gain for value, gain in zip(cones, adapt)])
    results[f"{x},{y}"] = [list(encode(value,.5) for value in matvec(matrix,display_xyz))
                           for matrix in [xyz_to_srgb,xyz_to_p3]]

print(json.dumps(results, indent=2, sort_keys=True))
