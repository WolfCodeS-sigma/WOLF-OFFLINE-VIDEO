#!/usr/bin/env python3
"""Puts a real Mixamo idle on the character as its standing clip.

Why this exists (Mostafa, 18/12 20:25, quoted by the parent on 20/12): the stop has to be a
real transition into a standing state, not a walk frame held in place - "افصل حركة المشي عن حالة
الوقوف بدل إبقاء الرجلين شغالين في مكانهم". Until now `WolfStand` was the walk's own
double-support frame repeated for a second (`bake-character-motion.py`, add_stand_clip), so the
figure held a walking pose instead of standing.

What it does: reads a Mixamo Collada export of "Standing Idle" (In Place, Without Skin, 24 fps),
takes the *world* rotation change each bone undergoes in that clip, applies it to this rig's own
world rest orientation, and writes the result as the `WolfStand` clip. Only rotations are taken:
the asset keeps its own bone translations, so the floor bake, the bone lengths and the mesh are
untouched, and the hips keep the translation they already had, which keeps the clip in place.

Why world rotations rather than copying: Mixamo's skeleton and this asset's rig share bone names
but not bone rolls - the left upper arm's rest quaternion differs by about 37 degrees, the
thigh's by a half turn. Copying absolute local rotations raised the hands to shoulder height
(y +1.55 with the hips at 0.93); a per-bone local delta instead bent the elbows forward and
stretched the fingers into needles. Both were caught in a real render, not on paper. The world
delta is roll-independent, which is why it is the one used here.

Mixamo's Collada also writes its matrices row-major (translation in the last column), the
opposite of what the format asks for; reading them the other way round inverts every rotation.

    python3 scripts/bake-mixamo-stand.py \
        --dae "Standing Idle.dae" \
        --asset app/src/main/assets/character/wolf-character-walk.glb \
        --clip WolfStand
"""

import argparse
import json
import struct
import sys
import xml.etree.ElementTree as ET

import numpy as np

sys.path.insert(0, __file__.rsplit('/', 1)[0])
from glb_skin import (accessor, clip_duration, load_glb, node_world_matrices,  # noqa: E402
                      skinned_positions, trs)

NS = {'c': 'http://www.collada.org/2005/11/COLLADASchema'}


# --------------------------------------------------------------------------- Collada reading

def collada(path):
    """Hierarchy, rest locals and per-sample locals from a Mixamo Collada export."""
    root = ET.parse(path).getroot()
    scene = root.find('.//c:library_visual_scenes/c:visual_scene', NS)
    parent, rest = {}, {}

    def walk(node, ancestor=None):
        name = node.get('name') or node.get('id')
        if name:
            parent[name] = ancestor
            matrix = node.find('c:matrix', NS)
            rest[name] = (np.fromstring(matrix.text, sep=' ').reshape(4, 4)
                          if matrix is not None and matrix.text else np.eye(4))
        for child in node.findall('c:node', NS):
            walk(child, name)

    walk(scene)

    sources = {}
    for source in root.findall('.//c:library_animations//c:source', NS):
        array = source.find('c:float_array', NS)
        if array is None or not array.text:
            continue
        stride = int(source.find('c:technique_common/c:accessor', NS).get('stride', '1'))
        sources[source.get('id')] = np.fromstring(array.text, sep=' ').reshape(-1, stride)

    animated = {}
    for animation in root.findall('.//c:library_animations/c:animation', NS):
        channel = animation.find('c:channel', NS)
        if channel is None or not channel.get('target', '').endswith('/matrix'):
            continue
        bone = channel.get('target').split('/')[0]
        sampler = animation.find('c:sampler', NS)
        inputs = {item.get('semantic'): item.get('source', '').lstrip('#')
                  for item in sampler.findall('c:input', NS)}
        animated[bone] = (sources[inputs['INPUT']][:, 0],
                          sources[inputs['OUTPUT']].reshape(-1, 4, 4))
    return parent, rest, animated


