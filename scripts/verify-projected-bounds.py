#!/usr/bin/env python3
"""Checks the shot's projected character box against the character's own vertices.

The acceptance check reads the character's box out of the shot manifest. That box comes from
Filament's axis-aligned bounding box of the skinned renderable, projected through the shot
camera. Mostafa's condition (17/12) is that the measurement be accurate on the real mesh, so
this script recomputes the same projection from the GLB's own vertices - the same skinning the
GPU does: joint matrices times inverse bind matrices, weighted per vertex - and reports the
difference frame by frame.

The direction that matters is whether the box ever *understates* the figure. A box that is
larger than the mesh cannot hide a figure leaving the frame; a box that is smaller could.

Usage:
    python3 scripts/verify-projected-bounds.py <shot.glb> <manifest.json> [--json]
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


def skinned_positions(gltf, data, base, seconds):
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
    # Every channel for a node has to be collected before the node's matrix is composed: a node
    # with both a translation and a rotation channel used to keep only whichever came last, and
    # the grounding translation the armature carries (about 1.14 m) was dropped that way.
    sampled = {}
    for animation in gltf.get('animations', []):
        for channel in animation['channels']:
            sampler = animation['samplers'][channel['sampler']]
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

    skin = gltf['skins'][0]
    joints = skin['joints']
    inverse_bind = accessor(gltf, data, base, skin['inverseBindMatrices']).reshape(-1, 4, 4)
    inverse_bind = inverse_bind.transpose(0, 2, 1)
    skin_matrices = np.array([world(joints[k]) @ inverse_bind[k] for k in range(len(joints))])
    points = []
    for mesh in gltf['meshes']:
        for primitive in mesh['primitives']:
            position = accessor(gltf, data, base, primitive['attributes']['POSITION'])
            weights = accessor(gltf, data, base, primitive['attributes']['WEIGHTS_0']).astype(float)
            indices = accessor(gltf, data, base, primitive['attributes']['JOINTS_0']).astype(int)
            homogeneous = np.hstack([position, np.ones((len(position), 1))])
            out = np.zeros((len(position), 4))
            for k in range(4):
                out += weights[:, k:k + 1] * np.einsum('nij,nj->ni', skin_matrices[indices[:, k]], homogeneous)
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


# The acceptance bounds in force (R-7.6 height, R-7.3 right third, feet inside the frame,
# width). They are the same numbers CharacterFrameBounds holds for the app; this script only
# measures on the character's own vertices instead of a bounding box or a brightness mask.
MIN_HEIGHT, MAX_HEIGHT = 0.40, 0.80
MIN_CENTRE_X, MAX_CENTRE_X = 0.50, 0.86
MIN_BOTTOM, MAX_BOTTOM = 0.72, 0.99
MAX_WIDTH = 0.50


def violations(bounds):
    """Every way a frame's [top, bottom, left, right] breaks the acceptance bounds."""
    top, bottom, left, right = bounds
    height = bottom - top
    centre = (left + right) / 2.0
    width = right - left
    reasons = []
    if not MIN_HEIGHT <= height <= MAX_HEIGHT:
        reasons.append('height %.3f not in %.2f..%.2f' % (height, MIN_HEIGHT, MAX_HEIGHT))
    if not MIN_CENTRE_X <= centre <= MAX_CENTRE_X:
        reasons.append('centreX %.3f not in %.2f..%.2f' % (centre, MIN_CENTRE_X, MAX_CENTRE_X))
    if not MIN_BOTTOM <= bottom <= MAX_BOTTOM:
        reasons.append('bottom %.3f not in %.2f..%.2f' % (bottom, MIN_BOTTOM, MAX_BOTTOM))
    if width >= MAX_WIDTH:
        reasons.append('width %.3f not below %.2f' % (width, MAX_WIDTH))
    if left < 0.0 or right > 1.0 or top < 0.0 or bottom > 1.0:
        reasons.append('bounds leave the frame (left %.3f right %.3f top %.3f bottom %.3f)'
                       % (left, right, top, bottom))
    return reasons


