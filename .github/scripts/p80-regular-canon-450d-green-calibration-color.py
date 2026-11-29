"""Independent end-to-end color anchors from the CC0 camera sensor and registered calibration."""
import hashlib
import json
import math
import struct
import sys
from pathlib import Path

pgm = Path(sys.argv[1]).read_bytes().split(b"\n", 3)
assert pgm[0] == b"P5" and pgm[1] == b"3516 2328" and pgm[2] == b"65535"
raw = pgm[3]
assert len(raw) == 3516 * 2328 * 2
assert hashlib.sha256(raw).hexdigest() == "78a48b8796257c32e92d5c8b6c79036f5cda65d232f5a6258eb3bbefe4dca9c5"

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
inv_camera = inverse([[.6018,-.0617,-.0965],[-.8645,1.5881,.2975],[-.1530,.1719,.7642]])
neutral = [1018 / 2170, 1.0, 1018 / 1755]
scene_white = matvec(inv_camera, neutral)
normalized_white = [v / scene_white[1] for v in scene_white]
d65 = [.3127 / .3290, 1., (1.-.3127-.3290) / .3290]
adapt = [dst / src for dst, src in zip(matvec(bradford, d65), matvec(bradford, normalized_white))]
xyz_to_srgb = [[12831/3959,-329/214,-1974/3959],[-851781/878810,1648619/878810,36519/878810],[705/12673,-2585/12673,705/667]]
xyz_to_p3 = [[446124/178915,-333277/357830,-72051/178915],[-14852/17905,63121/35810,423/17905],[11844/330415,-50337/660830,316169/330415]]

def sample(x, y):
    return struct.unpack_from(">H", raw, (y * 3516 + x) * 2)[0]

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
        result.append((v-255) / (4095-255))
    return result

def encode(linear, ev):
    v = min(1., max(0., linear * 2.**ev))
    srgb = v * 12.92 if v <= .0031308 else 1.055 * v**(1/2.4) - .055
    return math.floor(srgb * 65535 + .5)

results = {}
for x,y in [(0,0),(1,0),(0,1),(71,26),(889,570),(1705,981),(1706,981),
            (2077,456),(2692,1600),(3455,2303)]:
    camera = native_camera(x+52,y+19)
    linear_xyz = matvec(inv_camera, camera)
    cones = matvec(bradford, linear_xyz)
    display_xyz = matvec(from_cones, [value * gain for value, gain in zip(cones, adapt)])
    results[f"{x},{y}"] = [list(encode(value,.5) for value in matvec(matrix,display_xyz))
                           for matrix in [xyz_to_srgb,xyz_to_p3]]

print(json.dumps(results, indent=2, sort_keys=True))
