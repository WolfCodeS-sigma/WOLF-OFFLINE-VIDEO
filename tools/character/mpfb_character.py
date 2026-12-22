import bpy, addon_utils, os, math
addon_utils.enable("bl_ext.user_default.mpfb", default_set=True, persistent=True)
from bl_ext.user_default.mpfb.services import HumanService, AssetService

out = "/tmp/mpfb-char"
os.makedirs(out, exist_ok=True)
bpy.ops.object.select_all(action='SELECT'); bpy.ops.object.delete()

def find_asset(sub, typ, needle):
    d = AssetService.get_asset_list(sub, typ)
    for name, meta in d.items():
        if needle.lower() in name.lower():
            for key, val in meta.items():
                if isinstance(val, str) and ('/' in val or '\\' in val):
                    return name, val
            return name, meta
    return None, None

bpy.ops.mpfb.create_human()
human = [o for o in bpy.data.objects if o.type == 'MESH' and o.name.startswith('Human')][0]
bpy.context.view_layer.objects.active = human; human.select_set(True)
if human.data.shape_keys:
    bpy.ops.object.shape_key_remove(all=True)
print("HUMAN_TRIS:", sum(len(p.vertices) - 2 for p in human.data.polygons))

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
print("BONES:", len(rig.data.bones))
mod = human.modifiers.new(name="decimate", type='DECIMATE')
mod.ratio = 24000.0 / float(tris)
bpy.context.view_layer.objects.active = human; human.select_set(True)
bpy.ops.object.modifier_apply(modifier=mod.name)
print("HUMAN_TRIS_AFTER:", sum(len(p.vertices) - 2 for p in human.data.polygons))
# Textures dominate the GLB size, so cap them before the export.
for img in bpy.data.images:
    try:
        if img.size[0] > 512 or img.size[1] > 512:
            img.scale(min(img.size[0], 512), min(img.size[1], 512))
            print("IMAGE_SCALED:", img.name, img.size[0], img.size[1])
    except Exception as exc:
        print("IMAGE_SKIP:", img.name, exc)
total = sum(sum(len(p.vertices) - 2 for p in o.data.polygons) for o in bpy.data.objects if o.type == 'MESH')
print("TOTAL_TRIS:", total)

# MPFB keeps helper geometry (clothing proxies, eyelashes, teeth) hidden behind a MASK
# modifier called "Hide helpers". export_apply=False means that mask never reaches the
# GLB, so the helpers shipped as a robe around the body and slabs at the head.
for mo in list(human.modifiers):
    if mo.type == 'MASK':
        bpy.context.view_layer.objects.active = human
        human.select_set(True)
        bpy.ops.object.modifier_apply(modifier=mo.name)
        print("APPLIED_MASK_MODIFIER:", mo.name, "-> tris", sum(len(p.vertices) - 2 for p in human.data.polygons))

# MPFB leaves a 2 m icosphere proxy in the scene; exporting it puts the character
# inside a ball (that is what made the Filament frames read as a robe).
for o in list(bpy.data.objects):
    if o.type == 'MESH' and o is not human and o not in added_objects:
        print("PURGED_NON_CHARACTER_MESH:", o.name, tuple(round(v, 3) for v in o.dimensions))
        bpy.data.objects.remove(o, do_unlink=True)
bpy.ops.object.select_all(action='DESELECT')
for o in [human] + added_objects + [rig]:
    o.select_set(True)
bpy.context.view_layer.objects.active = human
bpy.ops.export_scene.gltf(filepath=os.path.join(out, "wolf-character.glb"), export_format='GLB',
                          use_selection=True, export_apply=False,
                          export_image_format='AUTO')
print("GLB_BYTES:", os.path.getsize(os.path.join(out, "wolf-character.glb")))

# --- decimate the clothes so the whole character fits the triangle budget ----
for o in list(bpy.data.objects):
    if o.type == 'MESH' and o != human:
        t = sum(len(p.vertices) - 2 for p in o.data.polygons)
        name = o.name.lower()
        if "suit" in name:
            target = 4200.0
        elif "boot" in name or "shoe" in name:
            target = 8000.0
        elif "eye" in name:
            target = 1000.0
        else:
            target = 6000.0
        if t > target:
            m = o.modifiers.new(name="dec", type='DECIMATE')
            m.ratio = target / float(t)
            bpy.context.view_layer.objects.active = o
            bpy.ops.object.select_all(action='DESELECT'); o.select_set(True)
            bpy.ops.object.modifier_apply(modifier=m.name)
            print("DECIMATED_CLOTHES:", o.name, t, "->", sum(len(p.vertices) - 2 for p in o.data.polygons))
