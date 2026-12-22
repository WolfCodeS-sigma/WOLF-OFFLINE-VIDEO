#!/usr/bin/env python3
"""Makes the character's hands rigid, so the fingers cannot tear the hand apart.

The rendered frames show the narrator's hand at his hip as a flat pale plate with black
wedges behind it: the hand's vertices are weighted across the finger bones, and the walk
clip's finger pose pulls neighbouring vertices in different directions, which folds a
low-poly hand into spikes. A hand that never articulates cannot do that.

Every vertex whose dominant joint is a finger bone is given its own hand bone at weight 1.0:
LeftHandIndex1..LeftHandThumb3 (16-30) go to LeftHand (15), RightHandIndex1..RightHandThumb3
(37-51) go to RightHand (36). The wrist, the forearm and everything above them are untouched,
so the hand still travels with the arm - it simply stops deforming.

The edit is in place: same accessor counts, same byte lengths, same file size.

Usage:
    python3 scripts/rigid-hands.py app/src/main/assets/character/wolf-character-walk.glb ...
"""

import json
import struct
import sys

import numpy as np

BODY = 'wolf_skin'

LEFT_HAND = 15
RIGHT_HAND = 36
LEFT_FINGERS = range(16, 31)
RIGHT_FINGERS = range(37, 52)


def load(path):
    with open(path, 'rb') as handle:
        data = handle.read()
    json_length = struct.unpack('<I', data[12:16])[0]
    doc = json.loads(data[20:20 + json_length].decode('utf-8'))
    bin_start = 20 + json_length + 8
    return data, doc, bin_start


def accessor_view(doc, bin_start, index):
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
        out[row] = struct.unpack_from('<' + code * components, data, offset + row * stride)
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
    primitive = primitives.get(BODY)
    if primitive is None:
        print('%s: no %s primitive, nothing to do' % (path, BODY))
        return 0
    attributes = primitive['attributes']
    joints = read_accessor(data, doc, bin_start, attributes['JOINTS_0']).astype(np.int64)
    weights = read_accessor(data, doc, bin_start, attributes['WEIGHTS_0'])
    new_joints = joints.copy()
    new_weights = weights.copy()
    left = right = 0
    for vertex in range(len(joints)):
        dominant = int(np.argmax(weights[vertex]))
        joint = int(joints[vertex][dominant])
        hand = None
        if joint in LEFT_FINGERS:
            hand = LEFT_HAND
            left += 1
        elif joint in RIGHT_FINGERS:
            hand = RIGHT_HAND
            right += 1
        if hand is None:
            continue
        new_joints[vertex] = [hand, 0, 0, 0]
        new_weights[vertex] = [1.0, 0.0, 0.0, 0.0]
    if left + right == 0:
        print('%s: no finger-dominant vertices, nothing to do' % path)
        return 0
    packed = write_accessor(data, doc, bin_start, attributes['JOINTS_0'], new_joints)
    packed = write_accessor(packed, doc, bin_start, attributes['WEIGHTS_0'], new_weights)
    with open(path, 'wb') as handle:
        handle.write(packed)
    print('%s: %d vertices moved to the left hand, %d to the right hand (%d total)'
          % (path, left, right, left + right))
    return left + right


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    total = 0
    for path in argv[1:]:
        total += fix(path)
    return 0 if total else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv))