def collada_world(parent, rest, animated, index):
    """World matrices at one sample; [animated] may be empty for the rest pose."""
    local = {name: (animated[name][1][index] if name in animated else rest[name])
             for name in rest}
    memo = {}

    def world(name):
        if name in memo:
            return memo[name]
        matrix = local.get(name, np.eye(4))
        ancestor = parent.get(name)
        if ancestor is not None:
            matrix = world(ancestor) @ matrix
        memo[name] = matrix
        return matrix

    return world


# --------------------------------------------------------------------------- maths

def rotation(matrix):
    """The rotation part of a 4x4, with any scale divided out."""
    r = np.asarray(matrix)[:3, :3]
    scale = float(np.linalg.norm(r[:, 0]))
    return r / scale if scale else r


def quaternion_from_rotation(r):
    """Rotation quaternion of a row-major 3x3 rotation matrix."""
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


# --------------------------------------------------------------------------- glTF writing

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


def ours_rest(gltf):
    """This rig's world rest matrix per node index, and each node's parent."""
    nodes = gltf['nodes']
    parent = {}
    for index, node in enumerate(nodes):
        for child in node.get('children', []):
            parent[child] = index
    memo = {}

    def local(index):
        node = nodes[index]
        if 'matrix' in node:
            return np.array(node['matrix']).reshape(4, 4).T
        return trs(node.get('translation', [0, 0, 0]), node.get('rotation', [0, 0, 0, 1]),
                   node.get('scale', [1, 1, 1]))

    def world(index):
        if index in memo:
            return memo[index]
        matrix = local(index) if index not in parent else world(parent[index]) @ local(index)
        memo[index] = matrix
        return matrix

    return world, parent


# --------------------------------------------------------------------------- floor

def lift_to_floor(path, clip_name, samples=24):
    """Moves the whole clip up or down so its lowest vertex over the clip touches y = 0.

    A retargeted clip does not know where this asset's floor is: the first bake put the soles
    3.6 mm under it. The shift is one constant, not a per-frame correction - the feet are planted
    for the whole stance, and a per-frame lift would make the figure bob.
    """
    gltf, data, base = load_glb(path)
    names = [animation.get('name') for animation in gltf['animations']]
    index = names.index(clip_name)
    duration = clip_duration(gltf, data, base, index)
    times = [duration * k / (samples - 1) for k in range(samples)]
    lowest = min(float(skinned_positions(gltf, data, base, t, index)[:, 1].min()) for t in times)
    if abs(lowest) < 1e-5:
        print('floor: already at %.5f, no shift' % lowest)
        return
    clip = gltf['animations'][index]
    hips = next(node for node, entry in enumerate(gltf['nodes'])
                if entry.get('name') == 'mixamorig:Hips')
    channel = next(c for c in clip['channels']
                   if c['target']['node'] == hips and c['target']['path'] == 'translation')
    parent = next(node for node, entry in enumerate(gltf['nodes'])
                  if hips in entry.get('children', []))
    parent_rotation = rotation(node_world_matrices(gltf, data, base, 0.0, index)(parent))
    local_delta = np.linalg.solve(parent_rotation, np.array([0.0, -lowest, 0.0]))
    sampler = clip['samplers'][channel['sampler']]
    values = accessor(gltf, data, base, sampler['output']).astype(np.float32)
    writer = GlbWriter(gltf, data, base)
    sampler['output'] = writer.add_accessor(values + local_delta.astype(np.float32), 5126, 'VEC3')
    writer.write(path)
    gltf2, data2, base2 = load_glb(path)
    after = min(float(skinned_positions(gltf2, data2, base2, t, index)[:, 1].min()) for t in times)
    print('floor: lowest vertex %+.4f -> %+.4f m' % (lowest, after))


