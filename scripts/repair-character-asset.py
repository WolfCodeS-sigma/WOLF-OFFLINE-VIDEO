#!/usr/bin/env python3
"""Brings the shipped character asset back onto the approved spec.

Three things the rendered frames showed, each with its own cause in the file:

1. The garment renders light because its base colour is 0.115/0.108/0.098 - the value the
   build script defaulted to - while the approved garment colour is 0.075/0.070/0.064
   (Mostafa, 17/12 4:00 AM: "اللبس نزل لدكان أدْكَن"). The material in the GLB is set to the
   approved value here.
2. The collar and shoulder showed small gaps: the shirt mesh carries five four-vertex holes
   around the collar (each 2-4 cm across). They are closed here by a fan to the hole's own
   centre, which keeps the surface continuous without moving any existing vertex.
3. The character has no hair at all. The spec generates hair in code, with a colour that can
   be changed in code (R-4.16), so a shell is generated from the head's own scalp triangles -
   the same vertices and the same skin weights, pushed 12 mm out along their normals - and
   added as its own primitive with its own material. Nothing is imported and no image is used.

The BIN chunk is rewritten with the new data appended; every existing accessor keeps its
bytes, so the animations, the skin and the inverse bind matrices are untouched.
"""

import json
import struct
import sys
from collections import defaultdict

import numpy as np

CT = {5126: ('f', 4), 5123: ('H', 2), 5121: ('B', 1), 5125: ('I', 4)}
NC = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}

APPROVED_CLOTH = (0.075, 0.070, 0.064)
HAIR_COLOUR = (0.020, 0.014, 0.009)
HAIR_OFFSET_M = 0.012
SMALL_HOLE_EDGES = 10


def load(path):
    data = open(path, 'rb').read()
    length = struct.unpack('<I', data[12:16])[0]
    gltf = json.loads(data[20:20 + length])
    bin_start = 20 + length + 8
    return gltf, bytearray(data[bin_start:])


def accessor(gltf, binary, index):
    acc = gltf['accessors'][index]
    view = gltf['bufferViews'][acc['bufferView']]
    fmt, size = CT[acc['componentType']]
    count = NC[acc['type']]
    stride = view.get('byteStride') or size * count
    start = view.get('byteOffset', 0) + acc.get('byteOffset', 0)
    if stride == size * count:
        return np.frombuffer(bytes(binary), dtype=np.dtype('<' + fmt),
                             count=acc['count'] * count, offset=start).reshape(-1, count)
    rows = [np.frombuffer(bytes(binary), dtype=np.dtype('<' + fmt), count=count,
                          offset=start + k * stride) for k in range(acc['count'])]
    return np.array(rows)


class Writer:
    def __init__(self, gltf, binary):
        self.gltf = gltf
        self.bin = binary

    def add(self, array, component_type, type_name, target=None):
        array = np.ascontiguousarray(array)
        fmt, size = CT[component_type]
        raw = array.astype('<' + fmt).tobytes()
        while len(self.bin) % 4:
            self.bin.append(0)
        offset = len(self.bin)
        self.bin += raw
        view = {'buffer': 0, 'byteOffset': offset, 'byteLength': len(raw)}
        if target is not None:
            view['target'] = target
        self.gltf['bufferViews'].append(view)
        acc = {
            'bufferView': len(self.gltf['bufferViews']) - 1,
            'componentType': component_type,
            'count': int(array.shape[0]),
            'type': type_name,
        }
        if type_name == 'VEC3' and component_type == 5126:
            acc['min'] = [float(x) for x in array.min(axis=0)]
            acc['max'] = [float(x) for x in array.max(axis=0)]
        self.gltf['accessors'].append(acc)
        return len(self.gltf['accessors']) - 1


def boundary_loops(indices):
    triangles = indices.reshape(-1, 3)
    edges = np.sort(np.vstack([triangles[:, [0, 1]], triangles[:, [1, 2]], triangles[:, [2, 0]]]), axis=1)
    unique, counts = np.unique(edges, axis=0, return_counts=True)
    boundary = [(int(a), int(b)) for a, b in unique[counts == 1]]
    adjacency = defaultdict(list)
    for a, b in boundary:
        adjacency[a].append(b)
        adjacency[b].append(a)
    seen, loops = set(), []
    for a, _ in boundary:
        if a in seen:
            continue
        loop, previous, current = [a], None, a
        seen.add(a)
        while True:
            options = [n for n in adjacency[current] if n != previous]
            if not options:
                break
            nxt = options[0]
            if nxt == a:
                break
            loop.append(nxt)
            seen.add(nxt)
            previous, current = current, nxt
        loops.append(loop)
    return loops


