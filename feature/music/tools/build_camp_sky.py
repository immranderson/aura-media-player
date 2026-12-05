"""Build the Camp star atlas from the HYG v4.1 CSV. See assets/credits/camp_sky.txt."""

import argparse
import csv
import math
from pathlib import Path
import struct
import zlib

WIDTH = 3072
HEIGHT = 1536
LATITUDE = math.radians(37)
SIDEREAL = math.radians(88)  # 5h52m
OUTPUT = Path(__file__).resolve().parents[1] / "src/main/res/drawable-nodpi/camp_sky.png"

# Hipparcos IDs. These paths connect neighboring vertices of each asterism.
LINES = (
    (27989, 25336, 25930, 26311, 26727, 27989),  # Orion shoulders and belt
    (25930, 24436, 27366, 26727),
    (746, 3179, 4427, 6686, 8886),  # Cassiopeia
    (54061, 53910, 58001, 59774, 54061),  # Big Dipper bowl
    (59774, 62956, 65378, 67301),
    (102098, 100453, 95947),  # Cygnus
    (97165, 100453, 102488),
    (27989, 32349, 37279, 27989),  # Winter Triangle
)


def local_direction(ra, dec):
    hour_angle = SIDEREAL - ra
    meridian = math.cos(dec) * math.cos(hour_angle)
    north_pole = math.sin(dec)
    return (
        -math.cos(dec) * math.sin(hour_angle),
        meridian * math.cos(LATITUDE) + north_pole * math.sin(LATITUDE),
        meridian * math.sin(LATITUDE) - north_pole * math.cos(LATITUDE),
    )


def atlas_position(x, y, z):
    altitude = math.atan2(y, math.hypot(x, z))
    return (
        WIDTH * (.5 + math.atan2(x, z) / math.tau),
        HEIGHT * (.5 - altitude / math.pi),
        math.cos(altitude),
    )


def splat(pixels, direction, radius, intensity, channel):
    x, y, cosine = atlas_position(*direction)
    radius_x = min(radius / max(cosine, .08), 10)
    for row in range(max(0, math.floor(y - radius)), min(HEIGHT, math.ceil(y + radius))):
        for column in range(math.floor(x - radius_x), math.ceil(x + radius_x)):
            distance = ((row + .5 - y) / radius) ** 2 + ((column + .5 - x) / radius_x) ** 2
            if distance < 1:
                index = (row * WIDTH + column % WIDTH) * 3 + channel
                pixels[index] = max(pixels[index], round(intensity * (1 - distance) ** 1.6))


def chunk(kind, payload):
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))


def build(catalog, output):
    pixels = bytearray(WIDTH * HEIGHT * 3)
    hip = {}
    count = 0
    with catalog.open(newline="", encoding="utf-8") as source:
        for row in csv.DictReader(source):
            magnitude = float(row["mag"])
            if int(row["id"]) == 0 or magnitude > 6.5:
                continue
            direction = local_direction(float(row["rarad"]), float(row["decrad"]))
            if row["hip"]:
                hip[int(row["hip"])] = direction
            if direction[1] < -.01:
                continue
            brightness = min(1, 10 ** (-.22 * (magnitude - .8)))
            splat(pixels, direction, 1.1 + .9 * brightness, 18 + 235 * brightness, 0)
            count += 1

    for line in LINES:
        for start, end in zip(line, line[1:]):
            a, b = hip[start], hip[end]
            steps = math.ceil(math.dist(a, b) * HEIGHT)
            for i in range(steps + 1):
                t = i / steps
                direction = tuple(x + (y - x) * t for x, y in zip(a, b))
                if direction[1] >= -.01:
                    splat(pixels, direction, 1.05, 176, 1)

    rows = b"".join(b"\0" + pixels[i:i + WIDTH * 3] for i in range(0, len(pixels), WIDTH * 3))
    header = struct.pack(">IIBBBBB", WIDTH, HEIGHT, 8, 2, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")
    output.write_bytes(png)
    print(f"{count} stars, {len(png)} bytes")
    print("Galactic north:", local_direction(math.radians(192.85948), math.radians(27.12825)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("catalog", type=Path)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    build(args.catalog, args.output)
