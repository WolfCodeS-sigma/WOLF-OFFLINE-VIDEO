#!/usr/bin/env python3
"""Replaces the character's standing clip with a real Mixamo Idle, baked onto its own rig.

Why this exists (Mostafa, 18/12 20:25, quoted by the parent on 20/12): the stop has to be a
real transition into a standing state, not a walk frame held in place - "افصل حركة المشي عن
حالة الوقوف بدل إبقاء الرجلين شغالين في مكانهم". Until now `WolfStand` was the walk's own
double-support frame held for a second (`bake-character-motion.py`, add_stand_clip), which is
a held walk pose, not a standing clip.

What it does: reads a Mixamo Collada export of "Standing Idle" (In Place, Without Skin, 24 fps),
takes each bone's animated local rotation, and writes it into the asset as the `WolfStand`
clip. Only rotations are taken: the asset keeps its own bone translations (so the floor bake
and the bone lengths are untouched), and the hips keep the translation the asset already has,
which keeps the clip in place.

Rotations are retargeted as a delta against each rig's own rest pose, not copied. Mixamo's own
skeleton and this asset's rig share bone names but not rest orientations - the left upper arm's
rest quaternion differs by about 40 degrees, the thigh's by a half turn - so copying an absolute
local rotation straight across raises the arms to shoulder height (measured: hands at y=+1.55
with the hips at 0.93, feet 0.23 below the floor). The delta keeps each bone's rotation
*relative to its own rest*, which is what makes the pose transfer.

    python3 scripts/bake-mixamo-stand.py \
        --dae "Standing Idle.dae" \
        --asset app/src/main/assets/character/wolf-character-walk.glb \
        --clip WolfStand
"""

import argparse
import struct
import sys
import xml.etree.ElementTree as ET

import numpy as np

sys.path.insert(0, __file__.rsplit('/', 1)[0])
from glb_skin import (accessor, clip_duration, load_glb, node_world_matrices,  # noqa: E402
                      skinned_positions)

NS = {'c': 'http://www.collada.org/2005/11/COLLADASchema'}


def dae_animation(path):
    """{bone name: (times, quaternions)} from a Mixamo Collada export."""
    root = ET.parse(path).getroot()
    sources = {}
    for source in root.findall('.//c:library_animations//c:source', NS):
        ident = source.get('id')
        array = source.find('c:float_array', NS)
        if array is None or not array.text:
            continue
        values = np.fromstring(array.text, sep=' ').astype(np.float64)
        stride = int(source.find('c:technique_common/c:accessor', NS).get('stride', '1'))
        sources[ident] = values.reshape(-1, stride)
    bones = {}
    for animation in root.findall('.//c:library_animations/c:animation', NS):
        channel = animation.find('c:channel', NS)
        if channel is None:
            continue
        target = channel.get('target', '')
        if not target.endswith('/matrix'):
            continue
        bone = target.split('/')[0]
        sampler = animation.find('c:sampler', NS)
        inputs = {item.get('semantic'): item.get('source', '').lstrip('#')
                  for item in sampler.findall('c:input', NS)}
        times = sources[inputs['INPUT']][:, 0]
        matrices = sources[inputs['OUTPUT']].reshape(-1, 4, 4)
        bones[bone] = (times, matrices)
    return bones


def dae_rest(path):
    """{bone name: rest local rotation quaternion} from the Collada visual scene."""
    root = ET.parse(path).getroot()
    scene = root.find('.//c:library_visual_scenes/c:visual_scene', NS)
    rest = {}

    def walk(node):
        name = node.get('name') or node.get('id')
        matrix = node.find('c:matrix', NS)
        if matrix is not None and matrix.text and name:
            rest[name] = quaternion_from_matrix(np.fromstring(matrix.text, sep=' ').reshape(4, 4))
        for child in node.findall('c:node', NS):
            walk(child)

    walk(scene)
    return rest


def quaternion_multiply(a, b):
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return np.array([
        aw * bx + ax * bw + ay * bz - az * by,
        aw * by - ax * bz + ay * bw + az * bx,
        aw * bz + ax * by - ay * bx + az * bw,
        aw * bw - ax * bx - ay * by - az * bz,
    ])


