#!/usr/bin/env python3
"""Repairs the character asset's skin weights, bakes the feet onto the floor and adds the
standing pose the shot blends into when the walk ends.

Why this exists (measured, 18/12/2026):

* The shipped `wolf-character-walk.glb` at `2d998cb` binds 11,536 of its 13,765 vertices to
  `mixamorig:Head` with weight 1.0 and touches five joints in total. The skeleton under it
  animates correctly (stride 0.788 m, foot lift 0.177 m), but the body rides the head bone:
  its lowest vertex swings between +0.002 m and +0.143 m over the 26-frame cycle, so the feet
  leave the floor in 24 of 26 frames.
* The last asset whose weights survived the export is `735e30f`. It is the same mesh (94% of
  the current vertices have a vertex within 5 mm once the two are aligned), so its weights
  can be carried across vertex by vertex.
* The rig sits 0.971 m below the origin (node `Human.rig`), so with correct weights the feet
  land about 0.92 m under the floor. Floor contact is baked back into the skeleton's own root
  motion, the hips' translation curve, which is the one place a vertical offset means the same
  thing in the file and in the engine.

What it writes:

1. `JOINTS_0`/`WEIGHTS_0` of every primitive, taken from the nearest reference vertex.
2. A per-frame vertical correction on the hips' translation keys, so the lowest vertex sits
   on y = 0 on every frame of the cycle: foot planting, baked at the skeleton's root.
3. A `WolfStand` animation: the walk's own double-support pose held for a second, so the
   renderer can cross-fade walk -> stand instead of freezing or looping the walk in place.

Usage:
    python3 scripts/bake-character-motion.py \
        --asset app/src/main/assets/character/wolf-character-walk.glb \
        --weights-from tools/character/reference/wolf-character-weights.glb \
        --stand-clip WolfStand --out app/src/main/assets/character/wolf-character-walk.glb
"""

import argparse
import json
import os
import struct
import sys
import tempfile

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from glb_skin import accessor, bind_pose, clip_duration, load_glb, skinned_positions  # noqa: E402

FPS = 24
FOOT_JOINTS = {
    'left': ('mixamorig:LeftFoot', 'mixamorig:LeftToeBase'),
    'right': ('mixamorig:RightFoot', 'mixamorig:RightToeBase'),
}


# --------------------------------------------------------------------------- glTF writing

class GlbWriter:
    """Appends data to a glTF binary chunk and hands back accessor indices."""

    def __init__(self, gltf, data, base):
        self.gltf = gltf
        self.data = data
        self.base = base
        self.buffer_length = gltf['buffers'][0]['byteLength']
        self.bin = bytearray(data[base:base + self.buffer_length])

    def add_accessor(self, array, component_type, type_name, minmax=False):
        array = np.ascontiguousarray(array)
        while len(self.bin) % 4:
            self.bin.append(0)
        offset = len(self.bin)
        self.bin.extend(array.tobytes())
        self.gltf['bufferViews'].append({
            'buffer': 0,
            'byteOffset': offset,
            'byteLength': int(array.nbytes),
        })
        accessor = {
            'bufferView': len(self.gltf['bufferViews']) - 1,
            'componentType': component_type,
            'count': int(array.shape[0]),
            'type': type_name,
        }
        if minmax:
            flat = array.reshape(array.shape[0], -1)
            accessor['min'] = [float(v) for v in flat.min(axis=0)]
            accessor['max'] = [float(v) for v in flat.max(axis=0)]
        self.gltf['accessors'].append(accessor)
        return len(self.gltf['accessors']) - 1

    def write(self, path):
        self.gltf['buffers'][0]['byteLength'] = len(self.bin)
        json_bytes = json.dumps(self.gltf, separators=(',', ':')).encode('utf-8')
        while len(json_bytes) % 4:
            json_bytes += b' '
        binary = bytes(self.bin)
        while len(binary) % 4:
            binary += b'\x00'
        total = 12 + 8 + len(json_bytes) + 8 + len(binary)
        with open(path, 'wb') as handle:
            handle.write(struct.pack('<III', 0x46546C67, 2, total))
            handle.write(struct.pack('<II', len(json_bytes), 0x4E4F534A))
            handle.write(json_bytes)
            handle.write(struct.pack('<II', len(binary), 0x004E4942))
            handle.write(binary)


