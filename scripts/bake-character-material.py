#!/usr/bin/env python3
"""Bake the character's material recipe into the GLB it ships in.

The figure's colours used to be applied at runtime: a MaterialInstance of our own was
swapped onto every glTF primitive with RenderableManager.setMaterialInstanceAt. On this
Filament build (1.56.0, OpenGL backend, Android 12 emulator) that call corrupts the shared
renderable component store: a box renderable built minutes earlier reads back its primitive
count as freed-memory fill (1717960705 = 0x66666661), and the first frame then dies inside
the render pass. See docs/ROADMAP.md RM-7.

The fix is to stop overriding glTF materials at runtime and grade the asset instead. glTF
multiplies a material's baseColorTexture by its baseColorFactor, so one number per material
sets the albedo without touching a single texel:

  Human.high-poly     the body and face, a pale beige texture (sRGB mean 155 = linear 0.33).
                      Factor (0.55, 0.45, 0.38) lands it near linear 0.18/0.15/0.13, which
                      is skin in a dark room instead of a white solid. Roughness goes to
                      0.85 because the 0.70 sheen read as a white gloss over the hue.
  Human.eyebrow001    already near black in its texture (sRGB mean 2.5); roughness only.
  wolf_skin           already carries (0.30, 0.20, 0.155) as a factor; untouched.
  wolf_garment*       the shirt and trousers shipped at (0.115, 0.108, 0.098) while the
                      approved cloth colour is (0.075, 0.070, 0.064), which is why the figure
                      read as light grey in the frames. Set here so a rebuild cannot put it
                      back; the builder's own default carries the same number.
  Main, Main_Light    the wolf entity's hide. It shipped metallic 0.40 at roughness 0.42, and
                      at that metal the animal rendered as a polished grey block - the fur was
                      never a surface, only a colour. Metallic 0 and roughness 0.90 make it a
                      matte hide. Its hue is left exactly as it shipped: the wolf's colour is
                      Mostafa's decision, not this script's.

Run from the repository root:

  python3 scripts/bake-character-material.py

It rewrites app/src/main/assets/character/wolf-character-walk.glb in place and prints what
it changed. It is idempotent: a second run reports no change. Only the JSON chunk is
rewritten; the binary chunk is copied through untouched, so vertex, skin and animation data
are byte-identical.
"""

import json
import struct
import sys

# The three character files are not interchangeable: the walk and run clips were exported with
# different material sets (the walk has the two garment materials, the run has the body and the
# eyebrow), so a single recipe list cannot cover them - it used to abort on the walk file with
# "the GLB has no material named Human.high-poly" and never reached the entity at all. One
# recipe per file, and a material a file does not carry is reported, not fatal.

WALK_GLB = "app/src/main/assets/character/wolf-character-walk.glb"
RUN_GLB = "app/src/main/assets/character/wolf-character-run.glb"
IDLE_GLB = "app/src/main/assets/character/wolf-character.glb"
ENTITY_GLB_PATH = "app/src/main/assets/entity/wolf-entity.glb"

# The wolf carries its own materials, and the eyes are the one surface that has to be a
# gloss: a wet eye is what makes an animal read as alive in the dark. Roughness 0.05 is the
# number Mostafa set for it (16/12), and it belongs in the asset like every other value
# here, not in a runtime override (RM-7).
ENTITY_RECIPE = {
    "Eyes_Black": (None, 0.05),
    "Main": (None, 0.90, 0.0),
    "Main_Light": (None, 0.90, 0.0),
}

# name -> (baseColorFactor or None, roughnessFactor or None[, metallicFactor])
BODY_RECIPE = {
    "Human.high-poly": ([0.55, 0.45, 0.38, 1.0], 0.85),
    "Human.eyebrow001": (None, 0.90),
    "wolf_skin": (None, None),
}

# The cloth colour is approved at 0.075/0.070/0.064; the shirt and trousers shipped at
# 0.115/0.108/0.098, which is why the figure read as light grey in the frames. Kept here as
# well as in the builder so a rebuild cannot put it back.
CLOTH_RECIPE = {
    "wolf_skin": (None, None),
    "wolf_garment": ([0.075, 0.070, 0.064, 1.0], None),
    "wolf_garment.001": ([0.075, 0.070, 0.064, 1.0], None),
}

# The run and idle files are deliberately not in this list. Both were rebuilt after the body
# recipe was baked, so they now carry Human.high-poly with no baseColorFactor and roughness
# 0.70 - re-baking them would change how the single-shot renders look, which is not this
# task. Recorded in the work map instead. BODY_RECIPE is kept here so the numbers stay with
# the file they describe.
RECIPES = (
    (WALK_GLB, CLOTH_RECIPE),
    (ENTITY_GLB_PATH, ENTITY_RECIPE),
)

