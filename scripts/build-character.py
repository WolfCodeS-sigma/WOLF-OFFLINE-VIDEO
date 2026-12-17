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
    parser.add_argument("--rig-source", default="", help="GLB whose armature and clip are kept")
    parser.add_argument("--keep-body-whole", action="store_true",
                        help="Fatten the garments instead of cutting the body under them")
    parser.add_argument("--dress", default="", help="Comma-separated MPFB garment folder names")
    parser.add_argument("--transfer-weights", action="store_true",
                        help="Copy the body's weights onto the garments instead of MPFB's rigging")
    parser.add_argument("--mpdf-rig", action="store_true",
                        help="Rig the garments with MPFB's own mapping instead of copying weights")
    parser.add_argument("--join-garments", action="store_true",
                        help="Join the garments into the body mesh so the file has one skinned mesh")
    parser.add_argument("--fit-scale", action="store_true",
                        help="Stretch each garment about its hem so its top reaches the shoulder line")
    parser.add_argument("--opening-margin", type=float, default=0.045,
                        help="Metres of body skin kept under a garment opening")
    parser.add_argument("--delete-covered", action="store_true",
                        help="Remove the body under each garment instead of only clearing it")
    parser.add_argument("--clearance", type=float, default=0.012,
                        help="Metres every garment vertex is kept outside the body surface")
    parser.add_argument("--garment-offset", type=float, default=0.015,
                        help="Metres the garment is pushed outward along its normals")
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


def transfer_body_weights(body, garment, rig):
    """Gives every garment vertex the weights of the body vertex nearest to it.

    MPFB's own garment rigging produced cloth that came apart under the approved clip (the
    shirt vanished and the trousers let the legs through), while the same pieces are whole in
    the rest pose. Copying the body's weights onto the cloth makes the two deform identically,
    which is the property the fit depends on.
    """
    bpy.ops.object.select_all(action="DESELECT")
    garment.select_set(True)
    body.select_set(True)
    bpy.context.view_layer.objects.active = body
    bpy.ops.object.data_transfer(
        data_type="VGROUP_WEIGHTS",
        vert_mapping="POLYINTERP_NEAREST",
        layers_select_src="ALL",
        layers_select_dst="NAME",
    )
    if not any(mod.type == "ARMATURE" for mod in garment.modifiers):
        modifier = garment.modifiers.new("Armature", "ARMATURE")
        modifier.object = rig
    garment.parent = rig


def fix_garment_normals(body, garment):
    """Makes every garment face point away from the body.

    Measured on the joined asset: 70 of 196 trouser faces on one leg and 912 of 2,009 shirt faces
    were wound inward. Blender draws both sides, so the preview looked whole, but Filament culls
    back faces - which is why one leg rendered bare and the shirt showed as patches. The faces are
    made consistent with each other and then flipped as a whole if they still point at the body.
    """
    import bmesh

    mesh = garment.data
    bm = bmesh.new()
    bm.from_mesh(mesh)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    bm.faces.ensure_lookup_table()
    total = 0.0
    for face in bm.faces:
        _ok, location, normal, _index = body.closest_point_on_mesh(face.calc_center_median())
        total += face.normal.dot(normal)
    if total < 0:
        bmesh.ops.reverse_faces(bm, faces=bm.faces[:])
        print("clothes: %s normals were inside out as a whole, flipped" % garment.name)
    bm.to_mesh(mesh)
    bm.free()
    mesh.update()
    inward = 0
    for poly in mesh.polygons:
        _ok, location, normal, _index = body.closest_point_on_mesh(poly.center)
        if poly.normal.dot(normal) < 0:
            inward += 1
    print("clothes: %s normals fixed (%d of %d faces still inward)"
          % (garment.name, inward, len(mesh.polygons)))