# --------------------------------------------------------------------------- measurement

def rest_positions(gltf, data, base):
    return np.vstack([accessor(gltf, data, base, primitive['attributes']['POSITION'])
                      for mesh in gltf['meshes'] for primitive in mesh['primitives']])


def dominant_joints(gltf, data, base):
    out = []
    for mesh in gltf['meshes']:
        for primitive in mesh['primitives']:
            weights = accessor(gltf, data, base, primitive['attributes']['WEIGHTS_0']).astype(float)
            indices = accessor(gltf, data, base, primitive['attributes']['JOINTS_0']).astype(int)
            out.append(indices[np.arange(len(weights)), weights.argmax(axis=1)])
    return np.concatenate(out)


def frame_min_y(gltf, data, base, frames, fps=FPS):
    """Lowest vertex of the whole mesh, per frame, in the asset's own space."""
    return np.array([float(skinned_positions(gltf, data, base, i / fps)[:, 1].min())
                     for i in range(frames)])


def foot_masks(gltf, data, base):
    nodes = gltf['nodes']
    names = [nodes[j].get('name') for j in gltf['skins'][0]['joints']]
    index = {name: i for i, name in enumerate(names)}
    dominant = dominant_joints(gltf, data, base)
    masks = {}
    for side, joint_names in FOOT_JOINTS.items():
        wanted = [index[name] for name in joint_names if name in index]
        masks[side] = np.isin(dominant, wanted) if wanted else np.zeros(len(dominant), bool)
    return masks


def foot_heights(gltf, data, base, frames, fps=FPS):
    """Lowest vertex of each foot, per frame, using the foot joints' own vertices."""
    masks = foot_masks(gltf, data, base)
    out = {'left': [], 'right': []}
    for frame in range(frames):
        points = skinned_positions(gltf, data, base, frame / fps)
        for side, mask in masks.items():
            out[side].append(float(points[mask][:, 1].min()) if mask.any() else float('nan'))
    return {side: np.array(values) for side, values in out.items()}


def foot_travel(gltf, data, base, frames, fps=FPS):
    """How far each foot swings and lifts over the cycle: the walk, measured on the mesh."""
    masks = foot_masks(gltf, data, base)
    report = {}
    for side, mask in masks.items():
        if not mask.any():
            report[side] = (0.0, 0.0)
            continue
        positions = np.array([skinned_positions(gltf, data, base, i / fps)[mask]
                              for i in range(frames)])
        lift = float(positions[:, :, 1].max(axis=1).mean() - positions[:, :, 1].min())
        spread = positions.reshape(-1, 3).std(axis=0)
        axis = 0 if spread[0] > spread[2] else 2
        centre = positions[:, :, axis].mean(axis=1)
        report[side] = (float(centre.max() - centre.min()), lift)
    return report


# --------------------------------------------------------------------------- repairs

