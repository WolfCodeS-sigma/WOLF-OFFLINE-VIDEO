#!/usr/bin/env python3
"""Grade the film's character in the GLB it ships in.

`character/mpfb-human-mixamo.glb` shipped with **one** material called `Material`,
`baseColorFactor` (0.8, 0.8, 0.8), roughness 0.5, `images: []`, `textures: 0`. Every frame of
the demo film therefore showed a grey-blue solid instead of a man: the frames of run
52461041256 and the frame at /downloads/film9f/f_20.png both read as a statue, not a person.

The project's other character asset (`character/wolf-character-walk.glb`) already carries the
approved recipe as four separate materials - skin (0.52, 0.36, 0.29) at roughness 0.62, cloth
(0.075, 0.070, 0.064) at 0.92, a dark eye at 0.12 and a near-black shoe. That asset is rigged
properly but it is not the one the film renders: its skinned bind pose lands 2.08 m **below**
the world origin (measured from its own inverse bind matrices), so switching the plan to it
would bury the figure in the floor. The demo plan's asset stands on the floor (feet at y = 0).

So this script grades the asset the plan actually renders, and leaves its geometry alone. The
GLB holds one primitive and one material, so the grading has to come from the mesh itself:
the parts are separated by connected components of the index buffer, and each component is
classified by where it sits on the body. The component table this was written against:

  4170 verts  y 0.078..0.994  x +-0.294   the body shell
  3203 verts  y 0.961..1.115  x +-0.058   the head
  2392 verts  y 0.089..0.962  x +-0.298   the second body shell
  1817 verts  y 0.636..0.724  x +-0.254..0.327 (two of them)   the hands
  1224 verts  y 0.019..0.086  x +-0.115..0.178 (two of them)   the shoes
  68 verts    y 0.99..1.006   z 0.062..0.099 (pairs)           the eyes

Classification, in this order:

  eye   a head component of at most 130 vertices whose own box sits in front of z = 0.05
  skin  a component whose lowest vertex is above y = 0.955 (the head and its features)
  skin  a component of 1000+ vertices hanging at y 0.55..0.85 with its centre past |x| = 0.22
        (the hands, at hip height with the arms down)
  shoe  a component whose highest vertex is below y = 0.11
  cloth everything else - the body shells, the legs, the torso

Each class becomes its own primitive with its own material, sharing the same vertex
accessors and the same ten morph targets, so vertex, skin and animation data are untouched
and only the index buffer is re-cut. The base colour rides on `baseColorFactor`, which is
exactly what glTF multiplies the (absent) texture by, so nothing here needs a texel.

Run from the repository root:

  python3 scripts/bake-human-material.py

It rewrites `app/src/main/assets/character/mpfb-human-mixamo.glb` in place and prints what it
changed. It is idempotent: a second run reports no change and exits 0.
"""

import hashlib
import json
import os
import struct
import sys

GLB = "app/src/main/assets/character/mpfb-human-mixamo.glb"

JSON_CHUNK = 0x4E4F534A
BIN_CHUNK = 0x004E4942

# The recipe the project already uses for this character in
# character/wolf-character-walk.glb. Same numbers, so the two assets grade to the same man.
MATERIALS = [
    # name, baseColorFactor (linear), roughness, metallic
    ("human_skin", (0.52, 0.36, 0.29, 1.0), 0.62, 0.0),
    ("human_cloth", (0.075, 0.070, 0.064, 1.0), 0.92, 0.0),
    ("human_shoe", (0.020, 0.018, 0.016, 1.0), 0.55, 0.0),
    ("human_eye", (0.006, 0.006, 0.007, 1.0), 0.12, 0.0),
]
CLASS_ORDER = ["skin", "cloth", "shoe", "eye"]
CLASS_MATERIAL = {"skin": 0, "cloth": 1, "shoe": 2, "eye": 3}

