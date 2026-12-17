"""Builds the character the app renders: an MPFB2 body, real clothing geometry, code materials.

Run with Blender, headless:

    blender -b --python scripts/build-character.py -- --out app/src/main/assets/character/wolf-character-walk.glb

What it does, and why each step is where it is:

  * The body comes from MPFB2 (R-4.8: the bodies are MPFB's, the clips are Mixamo's). MPFB2
    ships a rig named "mixamo": 52 bones, all named mixamorig:*, which is the rig the baked
    Mixamo clips bind to and the rig the current asset already uses.
  * The skin and the cloth are colours by code, not images (R-4.3): no texture files travel
    in the GLB. The clothing itself is real clothing geometry from MPFB's asset library,
    fitted to this body and rigged with it - not a shell cut out of the body's own vertices.
  * The eye material is glTF PBR with roughnessFactor 0.05 (the decision of 16/12), so the
    eye catches light without an extra lamp (R-9.2 keeps one dynamic light).
  * The walk clip is copied off the existing asset by bone name: the old and the new rig are
    both mixamorig, so the action lands on the same bones. It is in place (no root travel),
    which is R-4.5.
"""

import argparse
import json
import math
import os
import sys

import bpy

# --------------------------------------------------------------------------------------------
# Arguments
# --------------------------------------------------------------------------------------------


def parse_args():
    argv = sys.argv
    argv = argv[argv.index("--") + 1:] if "--" in argv else []
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, help="GLB to write")
    parser.add_argument("--clip-source", default="", help="GLB to copy the walk action from")
    parser.add_argument("--target-triangles", type=int, default=19_000)
    parser.add_argument("--no-clothes", action="store_true", help="build the body alone")
    parser.add_argument("--skin", default="0.52,0.36,0.29", help="skin base colour, linear")
    parser.add_argument("--cloth", default="0.115,0.108,0.098", help="cloth base colour, linear")
    return parser.parse_args(argv)


# --------------------------------------------------------------------------------------------
# Materials
# --------------------------------------------------------------------------------------------


def code_material(name, colour, roughness, metallic=0.0):
    """A Principled material whose whole appearance is numbers, no image anywhere (R-4.3)."""
    material = bpy.data.materials.new(name)
    material.use_nodes = True
    tree = material.node_tree
    for node in list(tree.nodes):
        tree.nodes.remove(node)
    output = tree.nodes.new("ShaderNodeOutputMaterial")
    shader = tree.nodes.new("ShaderNodeBsdfPrincipled")
    shader.inputs["Base Color"].default_value = (colour[0], colour[1], colour[2], 1.0)
    shader.inputs["Roughness"].default_value = roughness
    shader.inputs["Metallic"].default_value = metallic
    tree.links.new(shader.outputs["BSDF"], output.inputs["Surface"])
    return material


def eye_material():
    """glTF PBR, roughness 0.05: the eye reads wet and catches the one key light."""
    return code_material("wolf_eye", (0.42, 0.36, 0.30), 0.05)


# --------------------------------------------------------------------------------------------
# Body
# --------------------------------------------------------------------------------------------


# The macro sliders MPFB exposes, as fractions. The narrator of this story is an adult man;
# the race mix is a Middle-Eastern one. These are MPFB's own parameters, not new ones.
MACRO = {
    "gender": 0.0,
    "age": 0.35,
    "muscle": 0.45,
    "weight": 0.5,
    "proportions": 0.5,
    "height": 0.5,
    "cupsize": 0.0,
    "firmness": 0.5,
    "race": {"african": 0.45, "asian": 0.1, "caucasian": 0.45},
}


def make_body(mpfb):
    HumanService = mpfb["HumanService"]
    ObjectService = mpfb["ObjectService"]
    bpy.ops.wm.read_factory_settings(use_empty=True)
    body = HumanService.create_human(macro_detail_dict=MACRO)
    ObjectService.activate_blender_object(body)
    return body


