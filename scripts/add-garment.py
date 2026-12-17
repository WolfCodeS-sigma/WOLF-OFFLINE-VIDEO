#!/usr/bin/env python3
"""Give the character a garment, as real skinned geometry in its own GLB.

The character GLB in this repository has three meshes and none of them is clothing: the
body, the eyebrows and the face. The export it came from described "body + suit + hair +
boots", but the version that is committed here is the reduced one, so the figure renders
nude - which is not a shot that belongs in the film (Mostafa, 16/12: he asked for the
character to be dressed before anything else).

A new garment is not invented from scratch here. It is cut from the body itself: the
vertices of the body mesh inside a vertical band are copied, pushed out along their own
normals by a few millimetres, and re-emitted as a second primitive of the same mesh with
its own dark fabric material. They keep the body's JOINTS_0 and WEIGHTS_0 untouched, so
the garment is skinned to the same 52 bones and moves exactly with the body - a tight
suit rather than a loose garment, but real geometry that deforms correctly, which is what
"dressed" has to mean before anything can be added on top of it.

Run from the repository root:

  python3 scripts/add-garment.py

It rewrites app/src/main/assets/character/wolf-character-walk.glb in place and prints the
vertex and triangle count of what it added. It is idempotent: if the garment primitive is
already there it does nothing.
"""

import json
import struct
import sys

import numpy as np

GLB_PATH = "app/src/main/assets/character/wolf-character-walk.glb"
BODY_MESH_NAME = "base"
GARMENT_NAME = "Garment"
GARMENT_MATERIAL = "wolf_garment"

# The garment's colour, linear, by code (R-4.14: the colour of the clothing is a code value,
# and the map fixes no number for it, so the number is an execution decision - Mostafa via
# main, 17/12, 2:14 AM).
#
# It was 0.030/0.028/0.026, which is black cloth: under the key the dressed body returned
# almost nothing, and P-27's presence check measured body=0.0072 against a 0.015 floor on the
# first frame, where the figure is furthest from the camera. The map's own rule is that the
# character is visible in every frame of the shot (P-27), so the cloth has to return light.
# 0.115 is a dark charcoal that still reads as clothing in a horror frame and puts the body
# well above the floor; it is graded here, in the asset, never overridden at runtime (RM-6).
#
# 0.115 was the value that proved the dressed body returns light (probe 48-50), and in the
# rendered frames it read lighter than a horror frame wants - a light grey figure. The gate
# no longer depends on brightness (P-27 measures a figure-shaped region, not an area above an
# absolute level), so the cloth can be the dark charcoal the direction asks for: "dark and
# readable in shadow, not light and not shiny" (Mostafa, 17/12, 2:18 AM).
GARMENT_BASE_COLOR = [0.075, 0.070, 0.064, 1.0]

# The band the garment covers, in the mesh's own coordinates: the feet are at y = -1.11 and
# the top of the head at 0.56, so this is everything except the head and the feet.
BAND_MIN_Y = -0.80
BAND_MAX_Y = 0.45
# How far the garment stands off the skin, in metres.
OFFSET_METRES = 0.012

JSON_CHUNK = 0x4E4F534A
FLOAT = 5126
USHORT = 5123
UBYTE = 5121

COMPONENT_DTYPE = {FLOAT: np.float32, USHORT: np.uint16, UBYTE: np.uint8}
TYPE_COUNT = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}


def read_glb(path):
    with open(path, "rb") as handle:
        data = handle.read()
    magic, version, length = struct.unpack("<III", data[:12])
    if magic != 0x46546C67 or version != 2:
        raise SystemExit(f"{path} is not a glTF 2.0 binary")
    offset = 12
    chunks = []
    while offset < length:
        chunk_length, chunk_type = struct.unpack("<II", data[offset:offset + 8])
        offset += 8
        chunks.append((chunk_type, data[offset:offset + chunk_length]))
        offset += chunk_length
    document = json.loads(chunks[0][1].decode("utf-8").rstrip("\x00 "))
    binary = next(data for kind, data in chunks[1:] if kind == 0x004E4942)
    return document, binary


def accessor_array(document, binary, index):
    accessor = document["accessors"][index]
    view = document["bufferViews"][accessor["bufferView"]]
    count = TYPE_COUNT[accessor["type"]]
    dtype = COMPONENT_DTYPE[accessor["componentType"]]
    element = count * np.dtype(dtype).itemsize
    start = view.get("byteOffset", 0) + accessor.get("byteOffset", 0)
    stride = view.get("byteStride") or element
    rows = np.zeros((accessor["count"], count), dtype=dtype)
    for row in range(accessor["count"]):
        at = start + row * stride
        rows[row] = np.frombuffer(binary[at:at + element], dtype=dtype)
    return rows


class Appender:
    """Appends binary data to the GLB's buffer and registers the views that describe it."""

    def __init__(self, document, binary):
        self.document = document
        self.binary = bytearray(binary)

    def view(self, payload, target=None):
        while len(self.binary) % 4:
            self.binary.append(0)
        offset = len(self.binary)
        self.binary.extend(payload)
        view = {"buffer": 0, "byteOffset": offset, "byteLength": len(payload)}
        if target is not None:
            view["target"] = target
        self.document["bufferViews"].append(view)
        return len(self.document["bufferViews"]) - 1

    def accessor(self, rows, component_type, kind, target=None):
        payload = np.ascontiguousarray(rows).tobytes()
        view = self.view(payload, target)
        self.document["accessors"].append(
            {
                "bufferView": view,
                "componentType": component_type,
                "count": int(rows.shape[0]),
                "type": kind,
            }
        )
        return len(self.document["accessors"]) - 1


