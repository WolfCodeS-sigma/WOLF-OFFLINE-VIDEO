import bpy, addon_utils, os
addon_utils.enable("bl_ext.user_default.mpfb", default_set=True, persistent=True)
from bl_ext.user_default.mpfb.services import HumanService, AssetService

def find_asset(sub, typ, needle):
    d = AssetService.get_asset_list(sub, typ)
    for name, meta in d.items():
        if needle.lower() in name.lower():
            for key, val in meta.items():
                if isinstance(val, str) and ('/' in val or '\\' in val):
                    return name, val
            return name, meta
    return None, None

out = "/tmp/mpfb-bake"
os.makedirs(out, exist_ok=True)
bpy.ops.object.select_all(action='SELECT')
bpy.ops.object.delete()

bpy.ops.mpfb.create_human()
human = [o for o in bpy.data.objects if o.type == 'MESH' and o.name.startswith('Human')][0]
bpy.context.view_layer.objects.active = human
human.select_set(True)
if human.data.shape_keys:
    bpy.ops.object.shape_key_remove(all=True)
added_objects = []
for sub, typ, needle, kind in [
    ("eyes", "mhclo", "High-poly", "Eyes"),
    ("eyebrows", "mhclo", "Eyebrow001", "Eyebrows"),
]:
    name, path = find_asset(sub, typ, needle)
    print("ASSET:", kind, name, type(path).__name__)
    if not name or not isinstance(path, str):
        continue
    try:
        obj = HumanService.add_mhclo_asset(path, human, asset_type=kind)
        if obj:
            added_objects.append(obj)
        print("ADDED:", kind, name, obj.name if obj else None,
              sum(len(p.vertices) - 2 for p in obj.data.polygons) if obj else 0)
    except Exception as exc:
        print("ADD_FAILED:", kind, name, type(exc).__name__, exc)

tris = sum(len(p.vertices) - 2 for p in human.data.polygons)
rig = HumanService.add_builtin_rig(human, "mixamo", import_weights=True)

# MPFB adds the eyes and eyebrows as separate objects before the rig exists, so the rig
# only weights the body and those two meshes ship unskinned: no JOINTS_0, no WEIGHTS_0,
# and they sit at a fixed point in space instead of in the face. Skin them 100 percent to
# the head bone so they follow the head in every pose, for every character from the
# library, not just this one.
head_bone = next((b.name for b in rig.data.bones if b.name.lower().endswith("head")), None)
if head_bone is None:
    raise RuntimeError("the rig has no head bone to skin the eyes and eyebrows to")
for obj in added_objects:
    if obj.type != 'MESH':
        continue
    for existing_group in list(obj.vertex_groups):
        obj.vertex_groups.remove(existing_group)
    head_group = obj.vertex_groups.new(name=head_bone)
    head_group.add(list(range(len(obj.data.vertices))), 1.0, 'REPLACE')
    if not any(m.type == 'ARMATURE' for m in obj.modifiers):
        armature_modifier = obj.modifiers.new(name="Armature", type='ARMATURE')
        armature_modifier.object = rig
    obj.parent = rig
    obj.matrix_parent_inverse = rig.matrix_world.inverted()
    print("SKINNED_TO_HEAD:", obj.name, head_bone, len(obj.data.vertices))
mod = human.modifiers.new(name="decimate", type='DECIMATE')
mod.ratio = 26000.0 / float(tris)
bpy.context.view_layer.objects.active = human
bpy.ops.object.select_all(action='DESELECT')
human.select_set(True)
bpy.ops.object.modifier_apply(modifier=mod.name)
print("BODY_TRIS:", sum(len(p.vertices) - 2 for p in human.data.polygons))



# The clip to bake and the name of the GLB to write come from the environment, so the
# same script proves the bake on any official Mixamo clip without edits.
CLIP = os.environ.get("WOLF_CLIP", "/tmp/mixamo/Walking_inplace_official.fbx")
CLIP_NAME = os.environ.get("WOLF_CLIP_NAME", "wolf-character-walk")
print("CLIP:", CLIP, "NAME:", CLIP_NAME)
bpy.ops.import_scene.fbx(filepath=CLIP, use_anim=True,
                         automatic_bone_orientation=False)
