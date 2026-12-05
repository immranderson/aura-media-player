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