# Textures dominate the GLB size, so cap them before the export.
for img in bpy.data.images:
    try:
        if img.size[0] > 512 or img.size[1] > 512:
            img.scale(min(img.size[0], 512), min(img.size[1], 512))
            print("IMAGE_SCALED:", img.name, img.size[0], img.size[1])
    except Exception as exc:
        print("IMAGE_SKIP:", img.name, exc)
# Matte skin last: adding a clothes asset re-applies the library skin, so this has to win.
skin = bpy.data.materials.new("wolf_skin")
skin.use_nodes = True
sb = skin.node_tree.nodes.get("Principled BSDF")
sb.inputs["Base Color"].default_value = (0.30, 0.20, 0.155, 1.0)
sb.inputs["Roughness"].default_value = 0.88
if "Specular IOR Level" in sb.inputs:
    sb.inputs["Specular IOR Level"].default_value = 0.2
human.data.materials.clear()
human.data.materials.append(skin)
print("SKIN_SLOTS:", len(human.data.materials))
# Glossy eyes: roughness 0.05 is what breaks the mannequin look (Mostafa, 12:58 PM).
for o in bpy.data.objects:
    if o.type == 'MESH' and 'high-poly' in o.name.lower():
        eye = bpy.data.materials.new("wolf_eye")
        eye.use_nodes = True
        eb = eye.node_tree.nodes.get("Principled BSDF")
        eb.inputs["Base Color"].default_value = (0.05, 0.05, 0.06, 1.0)
        eb.inputs["Roughness"].default_value = 0.05
        if "Specular IOR Level" in eb.inputs:
            eb.inputs["Specular IOR Level"].default_value = 1.0
        o.data.materials.clear()
        o.data.materials.append(eye)
        print("EYE_MATERIAL:", o.name)
total = sum(sum(len(p.vertices) - 2 for p in o.data.polygons) for o in bpy.data.objects if o.type == 'MESH')
print("TOTAL_TRIS_FINAL:", total)
# MPFB leaves a 2 m icosphere proxy in the scene; exporting it puts the character
# inside a ball (that is what made the Filament frames read as a robe).
for o in list(bpy.data.objects):
    if o.type == 'MESH' and o is not human and o not in added_objects:
        print("PURGED_NON_CHARACTER_MESH:", o.name, tuple(round(v, 3) for v in o.dimensions))
        bpy.data.objects.remove(o, do_unlink=True)
bpy.ops.object.select_all(action='DESELECT')
for o in [human] + added_objects + [rig]:
    o.select_set(True)
bpy.context.view_layer.objects.active = human
bpy.ops.export_scene.gltf(filepath=os.path.join(out, "wolf-character.glb"), export_format='GLB',
                          use_selection=True, export_apply=False,
                          export_image_format='AUTO')
print("GLB_BYTES_FINAL:", os.path.getsize(os.path.join(out, "wolf-character.glb")))

# --- render three angles ----------------------------------------------------
bpy.ops.mesh.primitive_plane_add(size=10, location=(0, 0, 0))
floor = bpy.context.active_object
fm = bpy.data.materials.new("floor")
fm.use_nodes = True
fm.node_tree.nodes.get("Principled BSDF").inputs["Base Color"].default_value = (0.05, 0.05, 0.06, 1.0)
floor.data.materials.append(fm)

key_data = bpy.data.lights.new("key", type='AREA')
key_data.energy = 1200
key_data.size = 1.2
key_data.color = (0.62, 0.72, 1.0)
key = bpy.data.objects.new("key", key_data)
key.location = (1.8, -1.6, 2.7)
bpy.context.collection.objects.link(key)
rim_data = bpy.data.lights.new("rim", type='AREA')
rim_data.energy = 700
rim_data.size = 1.0
rim_data.color = (1.0, 0.55, 0.35)
rim = bpy.data.objects.new("rim", rim_data)
rim.location = (-1.9, 2.0, 2.2)
bpy.context.collection.objects.link(rim)

cam_data = bpy.data.cameras.new("cam")
cam_data.lens = 55
cam = bpy.data.objects.new("cam", cam_data)
bpy.context.collection.objects.link(cam)
bpy.context.scene.camera = cam

scene = bpy.context.scene
scene.render.engine = 'CYCLES'
scene.cycles.device = 'CPU'
scene.cycles.samples = 32
scene.cycles.use_denoising = True
scene.render.resolution_x = 480
scene.render.resolution_y = 720
scene.world.node_tree.nodes["Background"].inputs[0].default_value = (0.02, 0.024, 0.034, 1.0)

for i, ang in enumerate([0, 35, -35]):
    rad = math.radians(ang)
    cam.location = (3.2 * math.sin(rad), -3.2 * math.cos(rad), 1.35)
    cam.rotation_euler = (math.radians(85), 0, rad)
    scene.render.filepath = os.path.join(out, "char-%02d.png" % i)
    bpy.ops.render.render(write_still=True)
print("CHAR_RENDERED")
