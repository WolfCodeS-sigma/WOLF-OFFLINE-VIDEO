#!/usr/bin/env python3
"""Plants the standing clip's feet on the floor, bone by bone, without touching the mesh.

Mostafa's rule (18/12, quoted by the parent): the feet must stay on the ground in the standing
state - "القدمين ما يرفعوش عن الأرض". The Mixamo idle retargeted onto this rig leaves the left
foot 1.4 cm above the floor while the right foot sits at 0.000 m, because the two legs do not
land identically on this skeleton.

The fix is a rotation of the ankle that rolls the foot down until its lowest vertex touches the
floor; the heel rises by the same amount and the robe covers it. Nothing is moved in the mesh,
the weights or the walk clip: only the standing clip's own left-ankle rotation changes, and only
by the angle that closes the measured gap.

    python3 scripts/plant-stand-feet.py --asset app/src/main/assets/character/wolf-character-walk.glb
"""

import argparse
import sys

import numpy as np

sys.path.insert(0, __file__.rsplit('/', 1)[0])
from glb_skin import (accessor, clip_duration, load_glb, node_world_matrices,  # noqa: E402
                      skinned_positions)
import importlib.util  # noqa: E402

_spec = importlib.util.spec_from_file_location(
    'bake_mixamo_stand', __file__.rsplit('/', 1)[0] + '/bake-mixamo-stand.py')
_bake = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_bake)
GlbWriter = _bake.GlbWriter
quaternion_from_rotation = _bake.quaternion_from_rotation
rotation = _bake.rotation


def foot_lows(gltf, data, base, seconds, animation):
    """Lowest vertex of each foot, split by the side of the body it sits on."""
    points = skinned_positions(gltf, data, base, seconds, animation)
    low = points[points[:, 1] < 0.10]
    left = low[low[:, 0] > 0.03][:, 1].min() if (low[:, 0] > 0.03).any() else float('nan')
    right = low[low[:, 0] < -0.03][:, 1].min() if (low[:, 0] < -0.03).any() else float('nan')
    return float(left), float(right)


def axis_angle(axis, angle):
    axis = axis / np.linalg.norm(axis)
    c, s = np.cos(angle), np.sin(angle)
    x, y, z = axis
    return np.array([
        [c + x * x * (1 - c), x * y * (1 - c) - z * s, x * z * (1 - c) + y * s],
        [y * x * (1 - c) + z * s, c + y * y * (1 - c), y * z * (1 - c) - x * s],
        [z * x * (1 - c) - y * s, z * y * (1 - c) + x * s, c + z * z * (1 - c)],
    ])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--asset', required=True)
    parser.add_argument('--clip', default='WolfStand')
    parser.add_argument('--target', type=float, default=0.002,
                        help='where the floating foot should end up, in metres above the floor')
    parser.add_argument('--bone', default='mixamorig:LeftFoot')
    args = parser.parse_args()

    gltf, data, base = load_glb(args.asset)
    names = [animation.get('name') for animation in gltf['animations']]
    animation = names.index(args.clip)
    duration = clip_duration(gltf, data, base, animation)
    times = [duration * k / 7 for k in range(8)]
    before = [foot_lows(gltf, data, base, t, animation) for t in times]
    print('before: left %.4f  right %.4f m' % (before[0][0], before[0][1]))

    clip = gltf['animations'][animation]
    node = next(index for index, entry in enumerate(gltf['nodes'])
                if entry.get('name') == args.bone)
    channel = next(c for c in clip['channels']
                   if c['target']['node'] == node and c['target']['path'] == 'rotation')
    sampler = clip['samplers'][channel['sampler']]
    source_times = accessor(gltf, data, base, sampler['input'])[:, 0]
    values = accessor(gltf, data, base, sampler['output']).astype(float)
    parent = next(index for index, entry in enumerate(gltf['nodes'])
                  if node in entry.get('children', []))
    parent_world = rotation(node_world_matrices(gltf, data, base, 0.0, animation)(parent))

    # The ankle rolls about the body's forward axis (world x): that is the axis the toes swing
    # on, so the sole comes down without the foot sliding sideways.
    def rolled(angle):
        world = axis_angle(np.array([1.0, 0.0, 0.0]), angle)
        local = parent_world.T @ world @ parent_world
        out = []
        for q in values:
            current = quaternion_to_rotation(q)
            out.append(quaternion_from_rotation(local @ current))
        return np.array(out)

    # Each candidate is written to a scratch file and measured from it: the measurement reads
    # the file's own buffer, so the pose has to exist on disk before it can be skinned.
    import tempfile
    scratch = tempfile.NamedTemporaryFile(suffix='.glb', delete=False).name
    best, best_gap = None, None
    for degrees in np.arange(-14.0, 14.01, 0.5):
        candidate = rolled(np.radians(degrees))
        trial = GlbWriter(gltf, data, base)
        clip['samplers'][channel['sampler']]['output'] = trial.add_accessor(
            candidate.astype(np.float32), 5126, 'VEC4')
        trial.write(scratch)
        t_gltf, t_data, t_base = load_glb(scratch)
        lows = [foot_lows(t_gltf, t_data, t_base, t, animation) for t in times]
        gap = abs(float(np.mean([l[0] for l in lows])) - args.target)
        if best_gap is None or gap < best_gap:
            best, best_gap = float(degrees), gap
    print('best ankle roll: %+.1f degrees' % best)

    final = rolled(np.radians(best))
    writer = GlbWriter(gltf, data, base)
    clip['samplers'][channel['sampler']]['output'] = writer.add_accessor(
        final.astype(np.float32), 5126, 'VEC4')
    writer.write(args.asset)

    gltf2, data2, base2 = load_glb(args.asset)
    after = [foot_lows(gltf2, data2, base2, t, animation) for t in times]
    print('after:  left %.4f  right %.4f m' % (after[0][0], after[0][1]))
    print('left foot over the clip: %.4f .. %.4f m'
          % (min(a[0] for a in after), max(a[0] for a in after)))
    points = skinned_positions(gltf2, data2, base2, times[3], animation)
    print('lowest vertex of the whole figure: %+.4f m' % points[:, 1].min())


def quaternion_to_rotation(q):
    x, y, z, w = q
    return np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ])


def write_temp(gltf, data, base, values):
    """Adds a candidate rotation to the buffer and returns its accessor index."""
    writer = GlbWriter(gltf, data, base)
    return writer.add_accessor(values.astype(np.float32), 5126, 'VEC4')


if __name__ == '__main__':
    main()
