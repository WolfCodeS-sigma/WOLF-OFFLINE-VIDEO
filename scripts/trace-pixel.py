#!/usr/bin/env python3
"""Which surface of the character is under a given pixel, in a rendered frame.

A frame can only say "this patch is dark". This says what the patch is: it skins the character
at the frame's own clip time, projects every primitive with the camera the shot recorded in its
manifest, and reports the nearest triangle covering the pixel together with the primitive and
material it belongs to - or that nothing covers it, which means the pixel is looking at the
room through a hole.

  python3 scripts/trace-pixel.py CHARACTER.glb MANIFEST.json FRAME X Y [X Y ...]
"""

import json
import sys

import numpy as np

from glb_skin import accessor, load_glb, skin_matrices


def screen_of(gltf, data, base, matrices, values):
    """Every primitive's vertices as (u, v, depth) frame coordinates, with its material."""
    view = np.array(values[0:16]).reshape(4, 4).T
    projection = np.array(values[16:32]).reshape(4, 4).T
    root = np.array(values[32:48]).reshape(4, 4).T
    transform = projection @ view @ root
    layers = []
    for primitive in gltf['meshes'][0]['primitives']:
        position = accessor(gltf, data, base, primitive['attributes']['POSITION'])
        weights = accessor(gltf, data, base, primitive['attributes']['WEIGHTS_0']).astype(float)
        joints = accessor(gltf, data, base, primitive['attributes']['JOINTS_0']).astype(int)
        homogeneous = np.hstack([position, np.ones((len(position), 1))])
        skinned = np.zeros((len(position), 4))
        for k in range(4):
            skinned += weights[:, k:k + 1] * np.einsum('nij,nj->ni', matrices[joints[:, k]], homogeneous)
        clip = (transform @ skinned.T).T
        depth = clip[:, 3]
        ndc = clip[:, :3] / depth[:, None]
        u = (ndc[:, 0] + 1.0) / 2.0
        v = (1.0 - ndc[:, 1]) / 2.0
        triangles = accessor(gltf, data, base, primitive['indices']).reshape(-1, 3).astype(np.int64)
        material = gltf['materials'][primitive['material']].get('name', '?')
        layers.append((material, np.stack([u, v, depth], axis=1), triangles))
    return layers


def main():
    glb_path, manifest_path = sys.argv[1], sys.argv[2]
    frame = int(sys.argv[3])
    pixels = [(float(sys.argv[i]), float(sys.argv[i + 1])) for i in range(4, len(sys.argv) - 1, 2)]
    gltf, data, base = load_glb(glb_path)
    manifest = json.load(open(manifest_path, encoding='utf-8'))
    values = manifest['character_frame_matrices'][frame]
    motion = manifest.get('character_motion') or []
    seconds = float(motion[frame][1]) if motion else frame / manifest.get('fps', 24)
    width, height = manifest['width'], manifest['height']
    print('frame %d at clip %.3f s, %dx%d' % (frame, seconds, width, height))
    layers = screen_of(gltf, data, base, skin_matrices(gltf, data, base, seconds), values)

    for x, y in pixels:
        u, v = x / width, y / height
        hits = []
        for material, screen, triangles in layers:
            for triangle in triangles:
                a, b, c = screen[triangle[0]], screen[triangle[1]], screen[triangle[2]]
                if (min(a[0], b[0], c[0]) > u or max(a[0], b[0], c[0]) < u or
                        min(a[1], b[1], c[1]) > v or max(a[1], b[1], c[1]) < v):
                    continue
                denominator = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1])
                if abs(denominator) < 1e-12:
                    continue
                l1 = ((b[1] - c[1]) * (u - c[0]) + (c[0] - b[0]) * (v - c[1])) / denominator
                l2 = ((c[1] - a[1]) * (u - c[0]) + (a[0] - c[0]) * (v - c[1])) / denominator
                l3 = 1.0 - l1 - l2
                if l1 < -1e-6 or l2 < -1e-6 or l3 < -1e-6:
                    continue
                hits.append((l1 * a[2] + l2 * b[2] + l3 * c[2], material))
        if not hits:
            print('  (%4d,%4d) no triangle covers it: the pixel is looking at the room' % (x, y))
            continue
        hits.sort()
        print('  (%4d,%4d) nearest %s at %.4f  (%d hit(s): %s)'
              % (x, y, hits[0][1], hits[0][0], len(hits),
                 ', '.join('%s@%.3f' % (m, d) for d, m in hits[:4])))


if __name__ == '__main__':
    main()