def clear_garment(body, garment, clearance):
    """Moves any garment vertex that is inside the body out to a fixed clearance.

    A garment's own normals are not a reliable outward direction: after the 10 mm push, 44 of the
    trousers' 232 vertices were still inside the legs (worst 2.9 cm deep), which is why the legs
    showed through in the app render. Each vertex is compared against the nearest body vertex's
    normal instead, and only the ones that are too close are moved out.
    """
    from mathutils import kdtree

    tree = kdtree.KDTree(len(body.data.vertices))
    for index, vertex in enumerate(body.data.vertices):
        tree.insert(vertex.co, index)
    tree.balance()
    moved = 0
    for vertex in garment.data.vertices:
        location, nearest, _distance = tree.find(vertex.co)
        normal = body.data.vertices[nearest].normal
        depth = (vertex.co - location).dot(normal)
        if depth < clearance:
            vertex.co = vertex.co + normal * (clearance - depth)
            moved += 1
    return moved


def keep_skin_under_openings(body, garment, group_name, margin):
    """Puts back the body skin that sits under a garment's openings.

    The delete group follows the garment's outline, and an outline includes the collar, the
    sleeve cuffs and the hem - so the skin under them is removed and the opening shows the
    inside of the body instead of a neck or an arm. Every body vertex within [margin] of the
    garment's open boundary (its edges with a single face) is taken out of the delete group, so
    each opening is backed by skin while the covered surface is still removed.
    """
    from mathutils import kdtree

    if group_name not in body.vertex_groups:
        return 0
    edge_faces = {}
    for polygon in garment.data.polygons:
        for key in polygon.edge_keys:
            edge_faces[key] = edge_faces.get(key, 0) + 1
    boundary = set()
    for (a, b), faces in edge_faces.items():
        if faces == 1:
            boundary.add(a)
            boundary.add(b)
    if not boundary:
        return 0
    tree = kdtree.KDTree(len(boundary))
    for index, vertex_index in enumerate(sorted(boundary)):
        tree.insert(garment.data.vertices[vertex_index].co, index)
    tree.balance()
    group = body.vertex_groups[group_name]
    put_back = 0
    for vertex in body.data.vertices:
        if not any(g.group == group.index for g in vertex.groups):
            continue
        _location, _index, distance = tree.find(vertex.co)
        if distance < margin:
            try:
                group.remove([vertex.index])
                put_back += 1
            except RuntimeError:
                pass
    return put_back


def shoulder_height(body):
    """Highest height at which the body is still wider than a neck.

    Measured rather than assumed: this body stays wider than 0.30 m up to z=1.40, which is the
    shoulder line the garments have to reach.
    """
    bands = {}
    for vertex in body.data.vertices:
        band = round(vertex.co.z, 2)
        low, high = bands.get(band, (vertex.co.x, vertex.co.x))
        bands[band] = (min(low, vertex.co.x), max(high, vertex.co.x))
    wide = [z for z, (low, high) in bands.items() if (high - low) > 0.30]
    return max(wide) if wide else max(v.co.z for v in body.data.vertices) * 0.84