def quaternion_conjugate(q):
    return np.array([-q[0], -q[1], -q[2], q[3]])


def quaternion_from_matrix(m):
    """Rotation quaternion of a Collada 4x4, which stores its matrix column-major."""
    r = m.T[:3, :3]
    t = float(np.trace(r))
    if t > 0:
        s = np.sqrt(t + 1.0) * 2
        q = [(r[2, 1] - r[1, 2]) / s, (r[0, 2] - r[2, 0]) / s,
             (r[1, 0] - r[0, 1]) / s, 0.25 * s]
    else:
        i = int(np.argmax(np.diag(r)))
        if i == 0:
            s = np.sqrt(1.0 + r[0, 0] - r[1, 1] - r[2, 2]) * 2
            q = [0.25 * s, (r[0, 1] + r[1, 0]) / s, (r[0, 2] + r[2, 0]) / s,
                 (r[2, 1] - r[1, 2]) / s]
        elif i == 1:
            s = np.sqrt(1.0 + r[1, 1] - r[0, 0] - r[2, 2]) * 2
            q = [(r[0, 1] + r[1, 0]) / s, 0.25 * s, (r[1, 2] + r[2, 1]) / s,
                 (r[0, 2] - r[2, 0]) / s]
        else:
            s = np.sqrt(1.0 + r[2, 2] - r[0, 0] - r[1, 1]) * 2
            q = [(r[0, 2] + r[2, 0]) / s, (r[1, 2] + r[2, 1]) / s, 0.25 * s,
                 (r[1, 0] - r[0, 1]) / s]
    q = np.array(q)
    return q / np.linalg.norm(q)


class GlbWriter:
    """Appends data to the glTF binary chunk and hands back accessor indices."""

    def __init__(self, gltf, data, base):
        self.gltf = gltf
        self.base = base
        self.bin = bytearray(data[base:base + gltf['buffers'][0]['byteLength']])

    def add_accessor(self, array, component_type, type_name, minmax=False):
        array = np.ascontiguousarray(array)
        while len(self.bin) % 4:
            self.bin.append(0)
        offset = len(self.bin)
        self.bin.extend(array.tobytes())
        self.gltf['bufferViews'].append({'buffer': 0, 'byteOffset': offset,
                                         'byteLength': int(array.nbytes)})
        entry = {'bufferView': len(self.gltf['bufferViews']) - 1,
                 'componentType': component_type, 'count': int(array.shape[0]),
                 'type': type_name}
        if minmax:
            flat = array.reshape(array.shape[0], -1)
            entry['min'] = [float(v) for v in flat.min(axis=0)]
            entry['max'] = [float(v) for v in flat.max(axis=0)]
        self.gltf['accessors'].append(entry)
        return len(self.gltf['accessors']) - 1

    def write(self, path):
        import json
        self.gltf['buffers'][0]['byteLength'] = len(self.bin)
        payload = json.dumps(self.gltf, separators=(',', ':')).encode('utf-8')
        while len(payload) % 4:
            payload += b' '
        binary = bytes(self.bin)
        while len(binary) % 4:
            binary += b'\x00'
        total = 12 + 8 + len(payload) + 8 + len(binary)
        with open(path, 'wb') as handle:
            handle.write(struct.pack('<III', 0x46546C67, 2, total))
            handle.write(struct.pack('<II', len(payload), 0x4E4F534A))
            handle.write(payload)
            handle.write(struct.pack('<II', len(binary), 0x004E4942))
            handle.write(binary)


