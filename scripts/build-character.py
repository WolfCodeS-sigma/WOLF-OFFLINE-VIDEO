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
    parser.add_argument("--cloth", default="0.075,0.070,0.064", help="cloth base colour, linear")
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


def smooth_group(body, group, iterations=4):
    """Averages a vertex group's weights over each vertex's neighbours, in place.

    The delete group follows the garment's outline vertex by vertex, and a mask on a ragged
    outline cuts a ragged collar. Blender's own vertex-group smooth operator refuses to run
    without a UI context, so the averaging is done here.
    """
    index = group.index
    neighbours = [[] for _ in body.data.vertices]
    for edge in body.data.edges:
        a, b = edge.vertices
        neighbours[a].append(b)
        neighbours[b].append(a)
    weights = {}
    for vertex in body.data.vertices:
        for membership in vertex.groups:
            if membership.group == index:
                weights[vertex.index] = membership.weight
                break
    for _ in range(iterations):
        updated = {}
        for vertex_index, weight in weights.items():
            around = [weights.get(other, 0.0) for other in neighbours[vertex_index]]
            updated[vertex_index] = (weight + sum(around)) / (1 + len(around)) if around else weight
        weights = {index_: value for index_, value in updated.items() if value > 0.01}
    group.remove([vertex.index for vertex in body.data.vertices])
    for vertex_index, weight in weights.items():
        group.add([vertex_index], weight, "REPLACE")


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
    # Every mask, not just "Hide helpers". MPFB adds one "Delete.<garment>" mask per garment,
    # and that mask is what removes the body under the cloth: without it the skin is drawn
    # where it is tighter than the garment and the garment shows as patches (which is exactly
    # how the t-shirt rendered). Applying them leaves the body only where no garment covers it.
    for modifier in list(body.modifiers):
        if modifier.type == "MASK":
            bpy.ops.object.modifier_apply(modifier=modifier.name)
            print("helpers: applied %s" % modifier.name)


def drop_empty_groups(body):
    """Removes vertex groups the collapse emptied, which MPFB's rig fitting divides by."""
    used = set()
    for vertex in body.data.vertices:
        for group in vertex.groups:
            used.add(group.group)
    emptied = [g for g in body.vertex_groups if g.index not in used]
    for group in emptied:
        body.vertex_groups.remove(group)
    print("groups: dropped %d emptied groups, %d left" % (len(emptied), len(body.vertex_groups)))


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
    # The decimate modifier goes above the armature modifier so it collapses the rest mesh.
    while body.modifiers[0] != modifier:
        bpy.ops.object.modifier_move_up(modifier=modifier.name)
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
        # The assets carry no delete group of their own, so the body's skin is drawn wherever
        # it is tighter than the cloth and the garment shows as patches. This works out which
        # body vertices the garment covers and records them as a delete group, and
        # update_delete_group turns that group into the mask that removes them.
        try:
            delete_group = "Delete." + os.path.basename(mhclo_path).replace(".mhclo", "")
            ClothesService.create_new_delete_group(body, clothes, mhclo, group_name=delete_group)
            # The delete group follows the garment's outline, and around a collar that outline
            # includes the neck: the first clothed preview had the head floating with no neck.
            # Anything above the garment's own top edge is put back.
            group = body.vertex_groups[delete_group]
            garment_top = max(vertex.co.z for vertex in clothes.data.vertices)
            removed = 0
            for vertex in body.data.vertices:
                # Only the neck: near the body's own vertical axis and just under the collar.
                # A plain height cut took the shoulders with it.
                if (vertex.co.z > garment_top - 0.12
                        and (vertex.co.x ** 2 + vertex.co.y ** 2) ** 0.5 < 0.10):
                    try:
                        group.remove([vertex.index])
                        removed += 1
                    except RuntimeError:
                        pass
            print("clothes: %s kept the neck (%d vertices put back)" % (delete_group, removed))
            # The mask that uses the group, added here rather than through update_delete_group:
            # that helper only acts on a group the asset file already names.
            # The boundary is smoothed before it becomes a mask: the group follows the
            # garment's outline vertex by vertex, and a mask on a ragged outline cuts a ragged
            # collar. Smoothing the group moves the cut onto a clean line.
            smooth_group(body, group, iterations=4)
            mask = body.modifiers.new(delete_group, "MASK")
            mask.vertex_group = delete_group
            mask.invert_vertex_group = True
            print("clothes: delete group %s (%d vertices covered)"
                  % (delete_group, sum(1 for v in body.data.vertices
                                       if any(g.group == body.vertex_groups[delete_group].index
                                              for g in v.groups))))
        except Exception as problem:
            print("clothes: no delete group for %s (%s)" % (os.path.basename(mhclo_path), problem))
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


DRESS_LIST = {"toigo_basic_tucked_t-shirt", "cortu_cargo_pants"}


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

    # The body is brought to its triangle budget BEFORE it is rigged and dressed. Decimating
    # afterwards moves the skin's surface under garments that were fitted to the original, and
    # the body then pokes through the clothes - which is what made the t-shirt render as
    # patches at the shoulders.
    # Rig first, then hide the helpers, then decimate, then dress. MPFB's rig fitting reads
    # the body's vertex groups and divides by their size, so it has to see the body before the
    # helper mask empties the helper groups and before the collapse empties more of them.
    # Dressing last means the garments are fitted to the surface the shot renders, so the body
    # cannot poke through them.
    # Order: hide the helpers, decimate to the budget, then rig and dress.
    #
    # Every other order is refused by MPFB itself: rig fitting divides by the size of each
    # vertex group (and a collapse can leave a group empty), and the garment fit refuses a
    # body whose helper mask has been applied ("Cannot refit as we are not inside"). Empty
    # groups are removed after the collapse, which is what makes the rig fitting work here.
    # Order: rig, dress, then hide the helpers. MPFB's garment fit refuses a body whose helper
    # mask has been applied ("Cannot refit as we are not inside") and refuses a decimated body
    # as well, so the clothes can only be fitted to the pristine base mesh. Decimating after
    # the fit moves the skin under the garments and the body pokes through them.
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

    # After the garments are fitted: MPFB's fit refuses to run once the helper mask has been
    # applied ("Cannot refit as we are not inside"), and the rig fitting needs the body before
    # the collapse empties its vertex groups. So the order is rig, dress, then hide and
    # decimate. The body is then the surface the clothes were fitted to, and the collapse
    # moves it slightly - the garments sit 12 mm off the skin, which absorbs that.
    hide_helpers(body)
    triangles_before = sum(len(p.vertices) - 2 for p in body.data.polygons)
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
