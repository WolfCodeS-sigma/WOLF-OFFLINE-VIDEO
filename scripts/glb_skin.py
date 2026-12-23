#!/usr/bin/env python3
"""Shared glTF reading, skinning and projection maths for the character tools.

Two scripts have to agree exactly on what a vertex's world position is: the bake that plants
the character's feet, and the gate that measures the rendered shot. If each carried its own
copy of the skinning maths, a disagreement between them would look like a rendering fault.
This module is the single copy.

Usage:
    from glb_skin import load_glb, accessor, skinned_positions, world_points, project
"""

import json
import struct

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


def node_world_matrices(gltf, data, base, seconds, animation=0):
    """Every node's world transform at [seconds], with [animation] sampled at that time.

    Only the named animation is sampled. A file can carry more than one clip - the walk and the
    standing pose the shot blends into - and sampling all of them would let the last one win,
    which silently measured the stand pose as if it were the walk.
    """
    nodes = gltf['nodes']
    local = []
    for node in nodes:
        if 'matrix' in node:
            local.append(np.array(node['matrix']).reshape(4, 4).T)
        else:
            local.append(trs(node.get('translation', [0, 0, 0]),
                             node.get('rotation', [0, 0, 0, 1]),
                             node.get('scale', [1, 1, 1])))
    parent = {}
    for index, node in enumerate(nodes):
        for child in node.get('children', []):
            parent[child] = index
    # Every channel for a node is collected before its matrix is composed: a node with both a
    # translation and a rotation channel keeps both, and the rig's grounding translation
    # (about a metre) is never dropped.
    sampled = {}
    animations = gltf.get('animations', [])
    chosen = [animations[animation]] if 0 <= animation < len(animations) else []
    for clip in chosen:
        for channel in clip['channels']:
            sampler = clip['samplers'][channel['sampler']]
            times = accessor(gltf, data, base, sampler['input'])[:, 0]
            values = accessor(gltf, data, base, sampler['output'])
            index = int(np.argmin(np.abs(times - seconds)))
            sampled.setdefault(channel['target']['node'], {})[channel['target']['path']] = values[index]
    for node_index, channels in sampled.items():
        node = nodes[node_index]
        translation = channels.get('translation', node.get('translation', [0, 0, 0]))
        rotation = channels.get('rotation', node.get('rotation', [0, 0, 0, 1]))
        scale = channels.get('scale', node.get('scale', [1, 1, 1]))
        local[node_index] = trs(np.array(translation, dtype=float),
                                np.array(rotation, dtype=float),
                                np.array(scale, dtype=float))
    memo = {}

    def world(index):
        if index in memo:
            return memo[index]
        matrix = local[index] if index not in parent else world(parent[index]) @ local[index]
        memo[index] = matrix
        return matrix

    return world


def skin_matrices(gltf, data, base, seconds, animation=0):
    """The joint matrices at [seconds]: world(joint) x inverseBind(joint)."""
    world = node_world_matrices(gltf, data, base, seconds, animation)
    skin = gltf['skins'][0]
    joints = skin['joints']
    inverse_bind = accessor(gltf, data, base, skin['inverseBindMatrices']).reshape(-1, 4, 4)
    inverse_bind = inverse_bind.transpose(0, 2, 1)
    return np.array([world(joints[k]) @ inverse_bind[k] for k in range(len(joints))])


def bind_pose(gltf, data, base, seconds, animation=0):
    """Inverse bind matrices that make [seconds]' own pose the bind pose of the skin."""
    world = node_world_matrices(gltf, data, base, seconds, animation)
    return np.array([np.linalg.inv(world(joint)) for joint in gltf['skins'][0]['joints']])


def skinned_positions(gltf, data, base, seconds, animation=0):
    """Every mesh vertex, skinned at [seconds], in the asset's own space."""
    matrices = skin_matrices(gltf, data, base, seconds, animation)
    points = []
    for mesh in gltf['meshes']:
        for primitive in mesh['primitives']:
            # A mesh with no joints and no weights is not part of the figure - a prop or a
            # helper left in the export - and it has no skinned position to project. Skipping
            # it is the difference between measuring the character and crashing on a prop
            # (the MPFB helper cube did exactly that in run 51301459604).
            attributes = primitive['attributes']
            if 'WEIGHTS_0' not in attributes or 'JOINTS_0' not in attributes:
                continue
            position = accessor(gltf, data, base, attributes['POSITION'])
            weights = accessor(gltf, data, base, attributes['WEIGHTS_0']).astype(float)
            indices = accessor(gltf, data, base, attributes['JOINTS_0']).astype(int)
            homogeneous = np.hstack([position, np.ones((len(position), 1))])
            out = np.zeros((len(position), 4))
            for k in range(4):
                out += weights[:, k:k + 1] * np.einsum('nij,nj->ni', matrices[indices[:, k]], homogeneous)
            points.append(out[:, :3])
    return np.vstack(points)


def world_points(points, root):
    """The character's vertices in the shot's world coordinates."""
    return (root @ np.hstack([points, np.ones((len(points), 1))]).T).T[:, :3]


def project(points, view, projection, root):
    """Frame fractions [top, bottom, left, right] for every vertex."""
    world = (root @ np.hstack([points, np.ones((len(points), 1))]).T).T
    clip = (projection @ view @ world.T).T
    w = clip[:, 3]
    keep = w > 1e-6
    ndc = clip[keep, :3] / w[keep, None]
    screen_x = (ndc[:, 0] + 1.0) / 2.0
    screen_y = (1.0 - ndc[:, 1]) / 2.0
    return np.array([screen_y.min(), screen_y.max(), screen_x.min(), screen_x.max()])


def clip_duration(gltf, data, base, animation=0):
    if not gltf.get('animations') or animation >= len(gltf['animations']):
        return 0.0
    longest = 0.0
    for clip in [gltf['animations'][animation]]:
        for sampler in clip['samplers']:
            times = accessor(gltf, data, base, sampler['input'])[:, 0]
            longest = max(longest, float(times.max()))
    return longest