def lift_to_floor(path, clip_name, samples=24):
    """Moves the whole clip up or down so its lowest vertex over the clip touches y = 0.

    A retargeted clip does not know where this asset's floor is: the first bake put the soles
    3.6 mm under it. The shift is a single constant, not a per-frame correction - the feet are
    planted for the whole stance, and a per-frame lift would make the figure bob.
    """
    gltf, data, base = load_glb(path)
    names = [animation.get('name') for animation in gltf['animations']]
    index = names.index(clip_name)
    duration = clip_duration(gltf, data, base, index)
    lowest = min(float(skinned_positions(gltf, data, base, t, index)[:, 1].min())
                 for t in [duration * k / (samples - 1) for k in range(samples)])
    if abs(lowest) < 1e-5:
        print('floor: already at %.5f, no shift' % lowest)
        return lowest, 0.0
    clip = gltf['animations'][index]
    hips = next(node for node, entry in enumerate(gltf['nodes'])
                if entry.get('name') == 'mixamorig:Hips')
    channel = next(c for c in clip['channels']
                   if c['target']['node'] == hips and c['target']['path'] == 'translation')
    parent = next(node for node, entry in enumerate(gltf['nodes']) if hips in entry.get('children', []))
    parent_rotation = node_world_matrices(gltf, data, base, 0.0, index)(parent)[:3, :3]
    local_delta = np.linalg.solve(parent_rotation, np.array([0.0, -lowest, 0.0]))
    sampler = clip['samplers'][channel['sampler']]
    values = accessor(gltf, data, base, sampler['output']).astype(np.float32)
    writer = GlbWriter(gltf, data, base)
    sampler['output'] = writer.add_accessor(values + local_delta.astype(np.float32), 5126, 'VEC3')
    writer.write(path)
    gltf2, data2, base2 = load_glb(path)
    after = min(float(skinned_positions(gltf2, data2, base2, t, index)[:, 1].min())
                for t in [duration * k / (samples - 1) for k in range(samples)])
    print('floor: lowest vertex %+.4f -> %+.4f m' % (lowest, after))
    return lowest, after


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dae', required=True)
    parser.add_argument('--asset', required=True)
    parser.add_argument('--clip', default='WolfStand')
    parser.add_argument('--out', default='')
    args = parser.parse_args()

    bones = dae_animation(args.dae)
    rest = dae_rest(args.dae)
    print('the Collada carries %d animated bones; first times %s'
          % (len(bones), np.round(next(iter(bones.values()))[0][:4], 3)))
    gltf, data, base = load_glb(args.asset)
    names = {node.get('name'): index for index, node in enumerate(gltf['nodes'])}
    clip = next(a for a in gltf['animations'] if a.get('name') == args.clip)
    writer = GlbWriter(gltf, data, base)
    replaced = 0
    for channel in clip['channels']:
        node = channel['target']['node']
        name = gltf['nodes'][node].get('name', '')
        if channel['target']['path'] != 'rotation':
            continue
        collada_name = name.replace(':', '_')
        if collada_name not in bones:
            continue
        times, matrices = bones[collada_name]
        dae_rest_rotation = rest.get(collada_name)
        if dae_rest_rotation is None:
            continue
        own_rest = np.array(gltf['nodes'][node].get('rotation', [0.0, 0.0, 0.0, 1.0]))
        own_rest = own_rest / np.linalg.norm(own_rest)
        quaternions = []
        for matrix in matrices:
            delta = quaternion_multiply(quaternion_conjugate(dae_rest_rotation),
                                        quaternion_from_matrix(matrix))
            quaternions.append(quaternion_multiply(own_rest, delta))
        quaternions = np.array(quaternions)
        quaternions /= np.linalg.norm(quaternions, axis=1, keepdims=True)
        # A quaternion and its negation are the same rotation; keep the keys continuous so the
        # renderer's slerp never takes the long way round between two samples.
        for k in range(1, len(quaternions)):
            if float(np.dot(quaternions[k], quaternions[k - 1])) < 0.0:
                quaternions[k] = -quaternions[k]
        sampler = clip['samplers'][channel['sampler']]
        sampler['input'] = writer.add_accessor(times.astype(np.float32), 5126, 'SCALAR', minmax=True)
        sampler['output'] = writer.add_accessor(quaternions.astype(np.float32), 5126, 'VEC4')
        replaced += 1
    print('rotation channels replaced: %d of %d' % (replaced, len(clip['channels']) // 3))
    out = args.out or args.asset
    writer.write(out)
    gltf2, data2, base2 = load_glb(out)
    clip2 = next(a for a in gltf2['animations'] if a.get('name') == args.clip)
    sampler = clip2['samplers'][clip2['channels'][0]['sampler']]
    times = accessor(gltf2, data2, base2, sampler['input'])[:, 0]
    print('written %s: %d channels, %d samples, %.3f s'
          % (out, len(clip2['channels']), len(times), float(times.max())))
    lift_to_floor(out, args.clip)


if __name__ == '__main__':
    main()