def transplant_weights(gltf, data, base, reference_path):
    """Copies the reference asset's weights onto this mesh, vertex by vertex."""
    ref_gltf, ref_data, ref_base = load_glb(reference_path)
    ref_points = rest_positions(ref_gltf, ref_data, ref_base)
    points = rest_positions(gltf, data, base)
    # The two files carry the same mesh at different heights: align the feet before matching.
    shift = float(points[:, 1].min() - ref_points[:, 1].min())
    aligned = ref_points + np.array([0.0, shift, 0.0])

    ref_joints = []
    ref_weights = []
    for mesh in ref_gltf['meshes']:
        for primitive in mesh['primitives']:
            ref_joints.append(accessor(ref_gltf, ref_data, ref_base, primitive['attributes']['JOINTS_0']))
            ref_weights.append(accessor(ref_gltf, ref_data, ref_base, primitive['attributes']['WEIGHTS_0']))
    ref_joints = np.vstack(ref_joints)
    ref_weights = np.vstack(ref_weights).astype(np.float32)

    # A joint index means nothing outside its own skin: the two files list the same 52 bones,
    # but not necessarily in the same order, so the reference's indices are translated to this
    # file's through the bone names. Copying the raw numbers bound the legs to the wrong bones.
    ref_nodes = ref_gltf['nodes']
    ref_names = [ref_nodes[j].get('name') for j in ref_gltf['skins'][0]['joints']]
    own_nodes = gltf['nodes']
    own_names = [own_nodes[j].get('name') for j in gltf['skins'][0]['joints']]
    own_index = {name: i for i, name in enumerate(own_names)}
    missing = [name for name in ref_names if name not in own_index]
    if missing:
        raise SystemExit('the reference rig has bones this asset does not: %s' % missing)
    remap = np.array([own_index[name] for name in ref_names], dtype=np.uint8)
    ref_joints = remap[ref_joints]

    nearest = np.empty(len(points), dtype=int)
    distance = np.empty(len(points), dtype=np.float32)
    for start in range(0, len(points), 512):
        chunk = points[start:start + 512]
        d = np.linalg.norm(chunk[:, None, :] - aligned[None, :, :], axis=2)
        nearest[start:start + len(chunk)] = d.argmin(axis=1)
        distance[start:start + len(chunk)] = d.min(axis=1)

    # The bind pose is taken from this asset's own skeleton at frame 0. Its stored inverse bind
    # matrices do not describe its skeleton - with correct weights they tore the body into a
    # 3.8 m mesh - and the reference's bind matrices describe a different rest layout (a bone's
    # local frame differs by up to 178 degrees between the two files, so mixing the two swung
    # the arms out in front of the body). Taking the bind from the pose the mesh already
    # renders in keeps the file self-consistent: at frame 0 the skinning is exactly identity,
    # and every other frame is the skeleton's motion away from it.
    writer = GlbWriter(gltf, data, base)
    gltf['skins'][0]['inverseBindMatrices'] = writer.add_accessor(
        bind_pose(gltf, data, base, 0.0).transpose(0, 2, 1).reshape(-1, 16).astype(np.float32),
        5126, 'MAT4')
    cursor = 0
    stats = {'matched_5mm': int((distance <= 0.005).sum()),
             'matched_20mm': int((distance <= 0.02).sum()),
             'vertices': int(len(points)),
             'median_mm': float(np.median(distance) * 1000.0),
             'shift_m': shift}
    for mesh in gltf['meshes']:
        for primitive in mesh['primitives']:
            count = accessor(gltf, data, base, primitive['attributes']['POSITION']).shape[0]
            picked = nearest[cursor:cursor + count]
            cursor += count
            weights = ref_weights[picked].copy()
            joints = ref_joints[picked].astype(np.uint8)
            # Keep the strongest four influences and renormalise: glTF allows exactly four.
            order = np.argsort(-weights, axis=1)
            rows = np.arange(len(weights))[:, None]
            weights = weights[rows, order[:, :4]]
            joints = joints[rows, order[:, :4]]
            total = weights.sum(axis=1, keepdims=True)
            total[total <= 0] = 1.0
            weights = weights / total
            primitive['attributes']['JOINTS_0'] = writer.add_accessor(joints, 5121, 'VEC4')
            primitive['attributes']['WEIGHTS_0'] = writer.add_accessor(
                weights.astype(np.float32), 5126, 'VEC4')
    return writer, stats


def bake_floor(gltf, data, base, frames):
    """Plants the lowest vertex on y = 0 on every frame, through the hips' own curve."""
    nodes = gltf['nodes']
    hips = next(i for i, node in enumerate(nodes) if node.get('name') == 'mixamorig:Hips')
    animation = gltf['animations'][0]
    channel = next(ch for ch in animation['channels']
                   if ch['target']['node'] == hips and ch['target']['path'] == 'translation')
    sampler = animation['samplers'][channel['sampler']]
    times = accessor(gltf, data, base, sampler['input'])[:, 0].astype(np.float64)
    values = accessor(gltf, data, base, sampler['output']).astype(np.float64).copy()

    corrections = np.zeros(len(values))
    for k, seconds in enumerate(times):
        corrections[k] = -float(skinned_positions(gltf, data, base, float(seconds))[:, 1].min())
    # The hips sit in a rig whose own transform carries no rotation, so the hips' local axes
    # are the world's: adding the correction to the local y is a vertical move in the room.
    # The shift is linear in the hips' height, so one pass is exact rather than iterative.
    values[:, 1] += corrections
    writer = GlbWriter(gltf, data, base)
    sampler['output'] = writer.add_accessor(values.astype(np.float32), 5126, 'VEC3')
    return writer, corrections


