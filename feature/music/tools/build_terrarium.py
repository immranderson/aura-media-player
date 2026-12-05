"""Regenerate the meter-scale, emissive terrarium models using only Python's standard library."""
import json
import math
import struct
from pathlib import Path

OUT = Path(__file__).resolve().parents[1] / "src/main/assets/garden"
OUT.mkdir(parents=True, exist_ok=True)
TAU = 2 * math.pi


def ring(count, radius, height, x=0, z=0, phase=0):
    return [(x + radius * math.cos(phase + i * TAU / count), height,
             z + radius * math.sin(phase + i * TAU / count)) for i in range(count)]


def skin(lower, upper):
    triangles = []
    for i in range(len(lower)):
        j = (i + 1) % len(lower)
        triangles.extend([(lower[i], upper[i], upper[j]), (lower[i], upper[j], lower[j])])
    return triangles


def gem(count, radius, bottom, height, x=0, z=0, phase=0):
    base = ring(count, radius, bottom + height * .13, x, z, phase)
    shoulder = ring(count, radius * .85, bottom + height * .68, x, z, phase + .16)
    apex = (x + radius * .32, bottom + height, z)
    foot = (x, bottom, z)
    return skin(base, shoulder) + [(shoulder[i-1], apex, shoulder[i]) for i in range(count)] + [
        (foot, base[i-1], base[i]) for i in range(count)]


def save(name, parts):
    data = bytearray()
    views, attrs, materials, primitives = [], [], [], []
    for color, triangles in parts:
        pos, normals = [], []
        for a, b, c in triangles:
            u, v = [q-p for p, q in zip(a, b)], [q-p for p, q in zip(a, c)]
            n = [u[(i+1)%3]*v[(i+2)%3] - u[(i+2)%3]*v[(i+1)%3] for i in range(3)]
            length = math.sqrt(sum(t*t for t in n))
            pos.extend([a, b, c])
            normals.extend([tuple(t/length for t in n)] * 3)
        attributes = {}
        for semantic, values in [('POSITION', pos), ('NORMAL', normals)]:
            attributes[semantic] = len(attrs)
            body = b''.join(struct.pack('<3f', *v) for v in values)
            attrs.append(dict(bufferView=len(views), componentType=5126, count=len(values), type="VEC3",
                              min=list(map(min, zip(*values))), max=list(map(max, zip(*values)))))
            views.append(dict(buffer=0, byteOffset=len(data), byteLength=len(body), target=34962))
            data.extend(body)
        # The Aura runtime requires an explicit index accessor for every primitive.
        indices = len(attrs)
        index_bytes = struct.pack('<' + 'H' * len(pos), *range(len(pos)))
        attrs.append(dict(bufferView=len(views), componentType=5123, count=len(pos), type="SCALAR",
                          min=[0], max=[len(pos)-1]))
        views.append(dict(buffer=0, byteOffset=len(data), byteLength=len(index_bytes), target=34963))
        data.extend(index_bytes)
        data.extend(bytes(-len(data) % 4))
        materials.append(dict(doubleSided=True, alphaMode='BLEND' if color[3] < 1 else 'OPAQUE',
                              emissiveFactor=[c*.53 for c in color[:3]],
                              pbrMetallicRoughness=dict(baseColorFactor=color, metallicFactor=.18, roughnessFactor=.36)))
        primitives.append(dict(attributes=attributes, indices=indices, material=len(materials)-1))
    model = dict(asset=dict(version="2.0"), scene=0, scenes=[dict(nodes=[0])], nodes=[dict(mesh=0)],
                 meshes=[dict(primitives=primitives)], materials=materials, accessors=attrs,
                 bufferViews=views, buffers=[dict(byteLength=len(data))])
    header = json.dumps(model, separators=(',', ':')).encode()
    header += b' ' * (-len(header) % 4)
    (OUT / (name + '.glb')).write_bytes(struct.pack('<4sII', b'glTF', 2, 28+len(header)+len(data))
        + struct.pack('<I4s', len(header), b'JSON') + header + struct.pack('<I4s', len(data), b'BIN\0') + data)


base = ring(10, .14, -.13)
rim = ring(10, .175, -.098)
waist = ring(10, .181, .035)
top = ring(10, .078, .16)
case = skin(base, rim) + [((0,-.13,0), base[i-1], base[i]) for i in range(10)]
soil = [((0,-.086,0), rim[i], rim[i-1]) for i in range(10)]
glass = skin(rim, waist) + skin(waist, top) + [((0,.163,0), top[i], top[i-1]) for i in range(10)]
brass = skin(top, ring(10,.078,.164)) + skin(rim,ring(10,.175,-.094))
save('lantern', [((.11,.19,.20,1),case), ((.13,.25,.21,1),soil), ((.96,.64,.27,1),brass), ((.32,.78,.78,.085),glass)])
save('crystals', [((.11,.86,.67,1),gem(6,.039,-.089,.179)), ((.27,.46,1,1),gem(5,.028,-.09,.122,-.053,.015)),
                  ((.78,.22,.55,1),gem(6,.025,-.089,.099,.053,-.037))])