src = [o for o in bpy.data.objects if o.type == 'ARMATURE' and o != rig][0]
mixamo_bones = [b.name for b in src.data.bones]
mpfb_bones = [b.name for b in rig.data.bones]
shared = [b for b in mixamo_bones if b in mpfb_bones]
print("MIXAMO_BONES:", len(mixamo_bones), "SHARED:", len(shared))
print("SRC_SCALE:", tuple(round(v, 4) for v in src.scale))

act = src.animation_data.action if src.animation_data else None
fr = act.frame_range if act else (1.0, 31.0)
print("CLIP_ACTION:", act.name if act else None, "FRAMES:", fr[0], fr[1])

bpy.context.view_layer.objects.active = rig
for pb in rig.pose.bones:
    pb.rotation_mode = 'QUATERNION'
    if pb.name in shared:
        con = pb.constraints.new('COPY_ROTATION')
        con.target = src
        con.subtarget = pb.name
        con.target_space = 'WORLD'
        con.owner_space = 'WORLD'
        con.mix_mode = 'REPLACE'
    if pb.name == "mixamorig:Hips":
        con = pb.constraints.new('COPY_LOCATION')
        con.target = src
        con.subtarget = pb.name
        con.target_space = 'WORLD'
        con.owner_space = 'WORLD'
print("CONSTRAINTS:", sum(len(pb.constraints) for pb in rig.pose.bones))

scene = bpy.context.scene
scene.frame_start = int(fr[0])
scene.frame_end = int(fr[1])
scene.render.fps = 30

# Bake exactly as Mostafa described: all bones selected, Pose > Animation > Bake Action,
# Visual Keying and Clear Constraints on.
bpy.ops.object.mode_set(mode='POSE')
bpy.ops.pose.select_all(action='SELECT')
bpy.ops.nla.bake(frame_start=scene.frame_start, frame_end=scene.frame_end,
                 only_selected=True, visual_keying=True, clear_constraints=True,
                 clear_parents=False, use_current_action=False, bake_types={'POSE'})
bpy.ops.object.mode_set(mode='OBJECT')
baked = rig.animation_data.action if rig.animation_data else None
print("BAKED_ACTION:", baked.name if baked else None,
      "FRAMES:", tuple(baked.frame_range) if baked else None,
      "FCURVES:", len(baked.fcurves) if baked else 0)
print("CONSTRAINTS_AFTER_BAKE:", sum(len(pb.constraints) for pb in rig.pose.bones))
# The bake has to carry real motion, not a rest pose: report the hips travel.
hip_curves = [fc for fc in baked.fcurves if 'mixamorig:Hips' in fc.data_path and fc.data_path.endswith('location')] if baked else []
for fc in hip_curves:
    vals = [kp.co[1] for kp in fc.keyframe_points]
    print("HIP_LOC[%d] min %.4f max %.4f" % (fc.array_index, min(vals), max(vals)))
rot_curves = [fc for fc in baked.fcurves if fc.data_path.endswith('rotation_quaternion')] if baked else []
print("ROT_CURVES:", len(rot_curves))

# Matte skin, glossy eyes, same as the character pipeline.
skin = bpy.data.materials.new("wolf_skin")
skin.use_nodes = True
sb = skin.node_tree.nodes.get("Principled BSDF")
sb.inputs["Base Color"].default_value = (0.30, 0.20, 0.155, 1.0)
sb.inputs["Roughness"].default_value = 0.88
# A clearcoat with zero roughness makes the body a mirror: glTF carries it as
# KHR_materials_clearcoat and Filament renders the body black against a dark room.
for coat in ("Coat Weight", "Clearcoat"):
    if coat in sb.inputs:
        sb.inputs[coat].default_value = 0.0
human.data.materials.clear()
human.data.materials.append(skin)