def main():
    glb_path, manifest_path = sys.argv[1], sys.argv[2]
    gltf, data, base = load_glb(glb_path)
    manifest = json.load(open(manifest_path, encoding='utf-8'))
    boxes = manifest.get('character_boxes') or []
    matrices = manifest.get('character_frame_matrices') or []
    fps = manifest.get('fps', 24)
    if not boxes or not matrices:
        print('manifest carries no character boxes or matrices')
        return 1
    duration = 0.0
    if gltf.get('animations'):
        sampler = gltf['animations'][0]['samplers'][0]
        times = accessor(gltf, data, base, sampler['input'])[:, 0]
        duration = float(times.max())
    print('frames: %d (boxes) %d (matrices), clip %.4f s, fps %d'
          % (len(boxes), len(matrices), duration, fps))
    heights = []
    worst = {'top': 0.0, 'bottom': 0.0, 'left': 0.0, 'right': 0.0}
    understates = 0
    rows = []
    count = min(len(boxes), len(matrices))
    for frame in range(count):
        seconds = (frame / fps) % duration if duration > 0 else 0.0
        points = skinned_positions(gltf, data, base, seconds)
        values = matrices[frame]
        view = np.array(values[0:16]).reshape(4, 4).T
        projection = np.array(values[16:32]).reshape(4, 4).T
        root = np.array(values[32:48]).reshape(4, 4).T
        exact = project(points, view, projection, root)
        lowest = float(world_points(points, root)[:, 1].min())
        heights.append(lowest)
        box = np.array(boxes[frame], dtype=float)
        # Differences in the safe direction (box larger than the mesh) and the unsafe one.
        delta = [box[0] - exact[0], exact[1] - box[1], box[2] - exact[2], exact[3] - box[3]]
        if any(d < -1e-4 for d in delta):
            understates += 1
        for key, value in zip(('top', 'bottom', 'left', 'right'), delta):
            worst[key] = max(worst[key], -value)
        rows.append((frame, box, exact))
        if frame % 12 == 0 or frame == count - 1:
            print('frame %2d box [%.3f %.3f %.3f %.3f] vertices [%.3f %.3f %.3f %.3f] '
                  'box-minus-mesh [%+.3f %+.3f %+.3f %+.3f]'
                  % (frame, box[0], box[1], box[2], box[3], exact[0], exact[1], exact[2], exact[3],
                     -delta[0], -delta[1], -delta[2], -delta[3]))
    if heights:
        heights = np.array(heights)
        floor = float(manifest.get('scene_floor_y', 0.0))
        print('feet in world: lowest %.4f m, highest-lowest %.4f m, floor at %.4f m'
              % (heights.min(), heights.max() - heights.min(), floor))
        print('frames in contact with the floor (within 1 cm): %d of %d'
              % (int((np.abs(heights - floor) <= 0.01).sum()), len(heights)))
        print('frames below the floor by more than 1 cm: %d'
              % int((heights < floor - 0.01).sum()))
    print('frames where the box is smaller than the mesh: %d of %d' % (understates, count))
    print('worst amount the box understates the mesh: top %.4f bottom %.4f left %.4f right %.4f'
          % (worst['top'], worst['bottom'], worst['left'], worst['right']))
    if '--self-test' in sys.argv:
        # The deliberate crop, run through this tool rather than through the projection unit
        # tests: the same shot's own frames, with the figure pushed 0.9 m down the world so its
        # feet leave the frame. The tool has to report a failure, or it cannot be trusted to
        # report a pass.
        shifted = []
        for values in matrices:
            copy = list(values)
            root = np.array(copy[32:48]).reshape(4, 4).T
            root[1, 3] -= 0.9
            copy[32:48] = list(root.T.reshape(-1))
            shifted.append(copy)
        caught = 0
        for frame in range(count):
            seconds = (frame / fps) % duration if duration > 0 else 0.0
            points = skinned_positions(gltf, data, base, seconds)
            values = shifted[frame]
            view = np.array(values[0:16]).reshape(4, 4).T
            projection = np.array(values[16:32]).reshape(4, 4).T
            root = np.array(values[32:48]).reshape(4, 4).T
            if violations(project(points, view, projection, root)):
                caught += 1
        print('self-test: a figure pushed 0.9 m below its mark fails in %d of %d frames' % (caught, count))
        if caught < count:
            print('SELF-TEST FAIL: the tool did not catch the deliberate crop')
            return 1
        print('SELF-TEST PASS: the deliberate crop is caught on every frame')
    if '--assert' in sys.argv:
        expected = int(manifest.get('frame_count', 0))
        if expected and (len(boxes) != expected or len(matrices) != expected):
            print('FAIL: the shot says %d frames but the manifest carries %d boxes and %d matrices'
                  % (expected, len(boxes), len(matrices)))
            return 1
        failures = []
        for frame in range(count):
            seconds = (frame / fps) % duration if duration > 0 else 0.0
            points = skinned_positions(gltf, data, base, seconds)
            values = matrices[frame]
            view = np.array(values[0:16]).reshape(4, 4).T
            projection = np.array(values[16:32]).reshape(4, 4).T
            root = np.array(values[32:48]).reshape(4, 4).T
            reasons = violations(project(scoped_points := points, view, projection, root))
            if reasons:
                failures.append((frame, reasons))
        if failures:
            print('FAIL: %d of %d frames break the acceptance bounds' % (len(failures), count))
            for frame, reasons in failures[:5]:
                print('  frame %d: %s' % (frame, ' · '.join(reasons)))
            return 1
        print('PASS: all %d frames sit inside the acceptance bounds' % count)
    if '--json' in sys.argv:
        print(json.dumps({'understates': understates, 'frames': count, 'worst': worst}))
    return 0


if __name__ == '__main__':
    sys.exit(main())
