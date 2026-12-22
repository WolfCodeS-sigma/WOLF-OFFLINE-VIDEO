#!/usr/bin/env python3
"""Separates the walk's own motion from the shot's camera and root motion.

A moving camera and a figure sliding across the mark look like a walk in a video, and a clip
existing in the file proves nothing about the legs. This reads the GLB's own animation and
reports what the skeleton actually does: how far each foot travels relative to the hips, how
much each foot lifts, and how much of the movement is the hips carrying the body.

Usage:
    python3 scripts/measure-walk-motion.py <character.glb> [--json]
"""

import json
import struct
import sys

import numpy as np

CT = {5126: ('f', 4), 5123: ('H', 2), 5121: ('B', 1), 5125: ('I', 4)}
NC = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


def load_glb(path):
    data = open(path, 'rb').read()
    length = struct.unpack('<I', data[12:16])[0]
    return json.loads(data[20:20 + length]), data, 20 + length + 8


def accessor(gltf, data, base, index):
    acc = gltf['accessors'][index]
    view = gltf['bufferViews'][acc['bufferView']]
    fmt, size = CT[acc['componentType']]
    count = NC[acc['type']]
    stride = view.get('byteStride') or size * count
    start = base + view.get('byteOffset', 0) + acc.get('byteOffset', 0)
    if stride == size * count:
        return np.frombuffer(data, dtype=np.dtype('<' + fmt), count=acc['count'] * count,
                             offset=start).reshape(-1, count)
    rows = [np.frombuffer(data, dtype=np.dtype('<' + fmt), count=count, offset=start + k * stride)
            for k in range(acc['count'])]
    return np.array(rows)


def trs(translation, rotation, scale):
    x, y, z, w = rotation
    rot = np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])
    matrix = np.eye(4)
    matrix[:3, :3] = rot * np.array(scale)
    matrix[:3, 3] = translation
    return matrix


def joint_positions(gltf, data, base, seconds, names):
    nodes = gltf['nodes']
    local = []
    for node in nodes:
        local.append(np.array(node['matrix']).reshape(4, 4).T if 'matrix' in node else
                     trs(node.get('translation', [0, 0, 0]), node.get('rotation', [0, 0, 0, 1]),
                         node.get('scale', [1, 1, 1])))
    parent = {}
    for index, node in enumerate(nodes):
        for child in node.get('children', []):
            parent[child] = index
    sampled = {}
    # Only the first clip: the asset now carries the walk and the standing pose the shot blends
    # into, and sampling both would let the constant stand clip win and report a still figure.
    animations = gltf.get('animations', [])
    for animation in animations[:1]:
        for channel in animation['channels']:
            sampler = animation['samplers'][channel['sampler']]
            times = accessor(gltf, data, base, sampler['input'])[:, 0]
            values = accessor(gltf, data, base, sampler['output'])
            index = int(np.argmin(np.abs(times - seconds)))
            sampled.setdefault(channel['target']['node'], {})[channel['target']['path']] = values[index]
    for node_index, channels in sampled.items():
        node = nodes[node_index]
        local[node_index] = trs(
            np.array(channels.get('translation', node.get('translation', [0, 0, 0])), dtype=float),
            np.array(channels.get('rotation', node.get('rotation', [0, 0, 0, 1])), dtype=float),
            np.array(channels.get('scale', node.get('scale', [1, 1, 1])), dtype=float))
    memo = {}

    def world(index):
        if index in memo:
            return memo[index]
        matrix = local[index] if index not in parent else world(parent[index]) @ local[index]
        memo[index] = matrix
        return matrix

    out = {}
    for index, node in enumerate(nodes):
        name = node.get('name', '')
        if name in names:
            out[name] = world(index)[:3, 3]
    return out


def main():
    path = sys.argv[1]
    gltf, data, base = load_glb(path)
    names = {'mixamorig:Hips', 'mixamorig:LeftFoot', 'mixamorig:RightFoot',
             'mixamorig:LeftToeBase', 'mixamorig:RightToeBase'}
    if not gltf.get('animations'):
        print('the file carries no animation')
        return 1
    sampler = gltf['animations'][0]['samplers'][0]
    times = accessor(gltf, data, base, sampler['input'])[:, 0]
    duration = float(times.max())
    steps = 48
    samples = []
    for step in range(steps):
        seconds = duration * step / (steps - 1)
        samples.append(joint_positions(gltf, data, base, seconds, names))
    hips = np.array([s['mixamorig:Hips'] for s in samples])
    left = np.array([s['mixamorig:LeftFoot'] for s in samples])
    right = np.array([s['mixamorig:RightFoot'] for s in samples])
    left_rel = left - hips
    right_rel = right - hips
    print('clip %.4f s, %d samples' % (duration, steps))
    print('hips travel        x %.3f..%.3f  y %.3f..%.3f  z %.3f..%.3f'
          % (hips[:, 0].min(), hips[:, 0].max(), hips[:, 1].min(), hips[:, 1].max(),
             hips[:, 2].min(), hips[:, 2].max()))
    for label, foot, rel in (('left', left, left_rel), ('right', right, right_rel)):
        print('%s foot  world     x %.3f..%.3f  y %.3f..%.3f  (lift %.3f)'
              % (label, foot[:, 0].min(), foot[:, 0].max(), foot[:, 1].min(), foot[:, 1].max(),
                 foot[:, 1].max() - foot[:, 1].min()))
        print('%s foot  vs hips   x %.3f..%.3f  z %.3f..%.3f  (stride %.3f m)'
              % (label, rel[:, 0].min(), rel[:, 0].max(), rel[:, 2].min(), rel[:, 2].max(),
                 rel[:, 2].max() - rel[:, 2].min()))
    separation = np.linalg.norm(left - right, axis=1)
    print('feet separation %.3f..%.3f m (range %.3f)' % (separation.min(), separation.max(),
                                                         separation.max() - separation.min()))
    print('hips horizontal travel %.3f m, vertical bob %.3f m'
          % (np.linalg.norm(hips[:, [0, 2]].max(axis=0) - hips[:, [0, 2]].min(axis=0)),
             hips[:, 1].max() - hips[:, 1].min()))
    if '--json' in sys.argv:
        print(json.dumps({'duration': duration,
                          'stride_left': float(left_rel[:, 2].max() - left_rel[:, 2].min()),
                          'stride_right': float(right_rel[:, 2].max() - right_rel[:, 2].min()),
                          'lift_left': float(left[:, 1].max() - left[:, 1].min()),
                          'lift_right': float(right[:, 1].max() - right[:, 1].min())}))
    return 0


if __name__ == '__main__':
    sys.exit(main())
