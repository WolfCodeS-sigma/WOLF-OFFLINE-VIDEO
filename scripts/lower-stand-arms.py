#!/usr/bin/env python3
"""Lowers the standing pose's arms so they hang at the sides instead of out in an A.

Why this exists (measured, 20/12/2026):

* `WolfStand` is not a Mixamo clip - `bake-character-motion.py` holds the walk's own
  double-support frame for a second, and in that frame the arms are still in the rig's A
  pose: the hands sit at y = 0.991, x = +-0.459, out to the sides. The library has no stand
  clip to use instead (the only humanoid clip in the repository is `WolfWalk`).
* In the shot the far hand therefore sticks out past the body, and because the far arm sits
  in the torso's shadow while the hand is lit by the key, the hand reads as a pale shard
  floating beside the near arm (run 32: dropping the skin primitive removed it, dropping the
  hair did not; the 63 vertices under it all belong to the 1817-vertex left-hand island).

What it does: rotates the two upper-arm bones of `WolfStand` only, by the shortest arc that
takes each hand from where the held frame puts it to a hanging direction. The rotation is
expressed in each bone's own frame (r = W^-1 * R * W), so the shoulder, the elbow's own
bend, the mesh, the weights, the rig and the walk clip are all untouched.

Idempotent: it measures the hands first and does nothing if they already hang below 0.95.

    python3 scripts/lower-stand-arms.py app/src/main/assets/character/wolf-character-walk.glb
"""

import sys
from collections import defaultdict

import numpy as np

sys.path.insert(0, __file__.rsplit('/', 1)[0])
from glb_skin import accessor, load_glb, node_world_matrices, skin_matrices  # noqa: E402

CLIP = 'WolfStand'
ARMS = (('mixamorig:LeftArm', np.array([0.20, -1.0, 0.15])),
        ('mixamorig:RightArm', np.array([-0.20, -1.0, 0.15])))
HAND_VERTS = 1817
HANGING_BELOW = 0.95


def quat_mul(a, b):
    x1, y1, z1, w1 = a
    x2, y2, z2, w2 = b
    return np.array([w1 * x2 + x1 * w2 + y1 * z2 - z1 * y2,
                     w1 * y2 - x1 * z2 + y1 * w2 + z1 * x2,
                     w1 * z2 + x1 * y2 - y1 * x2 + z1 * w2,
                     w1 * w2 - x1 * x2 - y1 * y2 - z1 * z2])


def quat_conj(q):
    return np.array([-q[0], -q[1], -q[2], q[3]])


def quat_norm(q):
    return q / np.linalg.norm(q)


def quat_from_two(a, b):
    """Shortest-arc rotation taking direction a onto direction b."""
    a = a / np.linalg.norm(a)
    b = b / np.linalg.norm(b)
    d = float(np.dot(a, b))
    if d < -0.999999:
        axis = np.cross(a, [1.0, 0.0, 0.0])
        if np.linalg.norm(axis) < 1e-6:
            axis = np.cross(a, [0.0, 1.0, 0.0])
        axis = axis / np.linalg.norm(axis)
        return np.array([axis[0], axis[1], axis[2], 0.0])
    c = np.cross(a, b)
    return quat_norm(np.array([c[0], c[1], c[2], 1.0 + d]))


def quat_from_matrix(m):
    t = float(np.trace(m))
    if t > 0:
        s = np.sqrt(t + 1.0) * 2
        return quat_norm(np.array([(m[2, 1] - m[1, 2]) / s, (m[0, 2] - m[2, 0]) / s,
                                   (m[1, 0] - m[0, 1]) / s, 0.25 * s]))
    i = int(np.argmax(np.diag(m)))
    if i == 0:
        s = np.sqrt(1.0 + m[0, 0] - m[1, 1] - m[2, 2]) * 2
        return quat_norm(np.array([0.25 * s, (m[0, 1] + m[1, 0]) / s,
                                   (m[0, 2] + m[2, 0]) / s, (m[2, 1] - m[1, 2]) / s]))
    if i == 1:
        s = np.sqrt(1.0 + m[1, 1] - m[0, 0] - m[2, 2]) * 2
        return quat_norm(np.array([(m[0, 1] + m[1, 0]) / s, 0.25 * s,
                                   (m[1, 2] + m[2, 1]) / s, (m[0, 2] - m[2, 0]) / s]))
    s = np.sqrt(1.0 + m[2, 2] - m[0, 0] - m[1, 1]) * 2
    return quat_norm(np.array([(m[0, 2] + m[2, 0]) / s, (m[1, 2] + m[2, 1]) / s,
                               0.25 * s, (m[1, 0] - m[0, 1]) / s]))