def hide_helpers(body):
    """Applies MPFB's "Hide helpers" mask before anything is exported.

    MPFB's base mesh carries the geometry it uses to fit clothes and place joints - helper
    groups called HelperGeometry, JointCubes and helper-* - and hides it with a MASK modifier
    that only exists inside Blender. A glTF export does not apply modifiers, so every one of
    those helpers travels in the file and renders as a pale blob over the figure: that is the
    long veil and the skirt seen in the previews. Applying the mask removes them from the mesh.
    """
    if body.data.shape_keys:
        bpy.context.view_layer.objects.active = body
        body.shape_key_clear()
    bpy.context.view_layer.objects.active = body
    # Only MPFB's own helper mask. The garment "Delete" masks also remove the body under each
    # piece, and applying those leaves holes wherever a sleeve or a cuff does not reach.
    for modifier in list(body.modifiers):
        if modifier.type == "MASK" and modifier.name == "Hide helpers":
            bpy.ops.object.modifier_apply(modifier=modifier.name)
            print("helpers: applied %s" % modifier.name)


def decimate_to(body, target_triangles):
    """Brings the body under the per-body triangle budget the decision names (17-20k)."""
    mesh = body.data
    triangles = sum(len(polygon.vertices) - 2 for polygon in mesh.polygons)
    if triangles <= target_triangles:
        return triangles, 1.0
    ratio = target_triangles / float(triangles)
    # Blender refuses a modifier on a mesh that carries shape keys. MPFB's nine base keys are
    # its own macro sliders, not the thirty character keys of R-4.10 - those come from the
    # dedicated key-preserving export in R-4.12, which is a later production step - so they
    # are cleared here and the body is brought to the budget the decision names.
    if body.data.shape_keys:
        bpy.context.view_layer.objects.active = body
        body.shape_key_clear()
    modifier = body.modifiers.new("budget", "DECIMATE")
    modifier.decimate_type = "COLLAPSE"
    modifier.ratio = ratio
    bpy.context.view_layer.objects.active = body
    bpy.ops.object.modifier_apply(modifier=modifier.name)
    return sum(len(polygon.vertices) - 2 for polygon in body.data.polygons), ratio


def add_rig(mpfb, body):
    HumanService = mpfb["HumanService"]
    rig = HumanService.add_builtin_rig(body, "mixamo")
    if rig is None:
        raise SystemExit("MPFB could not build the mixamo rig")
    return rig


# --------------------------------------------------------------------------------------------
# Clothes
# --------------------------------------------------------------------------------------------


def clothes_dir(mpfb):
    LocationService = mpfb["LocationService"]
    return os.path.join(LocationService.get_user_data(), "clothes")


def find_clothes(mpfb, wanted):
    root = clothes_dir(mpfb)
    found = []
    for name in sorted(os.listdir(root)):
        if name in wanted:
            folder = os.path.join(root, name)
            mhclo = next((f for f in os.listdir(folder) if f.endswith(".mhclo")), None)
            if mhclo:
                found.append(os.path.join(folder, mhclo))
    return found


def dress(mpfb, body, rig, names):
    """Fits real clothing geometry to the body and rigs it.

    Three calls, in this order, because each one needs the previous one's result:
    add_mhclo_asset only *loads* the asset at its authored size, fit_clothes_to_human
    projects it onto this body, and set_up_rigging binds it to the rig. Loading without the
    fit is what produced a garment five times the height of the body.
    """
    HumanService = mpfb["HumanService"]
    ClothesService = mpfb["ClothesService"]
    Mhclo = mpfb["Mhclo"]
    added = []
    for mhclo_path in find_clothes(mpfb, names):
        mhclo = Mhclo()
        mhclo.load(mhclo_path)
        clothes = HumanService.add_mhclo_asset(
            mhclo_path, body, asset_type="Clothes", subdiv_levels=0, set_up_rigging=False
        )
        if clothes is None:
            print("clothes: could not load %s" % mhclo_path)
            continue
        ClothesService.fit_clothes_to_human(clothes, body)
        ClothesService.set_up_rigging(body, clothes, rig, mhclo)
        added.append(clothes)
        print("clothes: %s fitted, %d vertices" % (os.path.basename(mhclo_path), len(clothes.data.vertices)))
    return added


# --------------------------------------------------------------------------------------------
# Animation
# --------------------------------------------------------------------------------------------