spores = []
for i in range(14):
    a = TAU*i/14
    spores += gem(6,.005 + .003*(i%3),-.055+.07*(.5+.5*math.sin(i*2.3)),.017,.11*math.cos(a),.11*math.sin(a))
save('fireflies', [((1,.68,.18,1),spores)])


def ellipsoid(rx, ry, rz, y=0, x=0, z=0, segments=16, slices=8):
    rings = []
    for i in range(1, slices):
        angle = math.pi * i / slices
        radius = math.sin(angle)
        points = [(x + rx * radius * math.cos(j * TAU / segments),
                   y - ry * math.cos(angle),
                   z + rz * radius * math.sin(j * TAU / segments)) for j in range(segments)]
        rings.append(points)
    triangles = []
    for lower, upper in zip(rings, rings[1:]):
        triangles.extend(skin(lower, upper))
    first, last = rings[0], rings[-1]
    for i in range(segments):
        j = (i+1) % segments
        triangles.extend([((x,y-ry,z),first[i],first[j]), ((x,y+ry,z),last[j],last[i])])
    return triangles


def collar(radius, bottom, top, segments=20):
    lower = ring(segments, radius, bottom)
    upper = ring(segments, radius, top)
    return skin(lower, upper) + [((0,top,0),upper[(i+1)%segments],upper[i]) for i in range(segments)]


save('lava_case', [((.28,.12,.19,1), collar(.115,-.194,-.142) + collar(.075,.14,.194)),
                  ((.91,.43,.34,.10), ellipsoid(.106,.167,.106))])
save('lava_blob', [((1,.14,.42,1),ellipsoid(.045,.033,.044)),
                   ((1,.50,.18,1),ellipsoid(.030,.029,.031,.038,-.030,.024))])
save('lava_drop', [((.97,.31,.67,1),ellipsoid(.029,.040,.028))])

save('ferro_case', [((.23,.25,.30,1), collar(.161,-.123,-.098)),
                   ((.44,.57,.68,.10), ellipsoid(.160,.128,.160,.030))])
ferro = ellipsoid(.073,.054,.073)
for layer in range(3):
    height = -.034 + .034 * layer
    for i in range(9):
        angle = i * TAU / 9 + .33 * layer
        ferro += gem(5, .012, height, .042 + .013 * math.sin(i * 2.4),
                     .075 * math.cos(angle), .075 * math.sin(angle), angle)
save('ferro_core', [((.17,.22,.36,1),ferro),
                    ((.64,.35,.18,1),collar(.078,-.018,-.014))])
save('ferro_rings', [((.68,.39,.13,1), skin(ring(24,.115,-.050),ring(24,.109,-.046))),
                     ((.36,.52,.73,1), skin(ring(24,.137,-.064),ring(24,.131,-.061)))])

save('plasma_case', [((.32,.19,.36,1), collar(.106,-.182,-.120)),
                     ((.56,.38,.90,.11), ellipsoid(.145,.145,.145,.016))])
save('plasma_core', [((.91,.41,1,1),ellipsoid(.033,.033,.033,.016))])


def strand(angle, tilt):
    rings = []
    for i in range(1, 11):
        t = i / 10
        a = angle + .17 * math.sin(t * 12 + angle)
        center = (.131 * t * math.cos(a) * math.cos(tilt),
                  .016 + .129 * t * math.sin(tilt) + .013 * t * math.sin(t * 17 + angle),
                  .131 * t * math.sin(a) * math.cos(tilt))
        width = .0026 * (1-.55*t)
        rings.append([(center[0]+width*math.cos(j*TAU/6),
                       center[1]+width*math.sin(j*TAU/6),center[2]) for j in range(6)])
    return [triangle for a,b in zip(rings,rings[1:]) for triangle in skin(a,b)]


save('plasma_arcs', [
    ((.58,.21,1,1), [tri for i in range(6) for tri in strand(i*TAU/6,.58*math.sin(i*2.7))]),
    ((.19,.68,1,1), [tri for i in range(5) for tri in strand(i*TAU/5+.39,.72*math.cos(i*1.9))]),
])


def box(width, height, depth, x=0, y=0, z=0):
    x0, x1 = x - width / 2, x + width / 2
    y0, y1 = y - height / 2, y + height / 2
    z0, z1 = z - depth / 2, z + depth / 2
    corners = [(x0,y0,z0), (x1,y0,z0), (x1,y1,z0), (x0,y1,z0),
               (x0,y0,z1), (x1,y0,z1), (x1,y1,z1), (x0,y1,z1)]
    faces = [(0,2,1),(0,3,2),(4,5,6),(4,6,7),(0,4,7),(0,7,3),
             (1,2,6),(1,6,5),(0,1,5),(0,5,4),(3,7,6),(3,6,2)]
    return [tuple(corners[i] for i in face) for face in faces]


