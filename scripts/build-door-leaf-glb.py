#!/usr/bin/env python3
"""Builds the wooden door leaf as a glTF binary with its opening baked in (R-10.28).

Why a GLB and not a runtime transform: writing a transform on a Filament entity every frame
stalls this backend (runs 54-64, and 52428216279 where the door segment ran for three hours while
the others took thirty-five minutes). A glTF with its own animation clip is played by gltfio's
Animator, which is the path the character already uses and which this backend carries.

The leaf is authored with its hinge on the +X edge of the mesh's own origin: the node rotates
about Y at x = 0, so the geometry swings out of the jamb instead of about the room's middle.

Usage: python3 scripts/build-door-leaf-glb.py <texture.jpg> <out.glb>
"""
import json
import struct
import sys

FPS = 24
OPEN_FRAMES = 40
MAX_ANGLE = 66.0
WIDTH = 0.95
HEIGHT = 2.05
THICKNESS = 0.04
TILE_METRES = 1.5


def box():
    hx, hy, hz = WIDTH / 2.0, HEIGHT / 2.0, THICKNESS / 2.0
    # The hinge is at x = 0, so the box runs from 0 to WIDTH.
    cx = WIDTH / 2.0
    faces = [
        ((0, 0, 1), [(-hx, -hy, hz), (hx, -hy, hz), (hx, hy, hz), (-hx, hy, hz)]),
        ((0, 0, -1), [(hx, -hy, -hz), (-hx, -hy, -hz), (-hx, hy, -hz), (hx, hy, -hz)]),
        ((0, 1, 0), [(-hx, hy, hz), (hx, hy, hz), (hx, hy, -hz), (-hx, hy, -hz)]),
        ((0, -1, 0), [(-hx, -hy, -hz), (hx, -hy, -hz), (hx, -hy, hz), (-hx, -hy, hz)]),
        ((1, 0, 0), [(hx, -hy, hz), (hx, -hy, -hz), (hx, hy, -hz), (hx, hy, hz)]),
        ((-1, 0, 0), [(-hx, -hy, -hz), (-hx, -hy, hz), (-hx, hy, hz), (-hx, hy, -hz)]),
    ]
    positions, normals, uvs, indices = [], [], [], []
    for face_index, (normal, corners) in enumerate(faces):
        width = THICKNESS if abs(normal[0]) > 0.5 else WIDTH
        height = THICKNESS if abs(normal[1]) > 0.5 else HEIGHT
        u, v = width / TILE_METRES, height / TILE_METRES
        for corner in corners:
            positions.extend([corner[0] + cx, corner[1], corner[2]])
            normals.extend(normal)
        uvs.extend([0, 0, u, 0, u, v, 0, v])
        base = face_index * 4
        indices.extend([base, base + 1, base + 2, base, base + 2, base + 3])
    return positions, normals, uvs, indices


def quaternion_y(degrees):
    import math
    half = math.radians(degrees) / 2.0
    return [0.0, math.sin(half), 0.0, math.cos(half)]


def smoothstep(t):
    return t * t * (3.0 - 2.0 * t)


def main():
    texture_path, out_path = sys.argv[1], sys.argv[2]
    positions, normals, uvs, indices = box()
    with open(texture_path, "rb") as handle:
        image = handle.read()

    blob = bytearray()
    views = []

    def add_view(data, target=None):
        while len(blob) % 4:
            blob.append(0)
        offset = len(blob)
        blob.extend(data)
        view = {"buffer": 0, "byteOffset": offset, "byteLength": len(data)}
        if target:
            view["target"] = target
        views.append(view)
        return len(views) - 1

    pos_view = add_view(struct.pack("<%df" % len(positions), *positions), 34962)
    nor_view = add_view(struct.pack("<%df" % len(normals), *normals), 34962)
    uv_view = add_view(struct.pack("<%df" % len(uvs), *uvs), 34962)
    idx_view = add_view(struct.pack("<%dH" % len(indices), *indices), 34963)

    # The opening: 0 degrees at frame 0, held shut until a third of the way in, then eased to
    # 66 degrees, exactly as WolfDoorAction computes it for the JVM tests.
    start_frame = 14
    times, rotations = [], []
    for frame in range(0, start_frame + OPEN_FRAMES + 1, 2):
        t = (frame - start_frame) / float(OPEN_FRAMES)
        angle = MAX_ANGLE * smoothstep(min(max(t, 0.0), 1.0))
        times.append(frame / float(FPS))
        rotations.extend(quaternion_y(angle))
    time_view = add_view(struct.pack("<%df" % len(times), *times))
    rot_view = add_view(struct.pack("<%df" % len(rotations), *rotations))
    image_view = add_view(image)

    gltf = {
        "asset": {"version": "2.0", "generator": "wolf-door-leaf"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [
            {"name": "door-leaf", "mesh": 0, "rotation": [0.0, 0.0, 0.0, 1.0]},
        ],
        "meshes": [{
            "name": "door-leaf",
            "primitives": [{
                "attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2},
                "indices": 3,
                "material": 0,
            }],
        }],
        "materials": [{
            "name": "door-wood",
            "pbrMetallicRoughness": {
                "baseColorTexture": {"index": 0},
                "metallicFactor": 0.0,
                "roughnessFactor": 0.85,
            },
            "doubleSided": True,
        }],
        "textures": [{"sampler": 0, "source": 0}],
        "samplers": [{"magFilter": 9729, "minFilter": 9987, "wrapS": 10497, "wrapT": 10497}],
        "images": [{"bufferView": image_view, "mimeType": "image/jpeg"}],
        "accessors": [
            {"bufferView": pos_view, "componentType": 5126, "count": len(positions) // 3, "type": "VEC3",
             "min": [-WIDTH / 2, -HEIGHT / 2, -THICKNESS / 2],
             "max": [WIDTH * 1.5, HEIGHT / 2, THICKNESS / 2]},
            {"bufferView": nor_view, "componentType": 5126, "count": len(normals) // 3, "type": "VEC3"},
            {"bufferView": uv_view, "componentType": 5126, "count": len(uvs) // 2, "type": "VEC2"},
            {"bufferView": idx_view, "componentType": 5123, "count": len(indices), "type": "SCALAR"},
            {"bufferView": time_view, "componentType": 5126, "count": len(times), "type": "SCALAR",
             "min": [times[0]], "max": [times[-1]]},
            {"bufferView": rot_view, "componentType": 5126, "count": len(times), "type": "VEC4"},
        ],
        "animations": [{
            "name": "door-open",
            "samplers": [{"input": 4, "output": 5, "interpolation": "LINEAR"}],
            "channels": [{"sampler": 0, "target": {"node": 0, "path": "rotation"}}],
        }],
        "buffers": [{"byteLength": len(blob)}],
        "bufferViews": views,
    }

    document = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
    while len(document) % 4:
        document += b" "
    while len(blob) % 4:
        blob.append(0)
    total = 12 + 8 + len(document) + 8 + len(blob)
    with open(out_path, "wb") as handle:
        handle.write(struct.pack("<4sII", b"glTF", 2, total))
        handle.write(struct.pack("<I4s", len(document), b"JSON"))
        handle.write(document)
        handle.write(struct.pack("<I4s", len(blob), b"BIN\x00"))
        handle.write(blob)
    print("wrote %s: %d bytes, %d vertices, %d animation keys" % (
        out_path, total, len(positions) // 3, len(times)))


if __name__ == "__main__":
    main()