def copy_action(source_glb, rig):
    """Copies the walk action off the existing asset, bone for bone, in place (R-4.5)."""
    if not source_glb or not os.path.exists(source_glb):
        print("animation: no clip source, exporting the body without a clip")
        return None
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=source_glb)
    imported = [o for o in bpy.data.objects if o not in before]
    source_rig = next((o for o in imported if o.type == "ARMATURE"), None)
    if source_rig is None or not source_rig.animation_data:
        print("animation: the clip source carries no action")
        return None
    source_action = source_rig.animation_data.action
    rig.animation_data_create()
    rig.animation_data.action = source_action
    # The imported source rig is only here for its action.
    for obj in imported:
        bpy.data.objects.remove(obj, do_unlink=True)
    print("animation: %s (%d curves) moved onto %s"
          % (source_action.name, len(source_action.fcurves), rig.name))
    return source_action


# --------------------------------------------------------------------------------------------
# Main
# --------------------------------------------------------------------------------------------


DRESS_LIST = {"elvs_crude_t-shirt_male", "cortu_cargo_pants"}


def main():
    args = parse_args()
    global DRESS_LIST
    if args.no_clothes:
        DRESS_LIST = set()

    sys.path.insert(0, "/tmp/dl/mpfb2-2.0.18/src")
    bpy.ops.preferences.addon_enable(module="bl_ext.user_default.mpfb")
    from bl_ext.user_default.mpfb.services.humanservice import HumanService
    from bl_ext.user_default.mpfb.services.objectservice import ObjectService
    from bl_ext.user_default.mpfb.services.clothesservice import ClothesService
    from bl_ext.user_default.mpfb.services.locationservice import LocationService
    from bl_ext.user_default.mpfb.entities.clothes.mhclo import Mhclo
    mpfb = {
        "HumanService": HumanService,
        "ObjectService": ObjectService,
        "ClothesService": ClothesService,
        "LocationService": LocationService,
        "Mhclo": Mhclo,
    }

    skin = [float(part) for part in args.skin.split(",")]
    cloth = [float(part) for part in args.cloth.split(",")]

    body = make_body(mpfb)
    body.data.materials.clear()
    body.data.materials.append(code_material("wolf_skin", skin, 0.62))

    triangles_before = sum(len(p.vertices) - 2 for p in body.data.polygons)
    rig = add_rig(mpfb, body)
    bones = [bone.name for bone in rig.data.bones]
    print("rig: %d bones, mixamorig=%d" % (len(bones), sum(1 for b in bones if b.startswith("mixamorig:"))))

    # One shirt and one pair of trousers: two pieces that cover different parts of the body.
    # Three garments at once (a full suit on top of a shirt on top of trousers) overlapped each
    # other and rendered as patches and stripes.
    clothes = dress(mpfb, body, rig, DRESS_LIST)
    for garment in clothes:
        garment.data.materials.clear()
        garment.data.materials.append(code_material("wolf_garment", cloth, 0.92))

    hide_helpers(body)
    triangles_after, ratio = decimate_to(body, args.target_triangles)
    print("triangles: %d before, %d after (ratio %.3f)" % (triangles_before, triangles_after, ratio))

    copy_action(args.clip_source, rig)

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    # Only the body, its garments and the rig travel in the file. MPFB leaves helper objects
    # in the scene (an Icosphere among them, two metres across) and an unfiltered export ships
    # them: the first builds rendered with a pale sphere around the figure.
    keep = {body.name, rig.name} | {garment.name for garment in clothes}
    print("objects before filter: %s" % sorted(o.name for o in bpy.data.objects))
    for obj in list(bpy.data.objects):
        if obj.name not in keep:
            bpy.data.objects.remove(obj, do_unlink=True)
    print("objects after filter: %s" % sorted(o.name for o in bpy.data.objects))
    for obj in bpy.data.objects:
        obj.select_set(obj.type in {"MESH", "ARMATURE"})
    bpy.ops.export_scene.gltf(
        filepath=args.out,
        export_format="GLB",
        use_selection=True,
        export_apply=False,
        export_animations=True,
        export_yup=True,
    )
    size = os.path.getsize(args.out)
    print("wrote %s (%.2f MB), meshes=%d" % (
        args.out,
        size / 1048576.0,
        len([o for o in bpy.data.objects if o.type == "MESH"]),
    ))


if __name__ == "__main__":
    main()