save('speaker_case', [((.10,.075,.055,1), box(.25,.38,.24)),
                      ((.035,.038,.04,1), box(.22,.35,.006,z=.123))])
save('speaker_woofer', [((.08,.09,.10,1), ellipsoid(.085,.085,.014,y=-.065,z=.13)),
                        ((.26,.28,.30,1), ellipsoid(.032,.032,.008,y=-.065,z=.144))])
save('speaker_tweeter', [((.15,.15,.16,1), ellipsoid(.033,.033,.01,y=.105,z=.13))])


def galaxy_particles(spiral):
    import random
    rng = random.Random(731 if spiral else 417)
    clouds = [[], [], []]
    for index in range(145):
        radius = .125 * math.sqrt(rng.random())
        angle = index % 3 * TAU / 3 + radius * 33 + rng.gauss(0, .23) if spiral else rng.uniform(0, TAU)
        x, z = radius * math.cos(angle), radius * math.sin(angle)
        y = z * .43 + rng.gauss(0, .014) if spiral else rng.uniform(-.083, .083)
        size = rng.uniform(.0014, .004)
        clouds[index % 3] += gem(4, size, y - size, 2 * size, x, z)
    return list(zip([(.75,.89,1,1), (.54,.38,1,1), (.99,.53,.34,1)], clouds))


save('galaxy_shell', [((.29,.49,.70,.085), box(.32,.32,.32)),
                      ((.08,.12,.17,1), box(.33,.024,.33,y=-.164))])
save('nebula_shell', [((.43,.52,.87,.09), ellipsoid(.169,.169,.169, segments=24,slices=12)),
                      ((.075,.085,.14,1), collar(.113,-.179,-.155))])
save('galaxy_stars', galaxy_particles(True))
save('nebula_stars', galaxy_particles(False))
save('glass_core', [((1,.66,.40,1), ellipsoid(.019,.016,.019))])
save('sub_case', [((.08,.065,.059,1), box(.34,.34,.34)),
                  ((.055,.060,.069,1), box(.32,.32,.008,z=.173))])
save('sub_woofer', [((.08,.09,.10,1), ellipsoid(.129,.129,.018,z=.178))])
save('sub_cap', [((.22,.25,.28,1), ellipsoid(.055,.055,.011,z=.196))])

outline = []
for side in (-1, 1):
    for opposite in (-1, 1):
        outline += box(.37,.002,.002,y=side*.205,z=opposite*.185)
        outline += box(.002,.41,.002,x=side*.185,z=opposite*.185)
        outline += box(.002,.002,.37,x=side*.185,y=opposite*.205)
save('selection_outline', [((.34,.83,1,1), outline)])


# Nearby campsite geometry. The panorama continues to supply the distant sky.
tent_left = (-.86, -1.16, -3.1)
tent_right = (.86, -1.16, -3.1)
tent_peak = (0, .02, -3.1)
tent_back_left = (-.82, -1.16, -4.85)
tent_back_right = (.82, -1.16, -4.85)
tent_back_peak = (0, -.12, -4.85)
tent_flanks = [
    (tent_left, tent_back_left, tent_back_peak), (tent_left, tent_back_peak, tent_peak),
    (tent_right, tent_peak, tent_back_peak), (tent_right, tent_back_peak, tent_back_right),
    (tent_back_left, tent_back_right, tent_back_peak),
]
tent_entry = (-.40, -1.16, -3.09), (.40, -1.16, -3.09), (0, -.48, -3.09)
tent_front = [(tent_left, tent_right, tent_peak)]
pine_canopies = []
pine_trunks = []
for i in range(17):
    azimuth = (i - 8) * .22
    radius = 6.5 + (i % 4) * .72
    x, z = radius * math.sin(azimuth), -radius * math.cos(azimuth)
    height = 1.75 + (i % 5) * .29
    pine_trunks += box(.096, .75, .096, x=x, y=-.83, z=z)
    for tier in range(3):
        y = -.80 + tier * height * .23
        foliage = ring(9, height * (.30 - .055 * tier), y, x, z, phase=i * .36)
        tip = (x, y + height * .54, z)
        pine_canopies += [(foliage[j - 1], tip, foliage[j]) for j in range(len(foliage))]

save('campsite', [
    ((.044,.064,.066,1), box(24,.02,24,y=-1.18)),
    ((.081,.108,.106,1), pine_canopies), ((.110,.090,.087,1), pine_trunks),
    ((.27,.111,.059,1), tent_flanks), ((.38,.20,.10,1), tent_front),
    ((.048,.036,.040,1), [tent_entry]),
    ((.14,.10,.075,1), box(.32,.18,.30,x=1.05,y=-1.08,z=-2.8)),
    ((1,.57,.21,1), box(.11,.17,.11,x=1.05,y=-.91,z=-2.8)),
])