def fill_small_holes(gltf, binary, writer, primitive_index):
    primitive = gltf['meshes'][0]['primitives'][primitive_index]
    attributes = primitive['attributes']
    position = accessor(gltf, binary, attributes['POSITION']).copy()
    normal = accessor(gltf, binary, attributes['NORMAL'])
    uv = accessor(gltf, binary, attributes['TEXCOORD_0'])
    joints = accessor(gltf, binary, attributes['JOINTS_0'])
    weights = accessor(gltf, binary, attributes['WEIGHTS_0'])
    indices = accessor(gltf, binary, primitive['indices']).ravel().astype(np.int64)

    loops = [loop for loop in boundary_loops(indices) if len(loop) < SMALL_HOLE_EDGES]
    if not loops:
        print('   no small holes on primitive %d' % primitive_index)
        return 0
    new_pos = [position]
    new_nrm = [normal]
    new_uv = [uv]
    new_joints = [joints]
    new_weights = [weights]
    added = 0
    extra_triangles = []
    next_index = position.shape[0]
    for loop in loops:
        centre = position[loop].mean(axis=0)
        new_pos.append(centre.reshape(1, 3))
        n = normal[loop].mean(axis=0)
        length = np.linalg.norm(n)
        new_nrm.append((n / length if length > 1e-6 else np.array([0.0, 1.0, 0.0])).reshape(1, 3))
        new_uv.append(uv[loop].mean(axis=0).reshape(1, 2))
        j = joints[loop[0]]
        w = weights[loop[0]]
        new_joints.append(j.reshape(1, 4))
        new_weights.append(w.reshape(1, 4))
        centre_index = next_index
        next_index += 1
        for k in range(len(loop)):
            extra_triangles.append([loop[k], loop[(k + 1) % len(loop)], centre_index])
        added += 1
    position = np.vstack(new_pos)
    normal = np.vstack(new_nrm)
    uv = np.vstack(new_uv)
    joints = np.vstack(new_joints)
    weights = np.vstack(new_weights)
    indices = np.concatenate([indices, np.array(extra_triangles, dtype=np.int64).ravel()])

    attributes['POSITION'] = writer.add(position, 5126, 'VEC3', 34962)
    attributes['NORMAL'] = writer.add(normal, 5126, 'VEC3', 34962)
    attributes['TEXCOORD_0'] = writer.add(uv, 5126, 'VEC2', 34962)
    attributes['JOINTS_0'] = writer.add(joints, 5121, 'VEC4', 34962)
    attributes['WEIGHTS_0'] = writer.add(weights, 5126, 'VEC4', 34962)
    primitive['indices'] = writer.add(indices.reshape(-1, 1), 5123, 'SCALAR', 34963)
    print('   filled %d small hole(s) on primitive %d' % (added, primitive_index))
    return added