def add_stand_clip(gltf, data, base, name, frames):
    """Holds the walk's double-support pose for a second, as its own animation."""
    walk = gltf['animations'][0]
    heights = foot_heights(gltf, data, base, frames)
    worst = np.maximum(heights['left'], heights['right'])
    stance_frame = int(np.argmin(worst))
    stance_time = stance_frame / FPS

    writer = GlbWriter(gltf, data, base)
    channels = []
    samplers = []
    for channel in walk['channels']:
        source = walk['samplers'][channel['sampler']]
        times = accessor(gltf, data, base, source['input'])[:, 0]
        values = accessor(gltf, data, base, source['output'])
        held = values[int(np.argmin(np.abs(times - stance_time)))].astype(np.float32)
        constant = np.vstack([held, held])
        input_index = writer.add_accessor(np.array([0.0, 1.0], dtype=np.float32), 5126, 'SCALAR', minmax=True)
        output_index = writer.add_accessor(constant, 5126, 'VEC%d' % values.shape[1])
        samplers.append({'input': input_index, 'output': output_index, 'interpolation': 'LINEAR'})
        channels.append({'sampler': len(samplers) - 1, 'target': dict(channel['target'])})
    gltf['animations'].append({'name': name, 'samplers': samplers, 'channels': channels})
    return writer, stance_frame, stance_time


def reload(path):
    return load_glb(path)


# --------------------------------------------------------------------------- main

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--asset', required=True)
    parser.add_argument('--weights-from', default='')
    parser.add_argument('--stand-clip', default='WolfStand')
    parser.add_argument('--out', required=True)
    args = parser.parse_args()

    gltf, data, base = load_glb(args.asset)
    duration = clip_duration(gltf, data, base)
    frames = int(round(duration * FPS)) + 1
    print('asset: %s' % args.asset)
    print('clip: %.4f s, %d frames at %d fps' % (duration, frames, FPS))

    before_walk = foot_travel(gltf, data, base, frames)
    before_floor = frame_min_y(gltf, data, base, frames)
    print('before: mesh travel/lift left %.3f/%.3f m, right %.3f/%.3f m'
          % (before_walk['left'] + before_walk['right']))
    print('before: lowest vertex %+.4f..%+.4f m, contact frames (1 cm) %d of %d'
          % (before_floor.min(), before_floor.max(),
             int((np.abs(before_floor) <= 0.01).sum()), frames))

    if args.weights_from:
        writer, stats = transplant_weights(gltf, data, base, args.weights_from)
        print('weights: reference %s, aligned by %+0.4f m; %d of %d vertices within 5 mm '
              '(%d within 20 mm), median %.2f mm'
              % (args.weights_from, stats['shift_m'], stats['matched_5mm'], stats['vertices'],
                 stats['matched_20mm'], stats['median_mm']))
        writer.write(args.out)
        gltf, data, base = reload(args.out)

    after_walk = foot_travel(gltf, data, base, frames)
    print('weights: mesh travel/lift left %.3f/%.3f m, right %.3f/%.3f m'
          % (after_walk['left'] + after_walk['right']))

    writer, corrections = bake_floor(gltf, data, base, frames)
    writer.write(args.out)
    gltf, data, base = reload(args.out)
    after_floor = frame_min_y(gltf, data, base, frames)
    print('floor: correction %+.4f..%+.4f m (constant %+.4f m); lowest vertex now %+.4f..%+.4f m'
          % (corrections.min(), corrections.max(), float(np.median(corrections)),
             after_floor.min(), after_floor.max()))
    print('floor: contact frames (within 1 cm) %d of %d, below the floor %d'
          % (int((np.abs(after_floor) <= 0.01).sum()), frames,
             int((after_floor < -0.01).sum())))

    writer, stance_frame, stance_time = add_stand_clip(gltf, data, base, args.stand_clip, frames)
    writer.write(args.out)
    gltf, data, base = reload(args.out)
    heights = foot_heights(gltf, data, base, frames)
    print('stand: %r holds frame %d (%.4f s); feet at %+.4f / %+.4f m'
          % (args.stand_clip, stance_frame, stance_time,
             heights['left'][stance_frame], heights['right'][stance_frame]))
    print('animations now: %s' % [a.get('name') for a in gltf['animations']])
    print('written: %s' % args.out)


if __name__ == '__main__':
    main()