def dress_whole(mpfb, body, rig, names, offset, transfer_weights=False, fit_scale=False,
                clearance=0.012, delete_covered=False, opening_margin=0.045):
    """Fits the garments and pushes them off the skin instead of cutting the body.

    MPFB's delete group removes the body under a garment, and the cut follows the garment's
    outline - which tore the collar and left shards at the chest, and left automatic weights
    nothing to hold the shoulders with. Keeping the body whole and moving the cloth 15 mm
    outward along its own normals hides the skin inside opaque clothing without cutting
    anything, so the neck, collar and shoulders stay intact.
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
        before = (min(v.co.z for v in clothes.data.vertices), max(v.co.z for v in clothes.data.vertices))
        ClothesService.fit_clothes_to_human(clothes, body)
        after = (min(v.co.z for v in clothes.data.vertices), max(v.co.z for v in clothes.data.vertices))
        print("clothes: %s fit z %.3f..%.3f -> %.3f..%.3f (body z %.3f..%.3f)"
              % (os.path.basename(mhclo_path), before[0], before[1], after[0], after[1],
                 min(v.co.z for v in body.data.vertices), max(v.co.z for v in body.data.vertices)))
        mesh = clothes.data
        if fit_scale and min(v.co.z for v in mesh.vertices) > 0.50:
            # The garment loads ~15% short on this body: every MPFB top tops out at 1.22-1.27 m
            # while the body's shoulder line is 1.40 m, and fit_clothes_to_human leaves the
            # vertices untouched. The garment is stretched about its own hem so its top reaches
            # the shoulder line.
            shoulder = shoulder_height(body)
            top = max(v.co.z for v in mesh.vertices)
            bottom = min(v.co.z for v in mesh.vertices)
            centre_x = sum(v.co.x for v in mesh.vertices) / len(mesh.vertices)
            centre_y = sum(v.co.y for v in mesh.vertices) / len(mesh.vertices)
            factor = (shoulder - bottom) / (top - bottom) if top > bottom else 1.0
            for vertex in mesh.vertices:
                vertex.co.z = bottom + (vertex.co.z - bottom) * factor
                vertex.co.x = centre_x + (vertex.co.x - centre_x) * factor
                vertex.co.y = centre_y + (vertex.co.y - centre_y) * factor
            print("clothes: %s stretched by %.3f to reach the shoulder line %.3f"
                  % (os.path.basename(mhclo_path), factor, shoulder))
        for vertex in mesh.vertices:
            vertex.co = vertex.co + vertex.normal * offset
        cleared = clear_garment(body, clothes, max(offset, clearance))
        fix_garment_normals(body, clothes)
        mesh.update()
        print("clothes: %s cleared of the skin (%d vertices moved out)" % (
            os.path.basename(mhclo_path), cleared))
        if delete_covered:
            # MPFB's own answer to poke-through: remove the body under the cloth. With the
            # garments now reaching the shoulder line the cut lands at the collar instead of
            # through the neck, which is what made the first attempt look ragged.
            try:
                group = "Delete." + os.path.basename(mhclo_path).replace(".mhclo", "")
                ClothesService.create_new_delete_group(body, clothes, mhclo, group_name=group)
                kept = keep_skin_under_openings(body, clothes, group, opening_margin)
                print("clothes: %s kept the skin under every opening (%d body vertices put back)"
                      % (os.path.basename(mhclo_path), kept))
                mask = body.modifiers.new(group, "MASK")
                mask.vertex_group = group
                mask.invert_vertex_group = True
                covered = sum(1 for vertex in body.data.vertices
                              if any(g.group == body.vertex_groups[group].index for g in vertex.groups))
                print("clothes: %s delete group created (%s, %d body vertices covered)"
                      % (os.path.basename(mhclo_path), group, covered))
            except Exception as problem:
                print("clothes: no delete group for %s (%s)" % (os.path.basename(mhclo_path), problem))
        if rig is not None and transfer_weights:
            transfer_body_weights(body, clothes, rig)
        elif rig is not None:
            ClothesService.set_up_rigging(body, clothes, rig, mhclo)
        added.append(clothes)
        print("clothes: %s fitted, %d vertices, pushed out %.3f m"
              % (os.path.basename(mhclo_path), len(mesh.vertices), offset))
    return added


def shift_clip_vertically(rig, metres):
    """Moves the whole clip up or down by editing the hips' own location curve.

    Moving the armature object instead does not survive the export: a skinned mesh is written in
    the armature's space and the node transform is applied again on top, which put the feet
    0.92 m under the floor while Blender measured them at 0.000. The hips curve is the one place
    the offset means the same thing in Blender and in the file.
    """
    from mathutils import Vector

    action = rig.animation_data.action if rig.animation_data else None
    hips = rig.pose.bones.get("mixamorig:Hips")
    if action is None or hips is None:
        return False
    local = hips.bone.matrix_local.to_3x3().inverted() @ Vector((0.0, 0.0, metres))
    path = 'pose.bones["mixamorig:Hips"].location'
    moved = 0
    for curve in action.fcurves:
        if curve.data_path != path:
            continue
        delta = local[curve.array_index]
        for key in curve.keyframe_points:
            key.co[1] += delta
            key.handle_left[1] += delta
            key.handle_right[1] += delta
        curve.update()
        moved += 1
    return moved > 0


def ground_rig(rig, meshes, tolerance=0.004):
    """Puts the figure on the floor with one offset for the whole clip.

    A per-frame offset pins the lowest point to the floor on every frame, which flattens the
    walk: measured on the approved clip it cut the hips' bob from 0.154 m to 0.012 m and left the
    figure gliding. One offset, from the frame that dips lowest, keeps the clip's own bob.
    """
    action = rig.animation_data.action if rig.animation_data else None
    first, last = (int(action.frame_range[0]), int(action.frame_range[1])) if action else (1, 48)
    depsgraph = bpy.context.evaluated_depsgraph_get()
    for attempt in range(4):
        lowest = None
        for frame in range(first, last + 1):
            bpy.context.scene.frame_set(frame)
            depsgraph.update()
            for obj in meshes:
                evaluated = obj.evaluated_get(depsgraph)
                matrix = evaluated.matrix_world
                for vertex in evaluated.data.vertices:
                    height = (matrix @ vertex.co).z
                    if lowest is None or height < lowest:
                        lowest = height
        print("ground: pass %d lowest point %.4f m" % (attempt + 1, lowest))
        if abs(lowest) <= tolerance:
            break
        if not shift_clip_vertically(rig, -lowest):
            print("ground: no hips location curve to shift; leaving the figure where it is")
            break
    bpy.context.scene.frame_set(first)


def dress_whole(mpfb, body, rig, names, offset, transfer_weights=False, fit_scale=False,
                clearance=0.012, delete_covered=False, opening_margin=0.045):
    """Fits the garments and pushes them off the skin instead of cutting the body.

    MPFB's delete group removes the body under a garment, and the cut follows the garment's
    outline - which tore the collar and left shards at the chest, and left automatic weights
    nothing to hold the shoulders with. Keeping the body whole and moving the cloth 15 mm
    outward along its own normals hides the skin inside opaque clothing without cutting
    anything, so the neck, collar and shoulders stay intact.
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
        before = (min(v.co.z for v in clothes.data.vertices), max(v.co.z for v in clothes.data.vertices))
        ClothesService.fit_clothes_to_human(clothes, body)
        after = (min(v.co.z for v in clothes.data.vertices), max(v.co.z for v in clothes.data.vertices))
        print("clothes: %s fit z %.3f..%.3f -> %.3f..%.3f (body z %.3f..%.3f)"
              % (os.path.basename(mhclo_path), before[0], before[1], after[0], after[1],
                 min(v.co.z for v in body.data.vertices), max(v.co.z for v in body.data.vertices)))
        mesh = clothes.data
        if fit_scale and min(v.co.z for v in mesh.vertices) > 0.50:
            # The garment loads ~15% short on this body: every MPFB top tops out at 1.22-1.27 m
            # while the body's shoulder line is 1.40 m, and fit_clothes_to_human leaves the
            # vertices untouched. The garment is stretched about its own hem so its top reaches
            # the shoulder line.
            shoulder = shoulder_height(body)
            top = max(v.co.z for v in mesh.vertices)
            bottom = min(v.co.z for v in mesh.vertices)
            centre_x = sum(v.co.x for v in mesh.vertices) / len(mesh.vertices)
            centre_y = sum(v.co.y for v in mesh.vertices) / len(mesh.vertices)
            factor = (shoulder - bottom) / (top - bottom) if top > bottom else 1.0
            for vertex in mesh.vertices:
                vertex.co.z = bottom + (vertex.co.z - bottom) * factor
                vertex.co.x = centre_x + (vertex.co.x - centre_x) * factor
                vertex.co.y = centre_y + (vertex.co.y - centre_y) * factor
            print("clothes: %s stretched by %.3f to reach the shoulder line %.3f"
                  % (os.path.basename(mhclo_path), factor, shoulder))
        for vertex in mesh.vertices:
            vertex.co = vertex.co + vertex.normal * offset
        cleared = clear_garment(body, clothes, max(offset, clearance))
        fix_garment_normals(body, clothes)
        mesh.update()
        print("clothes: %s cleared of the skin (%d vertices moved out)" % (
            os.path.basename(mhclo_path), cleared))
        if delete_covered:
            # MPFB's own answer to poke-through: remove the body under the cloth. With the
            # garments now reaching the shoulder line the cut lands at the collar instead of
            # through the neck, which is what made the first attempt look ragged.
            try:
                group = "Delete." + os.path.basename(mhclo_path).replace(".mhclo", "")
                ClothesService.create_new_delete_group(body, clothes, mhclo, group_name=group)
                kept = keep_skin_under_openings(body, clothes, group, opening_margin)
                print("clothes: %s kept the skin under every opening (%d body vertices put back)"
                      % (os.path.basename(mhclo_path), kept))
                mask = body.modifiers.new(group, "MASK")
                mask.vertex_group = group
                mask.invert_vertex_group = True
                covered = sum(1 for vertex in body.data.vertices
                              if any(g.group == body.vertex_groups[group].index for g in vertex.groups))
                print("clothes: %s delete group created (%s, %d body vertices covered)"
                      % (os.path.basename(mhclo_path), group, covered))
            except Exception as problem:
                print("clothes: no delete group for %s (%s)" % (os.path.basename(mhclo_path), problem))
        if rig is not None and transfer_weights:
            transfer_body_weights(body, clothes, rig)
        elif rig is not None:
            ClothesService.set_up_rigging(body, clothes, rig, mhclo)
        added.append(clothes)
        print("clothes: %s fitted, %d vertices, pushed out %.3f m"
              % (os.path.basename(mhclo_path), len(mesh.vertices), offset))
    return added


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
        if rig is not None:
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