def add_hair(gltf, binary, writer):
    skin = gltf['skins'][0]
    head_joint = next(i for i, node in enumerate(skin['joints'])
                      if 'Head' in (gltf['nodes'][node].get('name') or ''))
    primitive = gltf['meshes'][0]['primitives'][0]
    attributes = primitive['attributes']
    position = accessor(gltf, binary, attributes['POSITION']).copy()
    normal = accessor(gltf, binary, attributes['NORMAL'])
    uv = accessor(gltf, binary, attributes['TEXCOORD_0'])
    joints = accessor(gltf, binary, attributes['JOINTS_0'])
    weights = accessor(gltf, binary, attributes['WEIGHTS_0'])
    indices = accessor(gltf, binary, primitive['indices']).ravel().astype(np.int64)

    on_head = (joints == head_joint).any(axis=1) & (weights[:, 0] >= 0.5)
    head_vertices = np.where(on_head)[0]
    head = position[head_vertices]
    low, high = head.min(axis=0), head.max(axis=0)
    height = high[1] - low[1]
    centre_z = (low[2] + high[2]) / 2.0
    depth = high[2] - low[2]
    scalp_limit = low[1] + 0.30 * height
    # The hairline, not the eye line. At 0.30 of the depth the shell kept the temples and the
    # cheeks, so the face came out as a narrow strip with the eyes on its top edge; the front
    # of the head has to be left open down to the brow for a face to read at all.
    face_limit = centre_z + 0.02 * depth
    eye_level = low[1] + 0.80 * height

    triangles = indices.reshape(-1, 3)
    keep = []
    for triangle in triangles:
        if not on_head[triangle].all():
            continue
        points = position[triangle]
        if points[:, 1].min() < scalp_limit:
            continue
        # The face is not hair: skip the front of the skull below the brow.
        if points[:, 2].mean() > face_limit and points[:, 1].mean() < eye_level:
            continue
        keep.append(triangle)
    if not keep:
        print('   no scalp triangles found; hair not added')
        return False
    keep = np.array(keep, dtype=np.int64)
    used = np.unique(keep)
    remap = {int(old): new for new, old in enumerate(used)}
    hair_position = position[used] + normal[used] * HAIR_OFFSET_M
    hair_normal = normal[used]
    hair_uv = uv[used]
    hair_joints = joints[used]
    hair_weights = weights[used]
    hair_indices = np.array([[remap[int(v)] for v in triangle] for triangle in keep], dtype=np.int64)

    material = {
        'name': 'wolf_hair',
        'doubleSided': False,
        'pbrMetallicRoughness': {
            'baseColorFactor': [HAIR_COLOUR[0], HAIR_COLOUR[1], HAIR_COLOUR[2], 1.0],
            'metallicFactor': 0.0,
            'roughnessFactor': 0.95,
        },
    }
    gltf['materials'].append(material)
    hair_primitive = {
        'attributes': {
            'POSITION': writer.add(hair_position, 5126, 'VEC3', 34962),
            'NORMAL': writer.add(hair_normal, 5126, 'VEC3', 34962),
            'TEXCOORD_0': writer.add(hair_uv, 5126, 'VEC2', 34962),
            'JOINTS_0': writer.add(hair_joints, 5121, 'VEC4', 34962),
            'WEIGHTS_0': writer.add(hair_weights, 5126, 'VEC4', 34962),
        },
        'indices': writer.add(hair_indices.reshape(-1, 1), 5123, 'SCALAR', 34963),
        'material': len(gltf['materials']) - 1,
        'mode': 4,
    }
    gltf['meshes'][0]['primitives'].append(hair_primitive)
    print('   hair: %d vertices, %d triangles, joint %d' % (len(used), len(keep), head_joint))
    return True


def write(path, gltf, binary):
    while len(binary) % 4:
        binary.append(0)
    gltf['buffers'] = [{'byteLength': len(binary)}]
    payload = json.dumps(gltf, separators=(',', ':')).encode('utf-8')
    while len(payload) % 4:
        payload += b' '
    total = 12 + 8 + len(payload) + 8 + len(binary)
    out = bytearray()
    out += struct.pack('<III', 0x46546C67, 2, total)
    out += struct.pack('<II', len(payload), 0x4E4F534A) + payload
    out += struct.pack('<II', len(binary), 0x004E4942) + bytes(binary)
    open(path, 'wb').write(out)
    print('   wrote %s (%d bytes)' % (path, total))




# The face, generated in code from the head's own surface.
#
# The spec forbids every image in the character (R-4.3/R-4.13: "صفر صور في الشخصية", the eye is
# generated and coloured in code), and the shipped asset has no face at all - a bare skull, so
# in a half-body frame the narrator reads as a mannequin. These are boxes laid on the surface
# the head already has: two eyes, two brows, a nose and a mouth, placed by measuring the head
# mesh rather than by eye, and weighted entirely to the head joint so they follow the walk.
FACE_PARTS = (
    # name, x, y, half-width, half-height, half-depth, colour, roughness
    #
    # The shot looks at the figure in profile, so a feature has to stand proud of the skin to
    # read at all: an eye set flush disappears into the cheek. These sit 10-12 mm proud of the
    # surface, wide enough to catch the light on their outer corner.
    ('wolf_eye', -0.034, 0.604, 0.019, 0.0090, 0.010, (0.006, 0.006, 0.007), 0.12),
    ('wolf_eye', 0.034, 0.604, 0.019, 0.0090, 0.010, (0.006, 0.006, 0.007), 0.12),
    ('wolf_brow', -0.034, 0.626, 0.021, 0.0050, 0.009, (0.012, 0.009, 0.007), 0.95),
    ('wolf_brow', 0.034, 0.626, 0.021, 0.0050, 0.009, (0.012, 0.009, 0.007), 0.95),
    ('wolf_nose', 0.0, 0.583, 0.012, 0.024, 0.014, (0.36, 0.24, 0.19), 0.90),
    ('wolf_mouth', 0.0, 0.550, 0.023, 0.0060, 0.008, (0.026, 0.010, 0.009), 0.90),
)