# How far does the clip carry the character? A travelling clip walks out of the shot.
scene.frame_set(scene.frame_start)
bpy.context.view_layer.update()
p0 = (rig.matrix_world @ rig.pose.bones["mixamorig:Hips"].matrix).to_translation()
scene.frame_set(scene.frame_end)
bpy.context.view_layer.update()
p1 = (rig.matrix_world @ rig.pose.bones["mixamorig:Hips"].matrix).to_translation()
print("HIP_WORLD_START:", tuple(round(v, 4) for v in p0))
print("HIP_WORLD_END:", tuple(round(v, 4) for v in p1))
print("HIP_TRAVEL:", tuple(round(b - a, 4) for a, b in zip(p0, p1)))

# The source skeleton is only a driver: it leaves the scene before the export, together
# with its action, so the GLB carries exactly one animation.
if baked:
    baked.name = "WolfWalk"
for a in list(bpy.data.actions):
    if a is not baked:
        bpy.data.actions.remove(a)
bpy.data.objects.remove(src, do_unlink=True)

# MPFB keeps helper geometry (clothing proxies, eyelashes, teeth) hidden behind a MASK
# modifier called "Hide helpers". export_apply=False means that mask never reaches the
# GLB, so the helpers shipped as a robe around the body and slabs at the head.
for mo in list(human.modifiers):
    if mo.type == 'MASK':
        bpy.context.view_layer.objects.active = human
        human.select_set(True)
        bpy.ops.object.modifier_apply(modifier=mo.name)
        print("APPLIED_MASK_MODIFIER:", mo.name, "-> tris", sum(len(p.vertices) - 2 for p in human.data.polygons))

for o in list(bpy.data.objects):
    if o.type == 'MESH' and o is not human and o not in added_objects:
        print("PURGED_NON_CHARACTER_MESH:", o.name, tuple(round(v, 3) for v in o.dimensions))
        bpy.data.objects.remove(o, do_unlink=True)
# Reset every pose bone to its rest transform before exporting. The bake leaves the rig
# sitting on the clip's first frame, so each clip shipped a different rest pose and the same
# scene placement landed the skinned meshes somewhere else per clip - the run clip rendered
# an empty room because of exactly that. With the pose cleared, every clip's asset shares one
# rest layout and the animation carries all of the motion.
for pose_bone in rig.pose.bones:
    pose_bone.location = (0.0, 0.0, 0.0)
    pose_bone.rotation_quaternion = (1.0, 0.0, 0.0, 0.0)
    pose_bone.rotation_euler = (0.0, 0.0, 0.0)
    pose_bone.scale = (1.0, 1.0, 1.0)
bpy.context.view_layer.update()
print("POSE_RESET:", len(rig.pose.bones))

# The baked walk carries the Mixamo hips height on top of the MPFB rest pose, so the body
# ends up floating ~1.1 m above the floor. Measure it and put the rig back on the ground.
bpy.context.view_layer.update()
dg = bpy.context.evaluated_depsgraph_get()
ev = human.evaluated_get(dg)
me = ev.to_mesh()
min_z = min((human.matrix_world @ v.co).z for v in me.vertices)
ev.to_mesh_clear()
rig.location.z -= min_z
bpy.context.view_layer.update()
dg = bpy.context.evaluated_depsgraph_get()
ev = human.evaluated_get(dg)
me = ev.to_mesh()
check_z = min((human.matrix_world @ v.co).z for v in me.vertices)
ev.to_mesh_clear()
print("FLOOR_OFFSET:", round(min_z, 4), "-> min z now", round(check_z, 4))

bpy.ops.object.select_all(action='DESELECT')
for o in [human] + added_objects + [rig]:
    o.select_set(True)
bpy.context.view_layer.objects.active = rig
bpy.ops.export_scene.gltf(filepath=os.path.join(out, CLIP_NAME + ".glb"),
                          export_format='GLB', use_selection=True,
                          export_animations=True, export_skins=True,
                          export_image_format='AUTO')
print("GLB_BYTES:", os.path.getsize(os.path.join(out, CLIP_NAME + ".glb")))
print("BAKE_DONE")