def bind_to_approved_rig(source_glb, meshes):
    """Keeps the approved asset's armature and clip and binds the new geometry to it.

    The clip's root translation is authored against that rig's rest pose; a freshly built MPFB
    rig has the same 52 mixamorig bones at different rest positions, so the same clip lifts the
    body off the floor (which is what the first in-app render showed).
    """
    before = set(bpy.data.objects)
    actions_before = set(bpy.data.actions)
    bpy.ops.import_scene.gltf(filepath=source_glb)
    imported = [o for o in bpy.data.objects if o not in before]
    armature = next((o for o in imported if o.type == "ARMATURE"), None)
    if armature is None:
        raise SystemExit("the approved asset carries no armature")
    # The importer does not always leave the clip on the armature: it can land in
    # bpy.data.actions with no owner. The imported action with the most curves is the clip.
    action = armature.animation_data.action if armature.animation_data else None
    if action is None:
        candidates = [a for a in bpy.data.actions if a not in actions_before]
        if candidates:
            action = max(candidates, key=lambda a: len(a.fcurves))
    for obj in imported:
        if obj.type == "MESH":
            bpy.data.objects.remove(obj, do_unlink=True)
    bpy.ops.object.select_all(action="DESELECT")
    for mesh in meshes:
        mesh.select_set(True)
    armature.select_set(True)
    bpy.context.view_layer.objects.active = armature
    bpy.ops.object.parent_set(type="ARMATURE_AUTO")
    # The approved asset carries its own floor offset on the armature object. A skinned mesh is
    # written in the armature's space and the node transform is applied again on top, so that
    # offset lands twice: the feet exported 0.92 m under the floor while Blender measured them at
    # zero. The offset is zeroed here and put into the hips curve instead.
    rig_offset = armature.location.copy()
    armature.location = (0.0, 0.0, 0.0)
    print("rig: armature offset %s zeroed, the clip carries the floor" % (tuple(round(v, 3) for v in rig_offset),))
    # The approved clip is the reason to keep this armature at all, and parenting the new
    # meshes replaces the armature's action with a fresh empty one (exported as
    # "Human.rigAction" with every rotation channel constant, which is a stride of 0.000 m).
    # The imported action is put back explicitly.
    if action is not None:
        armature.animation_data_create()
        armature.animation_data.action = action
        print("rig: clip %s restored (%d curves, range %s)"
              % (action.name, len(action.fcurves), tuple(round(v, 2) for v in action.frame_range)))
    print("rig: bound %d meshes to the approved armature (%d bones)"
          % (len(meshes), len(armature.data.bones)))
    return armature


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
    # The action's curves are quaternions. A pose bone left in Euler mode silently ignores them,
    # and the export then bakes a constant rotation for every bone: the rebuilt character walked
    # with a stride of 0.000 m while the approved asset's stride is 0.79 m.
    # The curves are quaternions, so the pose bones have to be in quaternion mode or the export
    # bakes a constant rotation and the walk becomes a stride of 0.000 m. This only works when
    # the rig shares the source's rest pose: applied to a freshly built MPFB rig the same curves
    # throw the body apart, because a rotation curve is relative to its own bone's rest
    # orientation. That is why the character is bound to the approved armature instead.
    for bone in rig.pose.bones:
        bone.rotation_mode = "QUATERNION"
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
    if args.dress:
        DRESS_LIST = {name.strip() for name in args.dress.split(",") if name.strip()}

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
    rig = None
    if rig is not None:
        bones = [bone.name for bone in rig.data.bones]
        print("rig: %d bones, mixamorig=%d"
              % (len(bones), sum(1 for b in bones if b.startswith("mixamorig:"))))

    # One shirt and one pair of trousers: two pieces that cover different parts of the body.
    # Three garments at once (a full suit on top of a shirt on top of trousers) overlapped each
    # other and rendered as patches and stripes.
    if args.keep_body_whole:
        # MPFB's own garment rigging needs the rig while the cloth is fitted, and it is the
        # mapping the garments were authored for; copying the body's weights onto them instead
        # left the cloth sinking into the legs under the clip.
        whole_rig = add_rig(mpfb, body) if args.mpdf_rig else None
        clothes = dress_whole(mpfb, body, whole_rig, DRESS_LIST, args.garment_offset,
                              fit_scale=args.fit_scale, clearance=args.clearance,
                              delete_covered=args.delete_covered,
                              opening_margin=args.opening_margin)
    else:
        clothes = dress(mpfb, body, None, DRESS_LIST)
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

    if args.keep_body_whole:
        if args.rig_source:
            # The approved armature carries the approved clip. A freshly built MPFB rig has the
            # same 52 bones at different rest positions, so the same clip either lifts the body
            # off the floor or, once the rotation curves are honoured, throws it apart.
            rig = bind_to_approved_rig(args.rig_source, [body] + clothes)
        elif args.mpdf_rig:
            rig = whole_rig
        else:
            drop_empty_groups(body)
            rig = add_rig(mpfb, body)
            for garment in clothes:
                transfer_body_weights(body, garment, rig)
        if args.join_garments and clothes:
            # One skinned mesh instead of three: the garments kept their own node transforms
            # through the glTF export and Filament drew the trousers collapsed to a flap at the
            # hip while Blender showed them whole. Joining removes the per-node transform from
            # the question - every vertex is skinned by the same object with the same weights.
            bpy.ops.object.select_all(action="DESELECT")
            for garment in clothes:
                garment.select_set(True)
            body.select_set(True)
            bpy.context.view_layer.objects.active = body
            bpy.ops.object.join()
            clothes = []
            print("clothes: joined into the body mesh (%d triangles)"
                  % sum(len(p.vertices) - 2 for p in body.data.polygons))
        if args.clip_source and not args.rig_source:
            copy_action(args.clip_source, rig)
        ground_rig(rig, [body] + clothes)
    elif args.rig_source:
        rig = bind_to_approved_rig(args.rig_source, [body] + clothes)
    else:
        drop_empty_groups(body)
        rig = add_rig(mpfb, body)
        if args.clip_source and not args.rig_source:
            copy_action(args.clip_source, rig)
        ground_rig(rig, [body] + clothes)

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
