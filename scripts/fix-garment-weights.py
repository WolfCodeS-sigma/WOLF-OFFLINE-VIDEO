#!/usr/bin/env python3
"""Gives the character's clothes the body's skin weights.

The rendered frames show the narrator's forearm coming out through his coat: the coat's vertices
are skinned to a different set of joints than the arm underneath them, so the arm swings through
the garment instead of carrying it. The mesh cannot be re-rigged without Blender, but the weights
can be transferred: every coat vertex takes the joint indices and weights of the nearest body
vertex, so the two surfaces deform together and nothing passes through anything.

The edit is in place - same accessor counts, same byte lengths, same file size - and it is written
to whichever accessor format each primitive already uses.

Usage:
    python3 scripts/fix-garment-weights.py app/src/main/assets/character/wolf-character-walk.glb
"""

import json
import struct
import sys

import numpy as np

GARMENTS = ('wolf_garment', 'wolf_garment.001')
BODY = 'wolf_skin'


def load(path):
    with open(path, 'rb') as handle:
        data = handle.read()
    json_length = struct.unpack('<I', data[12:16])[0]
    doc = json.loads(data[20:20 + json_length].decode('utf-8'))
    bin_start = 20 + json_length + 8
    return data, doc, bin_start


def accessor_view(doc, bin_start, index):
    """(offset, count, components, component type, stride) of one accessor."""
    accessor = doc['accessors'][index]
    view = doc['bufferViews'][accessor['bufferView']]
    components = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4}[accessor['type']]
    formats = {5126: ('f', 4), 5123: ('H', 2), 5121: ('B', 1), 5125: ('I', 4)}
    code, size = formats[accessor['componentType']]
    offset = bin_start + view.get('byteOffset', 0) + accessor.get('byteOffset', 0)
    stride = view.get('byteStride') or size * components
    return offset, accessor['count'], components, code, size, stride


def read_accessor(data, doc, bin_start, index):
    offset, count, components, code, size, stride = accessor_view(doc, bin_start, index)
    out = np.zeros((count, components), dtype=np.float64)
    for row in range(count):
        values = struct.unpack_from('<' + code * components, data, offset + row * stride)
        out[row] = values
    return out


def write_accessor(data, doc, bin_start, index, values):
    offset, count, components, code, size, stride = accessor_view(doc, bin_start, index)
    packed = bytearray(data)
    for row in range(count):
        row_values = values[row]
        if code in ('B', 'H', 'I'):
            row_values = [int(round(float(v))) for v in row_values]
        struct.pack_into('<' + code * components, packed, offset + row * stride, *row_values)
    return bytes(packed)


def fix(path):
    data, doc, bin_start = load(path)
    materials = [m.get('name') for m in doc.get('materials', [])]
    primitives = {materials[p.get('material')]: p for p in doc['meshes'][0]['primitives']}
    if BODY not in primitives:
        print('%s: no %s primitive, nothing to do' % (path, BODY))
        return 0
    body = primitives[BODY]
    body_positions = read_accessor(data, doc, bin_start, body['attributes']['POSITION'])
    body_joints = read_accessor(data, doc, bin_start, body['attributes']['JOINTS_0'])
    body_weights = read_accessor(data, doc, bin_start, body['attributes']['WEIGHTS_0'])

    changed = 0
    for name in GARMENTS:
        primitive = primitives.get(name)
        if primitive is None:
            continue
        attributes = primitive['attributes']
        positions = read_accessor(data, doc, bin_start, attributes['POSITION'])
        joints = read_accessor(data, doc, bin_start, attributes['JOINTS_0'])
        weights = read_accessor(data, doc, bin_start, attributes['WEIGHTS_0'])
        new_joints = joints.copy()
        new_weights = weights.copy()
        moved = 0
        for row in range(positions.shape[0]):
            distance = ((body_positions - positions[row]) ** 2).sum(axis=1)
            nearest = int(distance.argmin())
            if not np.allclose(new_joints[row], body_joints[nearest]) or \
                    not np.allclose(new_weights[row], body_weights[nearest], atol=1e-3):
                moved += 1
            new_joints[row] = body_joints[nearest]
            new_weights[row] = body_weights[nearest]
        data = write_accessor(data, doc, bin_start, attributes['JOINTS_0'], new_joints)
        data = write_accessor(data, doc, bin_start, attributes['WEIGHTS_0'], new_weights)
        print('%s: %s - %d of %d vertices took the body weights (%.1f%%)'
              % (path, name, moved, positions.shape[0], 100.0 * moved / positions.shape[0]))
        changed += moved

    if changed:
        with open(path, 'wb') as handle:
            handle.write(data)
        print('%s: written, %d bytes' % (path, len(data)))
    return changed


if __name__ == '__main__':
    total = 0
    for target in sys.argv[1:]:
        total += fix(target)
    sys.exit(0 if total else 1)