def set_garment_color(document):
    """Writes the approved colour onto the garment material, in place."""
    for material in document.get("materials", []):
        if material.get("name") != GARMENT_MATERIAL:
            continue
        pbr = material.setdefault("pbrMetallicRoughness", {})
        pbr["baseColorFactor"] = list(GARMENT_BASE_COLOR)
        pbr["roughnessFactor"] = 0.92
        pbr["metallicFactor"] = 0.0


def write_glb(document, binary_payload):
    """Writes [document] and its binary chunk back to GLB_PATH."""
    document["buffers"][0]["byteLength"] = len(binary_payload)
    json_payload = json.dumps(document, separators=(",", ":")).encode("utf-8")
    json_payload += b" " * ((4 - len(json_payload) % 4) % 4)
    bin_payload = bytes(binary_payload)
    bin_payload += b"\x00" * ((4 - len(bin_payload) % 4) % 4)
    body_bytes = struct.pack("<II", len(json_payload), JSON_CHUNK) + json_payload
    body_bytes += struct.pack("<II", len(bin_payload), 0x004E4942) + bin_payload
    with open(GLB_PATH, "wb") as handle:
        handle.write(struct.pack("<III", 0x46546C67, 2, 12 + len(body_bytes)) + body_bytes)


def main():
    document, binary = read_glb(GLB_PATH)
    meshes = document["meshes"]
    body = next((m for m in meshes if m.get("name") == BODY_MESH_NAME), None)
    if body is None:
        raise SystemExit(f"no mesh named {BODY_MESH_NAME} in {GLB_PATH}")
    if any(primitive.get("material") is not None and
           document["materials"][primitive["material"]].get("name") == GARMENT_MATERIAL
           for primitive in body["primitives"]):
        # The geometry is there; the material colour is set anyway, so re-running this after
        # a colour decision lands the new value in the GLB instead of silently doing nothing.
        set_garment_color(document)
        write_glb(document, binary)
        print("the garment is already in the GLB; material colour set to "
              f"{GARMENT_BASE_COLOR[:3]}")
        return

    primitive = body["primitives"][0]
    attributes = primitive["attributes"]
    positions = accessor_array(document, binary, attributes["POSITION"]).astype(np.float32)
    normals = accessor_array(document, binary, attributes["NORMAL"]).astype(np.float32)
    joints = accessor_array(document, binary, attributes["JOINTS_0"])
    weights = accessor_array(document, binary, attributes["WEIGHTS_0"]).astype(np.float32)
    texcoords = accessor_array(document, binary, attributes["TEXCOORD_0"]).astype(np.float32)
    indices = accessor_array(document, binary, primitive["indices"]).reshape(-1).astype(np.int64)

    inside = (positions[:, 1] >= BAND_MIN_Y) & (positions[:, 1] <= BAND_MAX_Y)
    if inside.sum() < 100:
        raise SystemExit("the garment band caught almost no vertices; check the coordinates")
    triangles = indices.reshape(-1, 3)
    keep = inside[triangles].all(axis=1)
    triangles = triangles[keep]
    used = np.unique(triangles)
    remap = {int(old): new for new, old in enumerate(used)}

    garment_positions = positions[used] + normals[used] * OFFSET_METRES
    garment_normals = normals[used]
    garment_joints = joints[used]
    garment_weights = weights[used]
    garment_texcoords = texcoords[used]
    garment_indices = np.array(
        [[remap[int(i)] for i in triangle] for triangle in triangles], dtype=np.uint16
    ).reshape(-1)

    appender = Appender(document, binary)
    new_attributes = {
        "POSITION": appender.accessor(garment_positions, FLOAT, "VEC3", 34962),
        "NORMAL": appender.accessor(garment_normals, FLOAT, "VEC3", 34962),
        "TEXCOORD_0": appender.accessor(garment_texcoords, FLOAT, "VEC2", 34962),
        "JOINTS_0": appender.accessor(garment_joints, UBYTE, "VEC4", 34962),
        "WEIGHTS_0": appender.accessor(garment_weights, FLOAT, "VEC4", 34962),
    }
    new_indices = appender.accessor(garment_indices, USHORT, "SCALAR", 34963)

    document["materials"].append(
        {
            "name": GARMENT_MATERIAL,
            "doubleSided": False,
            "pbrMetallicRoughness": {
                "baseColorFactor": list(GARMENT_BASE_COLOR),
                "metallicFactor": 0.0,
                "roughnessFactor": 0.92,
            },
        }
    )
    garment_material = len(document["materials"]) - 1
    body["primitives"].append(
        {
            "attributes": new_attributes,
            "indices": new_indices,
            "material": garment_material,
            "mode": 4,
        }
    )
    body["name"] = BODY_MESH_NAME
    document["meshes"][meshes.index(body)] = body

    write_glb(document, appender.binary)

    print(
        f"garment: {len(used)} vertices, {len(triangles)} triangles, "
        f"band {BAND_MIN_Y}..{BAND_MAX_Y}, offset {OFFSET_METRES} m"
    )
    print(f"rewrote {GLB_PATH}")


if __name__ == "__main__":
    sys.exit(main())