# --------------------------------------------------------------------------- main

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dae', required=True)
    parser.add_argument('--asset', required=True)
    parser.add_argument('--clip', default='WolfStand')
    parser.add_argument('--out', default='')
    parser.add_argument('--mode', default='absolute', choices=['absolute', 'delta'],
                        help='absolute: this rig adopts the Collada pose in world space; '
                             'delta: only the motion the Collada bone makes is applied to this '
                             "rig's own rest pose")
    args = parser.parse_args()

    collada_parent, collada_rest, collada_anim = collada(args.dae)
    samples = len(next(iter(collada_anim.values()))[0])
    print('the Collada carries %d animated bones, %d samples at %.3f fps'
          % (len(collada_anim), samples, 1.0 / float(next(iter(collada_anim.values()))[0][1])))

    gltf, data, base = load_glb(args.asset)
    clip = next(a for a in gltf['animations'] if a.get('name') == args.clip)
    ours_world, ours_parent = ours_rest(gltf)

    rest_world = {name: rotation(collada_world(collada_parent, collada_rest, {}, 0)(name))
                  for name in collada_rest}
    # Aligns the two rigs' roots, so the Collada pose lands in this asset's own orientation.
    hips = next(index for index, node in enumerate(gltf['nodes'])
                if node.get('name') == 'mixamorig:Hips')
    align = rotation(ours_world(hips)) @ rest_world['mixamorig_Hips'].T
    node_name = {index: node.get('name', '') for index, node in enumerate(gltf['nodes'])}

    def sample_local_rotations(index):
        """Every node's local rotation at Collada sample [index], on this rig's skeleton."""
        world = collada_world(collada_parent, collada_rest, collada_anim, index)
        solved = {}

        def resolve(node_index):
            if node_index in solved:
                return solved[node_index]
            base_rotation = rotation(ours_world(node_index))
            collada_name = node_name[node_index].replace(':', '_')
            if collada_name in rest_world:
                if args.mode == 'absolute':
                    # The pose itself, not its change: this rig's rest pose is a bind pose with
                    # the arms splayed out and forward, so anchoring the idle to it would keep
                    # the figure in the bind pose for the whole clip.
                    solved[node_index] = align @ rotation(world(collada_name))
                else:
                    delta = rotation(world(collada_name)) @ rest_world[collada_name].T
                    solved[node_index] = delta @ base_rotation
            else:
                solved[node_index] = base_rotation
            return solved[node_index]

        out = {}
        for node_index in range(len(gltf['nodes'])):
            parent = ours_parent.get(node_index)
            parent_world = resolve(parent) if parent is not None else np.eye(3)
            out[node_index] = rotation(parent_world).T @ resolve(node_index)
        return out

    per_sample = [sample_local_rotations(k) for k in range(samples)]

    writer = GlbWriter(gltf, data, base)
    replaced = 0
    for channel in clip['channels']:
        node = channel['target']['node']
        if channel['target']['path'] != 'rotation':
            continue
        collada_name = node_name[node].replace(':', '_')
        if collada_name not in collada_anim:
            continue
        quaternions = np.array([quaternion_from_rotation(per_sample[k][node])
                                for k in range(samples)])
        # A quaternion and its negation are the same rotation; keep the keys continuous so the
        # renderer's slerp never takes the long way round between two samples.
        for k in range(1, len(quaternions)):
            if float(np.dot(quaternions[k], quaternions[k - 1])) < 0.0:
                quaternions[k] = -quaternions[k]
        sampler = clip['samplers'][channel['sampler']]
        sampler['input'] = writer.add_accessor(collada_anim[collada_name][0].astype(np.float32),
                                               5126, 'SCALAR', minmax=True)
        sampler['output'] = writer.add_accessor(quaternions.astype(np.float32), 5126, 'VEC4')
        replaced += 1
    print('rotation channels written: %d' % replaced)

    out = args.out or args.asset
    writer.write(out)
    lift_to_floor(out, args.clip)


if __name__ == '__main__':
    main()
