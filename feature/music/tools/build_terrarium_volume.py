"""Bake the Galaxy Cube and Nebula Globe's RGB density fields into padded slice atlases."""

import math
from pathlib import Path
import random
import struct
import zlib

RESOLUTION = 64
TILES = 8
PADDING = 1
TILE = RESOLUTION + 2 * PADDING
WIDTH = TILE * TILES
OUTPUT = Path(__file__).resolve().parents[1] / "src/main/res/drawable-nodpi"


def smooth(value):
    t = max(0.0, min(1.0, value))
    return t * t * (3.0 - 2.0 * t)


def mix(a, b, t):
    return a + (b - a) * t


def noise(x, y, z):
    i, j, k = math.floor(x), math.floor(y), math.floor(z)
    u, v, w = smooth(x - i), smooth(y - j), smooth(z - k)

    def row(dy, dz):
        a = LATTICE[(k + dz) % 16][(j + dy) % 16]
        return mix(a[i % 16], a[(i + 1) % 16], u)

    return mix(mix(row(0, 0), row(1, 0), v), mix(row(0, 1), row(1, 1), v), w)


def density_fields(x, y, z):
    extent = x * x + y * y + z * z
    if extent >= .99:
        return (0, 0, 0), (0, 0, 0)
    boundary = 1.0 - smooth((extent - .69) / .30)
    cloud = noise(x * 3.4 + 2, y * 3.4, z * 3.4)
    grit = noise(x * 7.8, y * 7.8 + 3, z * 7.8)
    turbulence = .73 * cloud + .27 * grit

    vertical = .73 * y - .68 * z
    across = .68 * y + .73 * z
    radius = math.hypot(x, across)
    arms = .5 + .5 * math.cos(2 * math.atan2(across, x) - 4.1 * math.log(radius + .16) + turbulence)
    disk = math.exp(-12 * abs(vertical) - 2.2 * radius * radius)
    haze = (.13 + .79 * arms ** 2) * disk * (.32 + .68 * turbulence)
    core = math.exp(-15 * extent) * (.8 + .2 * turbulence)
    galaxy = (boundary * haze, boundary * haze * (.25 + .72 * grit), boundary * core)

    # Mix two offset, curved cloud banks. The gaps between them stay empty from any view.
    curl = .31 * math.sin(3.1 * z + 1.5 * x) + .32 * (cloud - .5)
    blue = math.exp(-3.8 * ((x + .26) ** 2 + (y - curl) ** 2 + .54 * z * z))
    rose = math.exp(-4.4 * ((x - .19) ** 2 + (y + curl - .14) ** 2 + .85 * (z + .19) ** 2))
    strands = smooth((turbulence - .23) / .52)
    nebula = (boundary * blue * strands, boundary * rose * (1.0 - .65 * cloud) * strands,
              boundary * .20 * math.exp(-9.0 * extent) * grit)
    return galaxy, nebula


def write_atlas(path, voxels):
    scanlines = bytearray()
    for y in range(WIDTH):
        tile_y, row = divmod(y, TILE)
        row = max(0, min(RESOLUTION - 1, row - PADDING))
        scanlines.append(0)
        for tile_x in range(TILES):
            z = tile_y * TILES + tile_x
            start = (z * RESOLUTION + row) * RESOLUTION * 3
            data = voxels[start:start + RESOLUTION * 3]
            scanlines.extend(data[:3] + data + data[-3:])

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    header = struct.pack(">IIBBBBB", WIDTH, WIDTH, 8, 2, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
                     chunk(b"IDAT", zlib.compress(scanlines, 9)) + chunk(b"IEND", b""))


if __name__ == "__main__":
    generator = random.Random(85)
    LATTICE = [[[generator.random() for _ in range(16)] for _ in range(16)] for _ in range(16)]
    coordinates = [2 * i / (RESOLUTION - 1) - 1 for i in range(RESOLUTION)]
    galaxy_atlas = bytearray()
    nebula_atlas = bytearray()
    for z in coordinates:
        for y in coordinates:
            for x in coordinates:
                galaxy, nebula = density_fields(x, y, z)
                galaxy_atlas.extend(round(255 * c) for c in galaxy)
                nebula_atlas.extend(round(255 * c) for c in nebula)
    write_atlas(OUTPUT / "galaxy_density.png", galaxy_atlas)
    write_atlas(OUTPUT / "nebula_density.png", nebula_atlas)