# Where the classification cuts. Every number is measured off the component table in the
# docstring, not chosen by eye.
HEAD_BOTTOM_Y = 0.955
EYE_MAX_VERTICES = 130
EYE_FRONT_Z = 0.05
HAND_MIN_VERTICES = 1000
HAND_MIN_Y = 0.55
HAND_MAX_Y = 0.85
HAND_MIN_ABS_X = 0.22
SHOE_TOP_Y = 0.11


def read_glb(path):
    data = open(path, "rb").read()
    magic, version, length = struct.unpack_from("<III", data, 0)
    if magic != 0x46546C67:
        raise SystemExit(f"{path} is not a GLB")
    if version != 2:
        raise SystemExit(f"{path} is glTF {version}, expected 2")
    offset = 12
    doc = None
    binary = b""
    while offset < length:
        size, kind = struct.unpack_from("<II", data, offset)
        chunk = data[offset + 8:offset + 8 + size]
        if kind == JSON_CHUNK:
            doc = json.loads(chunk.decode("utf-8"))
        elif kind == BIN_CHUNK:
            binary = chunk
        offset += 8 + size + ((4 - size % 4) % 4)
    if doc is None or not binary:
        raise SystemExit(f"{path} has no JSON or no BIN chunk")
    return doc, binary


def write_glb(path, doc, binary):
    payload = json.dumps(doc, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    payload += b" " * ((4 - len(payload) % 4) % 4)
    body = binary + b"\x00" * ((4 - len(binary) % 4) % 4)
    total = 12 + 8 + len(payload) + 8 + len(body)
    out = bytearray()
    out += struct.pack("<III", 0x46546C67, 2, total)
    out += struct.pack("<II", len(payload), JSON_CHUNK) + payload
    out += struct.pack("<II", len(body), BIN_CHUNK) + body
    open(path, "wb").write(bytes(out))


def accessor_values(doc, binary, index):
    accessor = doc["accessors"][index]
    view = doc["bufferViews"][accessor["bufferView"]]
    start = view.get("byteOffset", 0) + accessor.get("byteOffset", 0)
    components = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}[accessor["type"]]
    fmt = {5120: "b", 5121: "B", 5122: "h", 5123: "H", 5125: "I", 5126: "f"}[accessor["componentType"]]
    size = struct.calcsize(fmt)
    stride = view.get("byteStride") or size * components
    return [
        struct.unpack_from("<" + fmt * components, binary, start + i * stride)
        for i in range(accessor["count"])
    ]


def components_of(vertex_count, indices):
    """Connected components of the triangle graph, as a root index per vertex."""
    parent = list(range(vertex_count))

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def union(a, b):
        ra, rb = find(a), find(b)
        if ra != rb:
            parent[rb] = ra

    for t in range(0, len(indices), 3):
        a, b, c = indices[t], indices[t + 1], indices[t + 2]
        union(a, b)
        union(b, c)
    return [find(v) for v in range(vertex_count)]


def classify(positions, roots):
    """One class name per vertex, from the component each vertex belongs to."""
    boxes = {}
    for vertex, root in enumerate(roots):
        box = boxes.setdefault(root, [0, [1e9] * 3, [-1e9] * 3])
        box[0] += 1
        p = positions[vertex]
        for axis in range(3):
            box[1][axis] = min(box[1][axis], p[axis])
            box[2][axis] = max(box[2][axis], p[axis])

    class_of_root = {}
    for root, (count, low, high) in boxes.items():
        if low[1] >= HEAD_BOTTOM_Y:
            # The eyes are the small shells in front of the face; the rest of the head is skin.
            class_of_root[root] = "eye" if count <= EYE_MAX_VERTICES and low[2] >= EYE_FRONT_Z else "skin"
        elif (
            count >= HAND_MIN_VERTICES
            and HAND_MIN_Y <= high[1] <= HAND_MAX_Y
            and (low[0] >= HAND_MIN_ABS_X or high[0] <= -HAND_MIN_ABS_X)
        ):
            class_of_root[root] = "skin"
        elif high[1] <= SHOE_TOP_Y:
            class_of_root[root] = "shoe"
        else:
            class_of_root[root] = "cloth"
    return [class_of_root[root] for root in roots], boxes, class_of_root