JSON_CHUNK = 0x4E4F534A
BIN_CHUNK = 0x004E4942


def read_glb(path):
    with open(path, "rb") as handle:
        data = handle.read()
    magic, version, length = struct.unpack("<III", data[:12])
    if magic != 0x46546C67 or version != 2:
        raise SystemExit(f"{path} is not a glTF 2.0 binary")
    offset = 12
    chunks = []
    while offset < length:
        chunk_length, chunk_type = struct.unpack("<II", data[offset:offset + 8])
        offset += 8
        chunks.append((chunk_type, data[offset:offset + chunk_length]))
        offset += chunk_length
    if not chunks or chunks[0][0] != JSON_CHUNK:
        raise SystemExit(f"{path} does not start with a JSON chunk")
    return json.loads(chunks[0][1].decode("utf-8").rstrip("\x00 ")), chunks[1:]


def write_glb(path, document, rest):
    payload = json.dumps(document, separators=(",", ":")).encode("utf-8")
    payload += b" " * ((4 - len(payload) % 4) % 4)
    chunks = [(JSON_CHUNK, payload)]
    for chunk_type, chunk_data in rest:
        padded = chunk_data + b"\x00" * ((4 - len(chunk_data) % 4) % 4)
        chunks.append((chunk_type, padded))
    body = b""
    for chunk_type, chunk_data in chunks:
        body += struct.pack("<II", len(chunk_data), chunk_type) + chunk_data
    with open(path, "wb") as handle:
        handle.write(struct.pack("<III", 0x46546C67, 2, 12 + len(body)) + body)


# The character is a set of open shells, not closed volumes: the shirt has a neck opening, two
# sleeve openings, two armholes and a hem, and the body has its own openings at the neck and
# the wrists. Rendered single-sided, a hole in a shell shows whatever is behind it, and behind
# the armhole is the dark room - which is what reads as "a gap at the collar and the shoulder"
# in the frames. Rendering the cloth from both sides puts the inside of the shirt behind the
# opening instead of the room. This is a material flag, not geometry: nothing about the fit
# changes, the hole stops showing the room through it.
DOUBLE_SIDED = {
    WALK_GLB: ("wolf_skin", "wolf_garment", "wolf_garment.001", "wolf_hair"),
}


def apply_double_sided(path, names):
    document, rest = read_glb(path)
    changed = False
    for material in document.get("materials", []):
        if material.get("name") in names and not material.get("doubleSided", False):
            material["doubleSided"] = True
            print(f"{path}: {material.get('name')} is double sided now")
            changed = True
    if not changed:
        print(f"nothing to do in {path}: the shells already render from both sides")
        return
    write_glb(path, document, rest)


def apply(path, recipe):
    document, rest = read_glb(path)
    changed = False
    seen = []
    for material in document.get("materials", []):
        name = material.get("name", "")
        if name not in recipe:
            continue
        factor, roughness = recipe[name][0], recipe[name][1]
        metallic = recipe[name][2] if len(recipe[name]) > 2 else None
        pbr = material.setdefault("pbrMetallicRoughness", {})
        seen.append(name)
        if factor is not None and pbr.get("baseColorFactor") != factor:
            before = pbr.get("baseColorFactor", "unset (1,1,1,1)")
            pbr["baseColorFactor"] = factor
            changed = True
            print(f"{name}: baseColorFactor {before} -> {factor}")
        if roughness is not None and pbr.get("roughnessFactor") != roughness:
            before = pbr.get("roughnessFactor", "unset (1.0)")
            pbr["roughnessFactor"] = roughness
            changed = True
            print(f"{name}: roughnessFactor {before} -> {roughness}")
        if metallic is not None and pbr.get("metallicFactor") != metallic:
            before = pbr.get("metallicFactor", "unset (1.0)")
            pbr["metallicFactor"] = metallic
            changed = True
            print(f"{name}: metallicFactor {before} -> {metallic}")
    missing = [name for name in recipe if name not in seen]
    if missing:
        print(f"{path}: no material named {missing}")
    if not changed:
        print(f"nothing to do in {path}: the recipe is already baked in")
        return
    write_glb(path, document, rest)
    print(f"rewrote {path}")


def main():
    for path, recipe in RECIPES:
        apply(path, recipe)
    for path, names in DOUBLE_SIDED.items():
        apply_double_sided(path, names)


if __name__ == "__main__":
    sys.exit(main())