def hand_islands(gltf, data, base):
    """The two 1817-vertex hand islands, left and right, from the skin primitive."""
    primitive = gltf['meshes'][0]['primitives'][0]
    position = accessor(gltf, data, base, primitive['attributes']['POSITION']).astype(float)
    triangles = accessor(gltf, data, base, primitive['indices']).reshape(-1, 3).astype(np.int64)
    parent = list(range(len(position)))

    def find(a):
        while parent[a] != a:
            parent[a] = parent[parent[a]]
            a = parent[a]
        return a

    for triangle in triangles:
        for i, j in ((0, 1), (1, 2)):
            ra, rb = find(int(triangle[i])), find(int(triangle[j]))
            if ra != rb:
                parent[rb] = ra
    groups = defaultdict(list)
    for index in range(len(position)):
        groups[find(index)].append(index)
    left = right = None
    for members in groups.values():
        if len(members) != HAND_VERTS:
            continue
        indices = np.array(members)
        if position[indices].mean(axis=0)[0] > 0:
            left = indices
        else:
            right = indices
    return left, right


def skinned(gltf, data, base, animation):
    matrices = skin_matrices(gltf, data, base, 0.0, animation=animation)
    primitive = gltf['meshes'][0]['primitives'][0]
    position = accessor(gltf, data, base, primitive['attributes']['POSITION'])
    weights = accessor(gltf, data, base, primitive['attributes']['WEIGHTS_0']).astype(float)
    joints = accessor(gltf, data, base, primitive['attributes']['JOINTS_0']).astype(int)
    homogeneous = np.hstack([position, np.ones((len(position), 1))])
    out = np.zeros((len(position), 4))
    for k in range(4):
        out += weights[:, k:k + 1] * np.einsum('nij,nj->ni', matrices[joints[:, k]], homogeneous)
    return out[:, :3]


def main():
    path = sys.argv[1]
    gltf, data, base = load_glb(path)
    names = {index: node.get('name') for index, node in enumerate(gltf['nodes'])}
    ids = {name: index for index, name in names.items()}
    animation_index = next(i for i, a in enumerate(gltf['animations']) if a.get('name') == CLIP)
    left, right = hand_islands(gltf, data, base)
    before = skinned(gltf, data, base, animation_index)
    print('before: left hand %s  right hand %s'
          % (np.round(before[left].mean(axis=0), 3), np.round(before[right].mean(axis=0), 3)))
    if before[left].mean(axis=0)[1] < HANGING_BELOW and before[right].mean(axis=0)[1] < HANGING_BELOW:
        print('the arms already hang; nothing to do')
        return
    world = node_world_matrices(gltf, data, base, 0.0, animation_index)
    animation = gltf['animations'][animation_index]
    payload = bytearray(data)
    for bone, direction in ARMS:
        hand = left if direction[0] > 0 else right
        matrix = world(ids[bone])
        shoulder = matrix[:3, 3]
        hand_now = before[hand].mean(axis=0)
        rotation_world = quat_from_two(hand_now - shoulder, direction)
        rotation_local = quat_norm(quat_mul(
            quat_mul(quat_conj(quat_from_matrix(matrix[:3, :3])), rotation_world),
            quat_from_matrix(matrix[:3, :3])))
        applied = 0
        for channel in animation['channels']:
            if names[channel['target']['node']] != bone or channel['target']['path'] != 'rotation':
                continue
            sampler = animation['samplers'][channel['sampler']]
            accessor_index = sampler['output']
            entry = gltf['accessors'][accessor_index]
            view = gltf['bufferViews'][entry['bufferView']]
            offset = base + view.get('byteOffset', 0) + entry.get('byteOffset', 0)
            count = entry['count'] * 4
            values = np.frombuffer(bytes(payload), dtype='<f4', count=count,
                                   offset=offset).astype(np.float64).copy().reshape(-1, 4)
            for key in range(len(values)):
                values[key] = quat_mul(quat_norm(values[key]), rotation_local)
            packed = values.astype(np.float32).tobytes()
            payload[offset:offset + len(packed)] = packed
            applied += len(values)
        print('%s: shoulder %s, hand %s -> direction %s, %d rotation keys rewritten'
              % (bone, np.round(shoulder, 3), np.round(hand_now, 3), direction, applied))
    open(path, 'wb').write(bytes(payload))
    gltf2, data2, base2 = load_glb(path)
    after = skinned(gltf2, data2, base2, animation_index)
    print('after:  left hand %s  right hand %s'
          % (np.round(after[left].mean(axis=0), 3), np.round(after[right].mean(axis=0), 3)))


if __name__ == '__main__':
    main()
