#!/usr/bin/env python3
"""Average the normals of the character's coincident seam vertices.

The shirt is two panels split along the sides and the shoulders. The split duplicates the
vertices - same position, a different normal - and at the seam the normal points into the
body, so that strip of cloth is shaded as if it faced away from the light. That is the dark
line at the collar and the shoulder. It is not a shadow: raising the key's shadow bias to a
six-centimetre normal bias changed the frame by nothing at all (run 50543084621 against
50540146226, identical mean, spread and torso colour).

Welding the normals of coincident vertices makes the seam a smooth one. Positions, weights,
uvs and triangles are untouched; only the NORMAL accessors are rewritten.

  python3 scripts/weld-garment-normals.py [app/src/main/assets/character/wolf-character-walk.glb]
"""

import json
import struct
import sys

import numpy as np

from glb_skin import accessor, load_glb

JSON_CHUNK = 0x4E4F534A


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else 'app/src/main/assets/character/wolf-character-walk.glb'
    gltf, data, base = load_glb(path)
    welded = 0
    for primitive_index, primitive in enumerate(gltf['meshes'][0]['primitives']):
        name = gltf['materials'][primitive['material']].get('name', '?')
        if 'garment' not in name:
            continue
        position = accessor(gltf, data, base, primitive['attributes']['POSITION'])
        normals = accessor(gltf, data, base, primitive['attributes']['NORMAL']).astype(float)
        groups = {}
        for index, point in enumerate(position):
            groups.setdefault(tuple(np.round(point, 4)), []).append(index)
        updated = normals.copy()
        shared = 0
        for indices in groups.values():
            if len(indices) < 2:
                continue
            average = normals[indices].mean(axis=0)
            length = float(np.linalg.norm(average))
            if length < 1e-6:
                continue
            updated[indices] = average / length
            shared += len(indices)
        accessor_index = primitive['attributes']['NORMAL']
        view = gltf['bufferViews'][gltf['accessors'][accessor_index]['bufferView']]
        start = base + view.get('byteOffset', 0) + gltf['accessors'][accessor_index].get('byteOffset', 0)
        out = bytearray(data)
        payload = updated.astype('<f4').tobytes()
        out[start:start + len(payload)] = payload
        data = bytes(out)
        print('%s: %d vertices on shared positions re-normalled (%d of %d)'
              % (name, shared, shared, len(position)))
        welded += shared
    if welded == 0:
        print('nothing welded: the garment materials carry no shared positions')
        return
    open(path, 'wb').write(data)
    print('wrote %s' % path)


if __name__ == '__main__':
    main()