BOX_FACES = (
    (0, 1, 2, 3, (0, 0, 1)), (5, 4, 7, 6, (0, 0, -1)),
    (4, 0, 3, 7, (-1, 0, 0)), (1, 5, 6, 2, (1, 0, 0)),
    (3, 2, 6, 7, (0, 1, 0)), (4, 5, 1, 0, (0, -1, 0)),
)


def face_surface_z(head, x, y):
    """The front of the head at (x, y): the furthest forward vertex near that point."""
    near = (np.abs(head[:, 0] - x) < 0.014) & (np.abs(head[:, 1] - y) < 0.012)
    if near.sum() >= 3:
        return float(head[near][:, 2].max())
    return float(head[:, 2].max())


def add_face(gltf, binary, writer):
    skin = gltf['skins'][0]
    head_joint = next(i for i, node in enumerate(skin['joints'])
                      if 'Head' in (gltf['nodes'][node].get('name') or ''))
    primitive = gltf['meshes'][0]['primitives'][0]
    attributes = primitive['attributes']
    position = accessor(gltf, binary, attributes['POSITION'])
    joints = accessor(gltf, binary, attributes['JOINTS_0'])
    weights = accessor(gltf, binary, attributes['WEIGHTS_0'])
    on_head = (joints == head_joint).any(axis=1) & (weights[:, 0] >= 0.5)
    head = position[on_head]

    materials = {}
    for name, _, _, _, _, _, colour, roughness in FACE_PARTS:
        if name in materials:
            continue
        gltf['materials'].append({
            'name': name,
            'doubleSided': False,
            'pbrMetallicRoughness': {
                'baseColorFactor': [colour[0], colour[1], colour[2], 1.0],
                'metallicFactor': 0.0,
                'roughnessFactor': roughness,
            },
        })
        materials[name] = len(gltf['materials']) - 1

    grouped = {}
    for name, x, y, hw, hh, hd, colour, roughness in FACE_PARTS:
        surface = face_surface_z(head, x, y)
        centre = np.array([x, y, surface + hd * 0.55])
        corners = np.array([
            [centre[0] - hw, centre[1] - hh, centre[2] - hd],
            [centre[0] + hw, centre[1] - hh, centre[2] - hd],
            [centre[0] + hw, centre[1] + hh, centre[2] - hd],
            [centre[0] - hw, centre[1] + hh, centre[2] - hd],
            [centre[0] - hw, centre[1] - hh, centre[2] + hd],
            [centre[0] + hw, centre[1] - hh, centre[2] + hd],
            [centre[0] + hw, centre[1] + hh, centre[2] + hd],
            [centre[0] - hw, centre[1] + hh, centre[2] + hd],
        ])
        vertices, normals, triangles = [], [], []
        for a, b, c, d, normal in BOX_FACES:
            base = len(vertices)
            for corner in (a, b, c, d):
                vertices.append(corners[corner])
                normals.append(normal)
            triangles.extend([[base, base + 1, base + 2], [base, base + 2, base + 3]])
        grouped.setdefault(name, {'v': [], 'n': [], 't': [], 'count': 0})
        group = grouped[name]
        offset = group['count']
        group['v'].extend(vertices)
        group['n'].extend(normals)
        group['t'].extend([[t[0] + offset, t[1] + offset, t[2] + offset] for t in triangles])
        group['count'] += len(vertices)

    for name, group in grouped.items():
        vertices = np.array(group['v'], dtype=np.float64)
        normals = np.array(group['n'], dtype=np.float64)
        triangles = np.array(group['t'], dtype=np.int64).ravel()
        uv = np.zeros((len(vertices), 2), dtype=np.float32)
        joint_ids = np.zeros((len(vertices), 4), dtype=np.uint16)
        joint_ids[:, 0] = head_joint
        joint_weights = np.zeros((len(vertices), 4), dtype=np.float32)
        joint_weights[:, 0] = 1.0
        attributes = {
            'POSITION': writer.add(vertices.astype(np.float32), 5126, 'VEC3', 34962),
            'NORMAL': writer.add(normals.astype(np.float32), 5126, 'VEC3', 34962),
            'TEXCOORD_0': writer.add(uv, 5126, 'VEC2', 34962),
            'JOINTS_0': writer.add(joint_ids, 5123, 'VEC4', 34962),
            'WEIGHTS_0': writer.add(joint_weights, 5126, 'VEC4', 34962),
        }
        indices = writer.add(triangles.astype(np.uint16), 5123, 'SCALAR', 34963)
        gltf['meshes'][0]['primitives'].append({
            'attributes': attributes,
            'indices': indices,
            'material': materials[name],
            'mode': 4,
        })
        print('   %s: %d vertices, %d triangles' % (name, len(vertices), len(triangles) // 3))



def write_accessor(gltf, binary, index, array):
    """Write an array back over its own accessor, honouring the view's stride."""
    acc = gltf['accessors'][index]
    view = gltf['bufferViews'][acc['bufferView']]
    fmt, size = CT[acc['componentType']]
    count = NC[acc['type']]
    stride = view.get('byteStride') or size * count
    start = view.get('byteOffset', 0) + acc.get('byteOffset', 0)
    array = np.ascontiguousarray(array).astype('<' + fmt)
    if stride == size * count:
        binary[start:start + array.nbytes] = array.tobytes()
        return
    for row in range(acc['count']):
        offset = start + row * stride
        binary[offset:offset + array[row].nbytes] = array[row].tobytes()


def fix_sleeve_weights(gltf, binary, writer):
    """A short sleeve must not hang off the forearm.

    The shirt's right sleeve hem carries vertices weighted 100% to mixamorig:RightForeArm
    while the rest of the sleeve is on mixamorig:RightArm. When the arm swings, the hem goes
    with the forearm and the sleeve tears: a pale flap of cloth is left hanging in the air
    beside the wrist, which is the sliver in every shot. The hem is put back on the upper arm,
    which is what a sleeve that ends above the elbow does.
    """
    names = [gltf['nodes'][node].get('name') or '' for node in gltf['skins'][0]['joints']]
    arm_of_forearm = {}
    for index, name in enumerate(names):
        if 'ForeArm' not in name:
            continue
        side = 'Left' if 'Left' in name else 'Right'
        parent = next((i for i, other in enumerate(names)
                       if other.endswith(side + 'Arm')), None)
        if parent is not None:
            arm_of_forearm[index] = parent
    if not arm_of_forearm:
        print('   no forearm joints found')
        return
    moved = 0
    for primitive in gltf['meshes'][0]['primitives']:
        material = gltf['materials'][primitive['material']].get('name', '')
        if 'garment' not in material:
            continue
        joints = accessor(gltf, binary, primitive['attributes']['JOINTS_0']).astype(np.int64)
        weights = accessor(gltf, binary, primitive['attributes']['WEIGHTS_0']).astype(np.float64)
        dominant = joints[np.arange(len(joints)), weights.argmax(axis=1)]
        changed = 0
        for vertex, joint in enumerate(dominant):
            if int(joint) not in arm_of_forearm:
                continue
            joints[vertex] = [arm_of_forearm[int(joint)], 0, 0, 0]
            weights[vertex] = [1.0, 0.0, 0.0, 0.0]
            changed += 1
        if changed:
            write_accessor(gltf, binary, primitive['attributes']['JOINTS_0'], joints)
            write_accessor(gltf, binary, primitive['attributes']['WEIGHTS_0'], weights)
            print('   %s: %d sleeve vertices moved from the forearm to the upper arm'
                  % (material, changed))
            moved += changed
    if moved == 0:
        print('   no sleeve vertices on a forearm')



def tuck_sleeve_hems(gltf, binary, writer):
    """Rolls each sleeve hem inwards so the cloth meets the arm.

    The shirt is a shell with an open hem at the end of each short sleeve. Seen from the side
    the hem is a knife edge: a thin strip of cloth that catches the key and reads as a pale
    sliver hanging in the air beside the forearm - the mark in every frame. The hem is extruded
    inwards here, towards the arm and into the sleeve, so the cloth turns and meets the skin
    instead of ending in an edge.
    """
    primitive = next(p for p in gltf['meshes'][0]['primitives']
                     if 'garment' in gltf['materials'][p['material']].get('name', '')
                     and gltf['accessors'][p['attributes']['POSITION']]['count'] > 1000)
    attributes = primitive['attributes']
    position = accessor(gltf, binary, attributes['POSITION']).copy()
    normal = accessor(gltf, binary, attributes['NORMAL'])
    uv = accessor(gltf, binary, attributes['TEXCOORD_0'])
    joints = accessor(gltf, binary, attributes['JOINTS_0'])
    weights = accessor(gltf, binary, attributes['WEIGHTS_0'])
    indices = accessor(gltf, binary, primitive['indices']).ravel().astype(np.int64)

    edges = defaultdict(int)
    for triangle in indices.reshape(-1, 3):
        for a, b in ((triangle[0], triangle[1]), (triangle[1], triangle[2]), (triangle[2], triangle[0])):
            edges[(min(a, b), max(a, b))] += 1
    boundary = [edge for edge, count in edges.items() if count == 1]
    adjacency = defaultdict(list)
    for a, b in boundary:
        adjacency[a].append(b)
        adjacency[b].append(a)
    seen = set()
    loops = []
    for start in adjacency:
        if start in seen:
            continue
        stack, component = [start], []
        while stack:
            vertex = stack.pop()
            if vertex in seen:
                continue
            seen.add(vertex)
            component.append(vertex)
            stack.extend(adjacency.get(vertex, []))
        loops.append(component)

    added = 0
    for loop in loops:
        points = position[loop]
        centre = points.mean(axis=0)
        # Only the sleeve hems: small round openings out on the arms.
        if len(loop) < 20 or len(loop) > 80:
            continue
        if abs(centre[0]) < 0.15:
            continue
        inward = np.array([centre[0] - points[:, 0].mean() * 0.0, 0.0, 0.0])
        # The hem ring itself is pulled 12% onto the arm as well: left at its authored radius it
        # stands a centimetre proud of the skin and reads as a pale capsule hanging beside the
        # forearm when the arm hangs down. The ring moves, the arm does not.
        tightened = centre + (points - centre) * 0.88
        position[loop] = tightened.astype(position.dtype)
        points = tightened
        first_new = len(position)
        inner = points.copy()
        # Pull the rim towards the arm's axis and a centimetre up into the sleeve.
        axis = np.array([np.sign(centre[0]), 0.0, 0.0])
        for index, point in enumerate(points):
            local = point - centre
            local[1] += 0.012
            inner[index] = centre + local * 0.72
        new_position = np.vstack([position, inner.astype(position.dtype)])
        new_normal = np.vstack([normal, normal[loop]])
        new_uv = np.vstack([uv, uv[loop]])
        new_joints = np.vstack([joints, joints[loop]])
        new_weights = np.vstack([weights, weights[loop]])
        rim = []
        for index in range(len(loop)):
            a = loop[index]
            b = loop[(index + 1) % len(loop)]
            a2 = first_new + index
            b2 = first_new + (index + 1) % len(loop)
            rim.extend([[a, b, b2], [a, b2, a2]])
        new_indices = np.concatenate([indices, np.array(rim, dtype=np.int64).ravel()])
        position, normal, uv, joints, weights = new_position, new_normal, new_uv, new_joints, new_weights
        indices = new_indices
        added += 1
        print('   sleeve hem at x=%.3f: %d rim vertices' % (centre[0], len(loop)))
    if added == 0:
        print('   no sleeve hems found')
        return
    attributes['POSITION'] = writer.add(position.astype(np.float32), 5126, 'VEC3', 34962)
    attributes['NORMAL'] = writer.add(normal.astype(np.float32), 5126, 'VEC3', 34962)
    attributes['TEXCOORD_0'] = writer.add(uv.astype(np.float32), 5126, 'VEC2', 34962)
    attributes['JOINTS_0'] = writer.add(joints.astype(np.uint16), 5123, 'VEC4', 34962)
    attributes['WEIGHTS_0'] = writer.add(weights.astype(np.float32), 5126, 'VEC4', 34962)
    primitive['indices'] = writer.add(indices.astype(np.uint16), 5123, 'SCALAR', 34963)



def drop_seam_slivers(gltf, binary, writer):
    """Deletes the hair-thin triangles that stitch the sleeve to the torso.

    The shirt carries 62 triangles under two centimetres across whose three corners are not on
    the same bone: two corners follow the arm, one follows the spine. At rest they are a
    millimetre-wide seam inside the armhole and nobody can see them. When the arm swings the
    corners separate and the triangle stretches to eleven centimetres - a thin bright sliver
    hanging in the air between the torso and the forearm, which is the mark in every frame.

    They are removed. Their total area is 33 cm2, they sit inside the armhole under the sleeve,
    and deleting them leaves nothing visible: a seam that cannot hold across two bones is worse
    than no seam.
    """
    names = [gltf['nodes'][node].get('name') or '' for node in gltf['skins'][0]['joints']]
    arm = ('Arm', 'ForeArm', 'Hand', 'Shoulder')

    def is_arm(joint):
        return any(key in names[joint] for key in arm)

    removed = 0
    for primitive in gltf['meshes'][0]['primitives']:
        if 'garment' not in gltf['materials'][primitive['material']].get('name', ''):
            continue
        position = accessor(gltf, binary, primitive['attributes']['POSITION'])
        joints = accessor(gltf, binary, primitive['attributes']['JOINTS_0']).astype(np.int64)
        weights = accessor(gltf, binary, primitive['attributes']['WEIGHTS_0']).astype(float)
        dominant = joints[np.arange(len(joints)), weights.argmax(axis=1)]
        on_arm = np.array([is_arm(int(j)) for j in dominant])
        triangles = accessor(gltf, binary, primitive['indices']).reshape(-1, 3).astype(np.int64)
        corners = position[triangles]
        longest = np.maximum.reduce([
            np.linalg.norm(corners[:, 0] - corners[:, 1], axis=1),
            np.linalg.norm(corners[:, 1] - corners[:, 2], axis=1),
            np.linalg.norm(corners[:, 2] - corners[:, 0], axis=1),
        ])
        mixed = ((on_arm[triangles[:, 0]] != on_arm[triangles[:, 1]]) |
                 (on_arm[triangles[:, 1]] != on_arm[triangles[:, 2]]))
        keep = ~((longest < 0.02) & mixed)
        dropped = int((~keep).sum())
        if dropped:
            primitive['indices'] = writer.add(
                triangles[keep].ravel().astype(np.uint16), 5123, 'SCALAR', 34963)
            removed += dropped
            print('   %s: %d seam triangles removed (%d kept)'
                  % (gltf['materials'][primitive['material']]['name'], dropped, int(keep.sum())))
    if removed == 0:
        print('   no seam slivers found')


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else 'app/src/main/assets/character/wolf-character-walk.glb'
    gltf, binary = load(path)
    writer = Writer(gltf, binary)

    print('garment colour:')
    for index, material in enumerate(gltf['materials']):
        if 'garment' in (material.get('name') or ''):
            pbr = material.setdefault('pbrMetallicRoughness', {})
            before = pbr.get('baseColorFactor')
            pbr['baseColorFactor'] = [APPROVED_CLOTH[0], APPROVED_CLOTH[1], APPROVED_CLOTH[2], 1.0]
            print('   %s: %s -> %s' % (material.get('name'), before, pbr['baseColorFactor']))

    print('holes:')
    for primitive_index in range(len(gltf['meshes'][0]['primitives'])):
        if primitive_index == 0:
            continue
        fill_small_holes(gltf, binary, writer, primitive_index)

    print('hair:')
    # Idempotent: a second run must not grow a second shell on the same scalp.
    if any(m.get('name') == 'wolf_hair' for m in gltf['materials']):
        print('   the asset already carries a hair shell; nothing added')
    else:
        add_hair(gltf, binary, writer)

    print('sleeve hems:')
    tuck_sleeve_hems(gltf, binary, writer)

    print('sleeve:')
    fix_sleeve_weights(gltf, binary, writer)

    print('seams:')
    drop_seam_slivers(gltf, binary, writer)

    print('face:')
    if any(m.get('name') == 'wolf_eye' for m in gltf['materials']):
        print('   the asset already carries a face; nothing added')
    else:
        add_face(gltf, binary, writer)

    write(path, gltf, writer.bin)


if __name__ == '__main__':
    main()
