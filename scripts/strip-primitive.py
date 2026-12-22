#!/usr/bin/env python3
"""Copy a GLB with every primitive of one material dropped. Diagnostic only."""

import json
import struct
import sys

JSON_CHUNK = 0x4E4F534A


def read(path):
    data = open(path, 'rb').read()
    length = struct.unpack('<I', data[12:16])[0]
    return json.loads(data[20:20 + length]), data[20 + length + 8:]


def write(path, gltf, binary):
    payload = json.dumps(gltf, separators=(',', ':')).encode('utf-8')
    payload += b' ' * ((4 - len(payload) % 4) % 4)
    body = struct.pack('<II', len(payload), JSON_CHUNK) + payload
    binary = bytes(binary) + b'\x00' * ((4 - len(binary) % 4) % 4)
    body += struct.pack('<II', len(binary), 0x004E4942) + binary
    open(path, 'wb').write(struct.pack('<III', 0x46546C67, 2, 12 + len(body)) + body)


def main():
    source, target, material = sys.argv[1], sys.argv[2], sys.argv[3]
    gltf, binary = read(source)
    keep = [p for p in gltf['meshes'][0]['primitives']
            if gltf['materials'][p['material']].get('name') != material]
    print('keeping %d of %d primitives, dropping %s'
          % (len(keep), len(gltf['meshes'][0]['primitives']), material))
    gltf['meshes'][0]['primitives'] = keep
    write(target, gltf, binary)


if __name__ == '__main__':
    main()