def main():
    if not os.path.exists(GLB):
        raise SystemExit(f"run this from the repository root: {GLB} is not here")

    doc, binary = read_glb(GLB)
    names = [m.get("name", "") for m in doc.get("materials", [])]
    if "human_skin" in names:
        print(f"{GLB} is already graded ({len(names)} materials: {', '.join(names)}) - no change")
        return 0

    mesh = doc["meshes"][0]
    if len(mesh["primitives"]) != 1:
        raise SystemExit(f"expected one primitive, found {len(mesh['primitives'])}")
    primitive = mesh["primitives"][0]
    if "indices" not in primitive:
        raise SystemExit("the primitive is not indexed, so its parts cannot be separated")

    positions = accessor_values(doc, binary, primitive["attributes"]["POSITION"])
    indices = [v[0] for v in accessor_values(doc, binary, primitive["indices"])]
    roots = components_of(len(positions), indices)
    classes, boxes, class_of_root = classify(positions, roots)

    # Every triangle goes to the class of its first vertex. A triangle that straddles two
    # classes would be a seam in the mesh; there is none, because the parts are separate
    # shells, but this checks instead of assuming.
    per_class = {name: [] for name in CLASS_ORDER}
    straddling = 0
    for t in range(0, len(indices), 3):
        a, b, c = indices[t], indices[t + 1], indices[t + 2]
        if not (classes[a] == classes[b] == classes[c]):
            straddling += 1
        per_class[classes[a]].extend((a, b, c))
    if straddling:
        print(f"note: {straddling} triangles straddle two classes and follow their first vertex")

    for name in CLASS_ORDER:
        if not per_class[name]:
            raise SystemExit(f"class {name} came out empty - the classification rules are wrong")

    # The new index buffers go on the end of the BIN chunk; nothing already in it moves.
    component_type = doc["accessors"][primitive["indices"]]["componentType"]
    fmt = {5121: "B", 5123: "H", 5125: "I"}[component_type]
    buffer = bytearray(binary)
    while len(buffer) % 4:
        buffer += b"\x00"

    new_primitives = []
    for name in CLASS_ORDER:
        values = per_class[name]
        offset = len(buffer)
        buffer += struct.pack("<" + fmt * len(values), *values)
        while len(buffer) % 4:
            buffer += b"\x00"
        doc["bufferViews"].append(
            {
                "buffer": 0,
                "byteOffset": offset,
                "byteLength": len(values) * struct.calcsize(fmt),
                "target": 34963,
            }
        )
        doc["accessors"].append(
            {
                "bufferView": len(doc["bufferViews"]) - 1,
                "componentType": component_type,
                "count": len(values),
                "type": "SCALAR",
            }
        )
        cut = {
            "attributes": dict(primitive["attributes"]),
            "indices": len(doc["accessors"]) - 1,
            "material": CLASS_MATERIAL[name],
        }
        if "targets" in primitive:
            cut["targets"] = [dict(target) for target in primitive["targets"]]
        new_primitives.append(cut)

    doc["materials"] = [
        {
            "name": name,
            "pbrMetallicRoughness": {
                "baseColorFactor": list(factor),
                "metallicFactor": metallic,
                "roughnessFactor": roughness,
            },
        }
        for name, factor, roughness, metallic in MATERIALS
    ]
    mesh["primitives"] = new_primitives
    doc["buffers"][0]["byteLength"] = len(buffer)

    write_glb(GLB, doc, bytes(buffer))

    digest = hashlib.sha256(open(GLB, "rb").read()).hexdigest()
    size = os.path.getsize(GLB)
    print(f"graded {GLB}")
    print(f"  materials: {', '.join(m[0] for m in MATERIALS)}")
    for name in CLASS_ORDER:
        verts = sum(1 for value in classes if value == name)
        print(f"  {name:<6} {len(per_class[name]) // 3:6d} triangles, {verts:6d} vertices")
    print(f"  bytes {size}, sha256 {digest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
