import bpy, math
from mathutils import Vector

MPFB = "app/src/main/assets/character/mpfb-human-mixamo.glb"
WALK = "app/src/main/assets/character/wolf-character-walk.glb"
DST = "evidence/rig/mpfb-walk-rigged.glb"

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=MPFB)
arm = next(o for o in bpy.data.objects if o.type == 'ARMATURE')
meshes = [o for o in bpy.data.objects if o.type == 'MESH' and len(o.data.vertices) > 1000]
arm.data.pose_position = 'REST'
print("MPFB arm", arm.name, "bones", len(arm.data.bones), "meshes", [m.name for m in meshes])

for m in meshes:
    for mod in list(m.modifiers):
        if mod.type == 'ARMATURE':
            m.modifiers.remove(mod)
    m.vertex_groups.clear()
    m.parent = None

def seg_dist(p, a, b):
    ab = b - a
    L2 = ab.dot(ab)
    if L2 <= 1e-12:
        return (p - a).length
    t = max(0.0, min(1.0, (p - a).dot(ab) / L2))
    return (p - (a + ab * t)).length

for m in meshes:
    mod = m.modifiers.new(name="Armature", type='ARMATURE')
    mod.object = arm
    bones = [(b.name, b.head_local.copy(), b.tail_local.copy(), b.length) for b in arm.data.bones if b.use_deform]
    groups = {name: m.vertex_groups.new(name=name) for name, _, _, _ in bones}
    for v in m.data.vertices:
        p = m.matrix_world @ v.co
        # Inverse-distance weights over the four nearest bones, limited to bones within 2.5x the
        # nearest one so the left leg cannot pull the right. An envelope test alone left most of
        # the body on the thighs and the root; the falloff here spreads the skin over every bone
        # the vertex is actually near.
        dists = sorted(((seg_dist(p, head, tail), name) for name, head, tail, length in bones))
        nearest = dists[0][0]
        scored = [(1.0 / (d * d + 1e-6), name) for d, name in dists[:4] if d <= max(0.05, nearest * 2.5)]
        total = sum(s for s, _ in scored)
        if total <= 0.0:
            groups[dists[0][1]].add([v.index], 1.0, 'REPLACE')
            continue
        for s, name in scored:
            groups[name].add([v.index], s / total, 'REPLACE')
    m.parent = arm
    m.matrix_parent_inverse = arm.matrix_world.inverted()
print("WEIGHTS done")

# The demo asset's own clips are poses, not performances: the walk clip in it barely moves a bone
# (two frames twelve apart render almost identically). The walk asset in the same tree is rigged
# with the same mixamo skeleton and its WolfWalk is a real cycle, so the cycle is retargeted onto
# this character by bone name - no MPFB rebuild, no new asset.
before = set(bpy.data.objects)
bpy.ops.import_scene.gltf(filepath=WALK)
walk_objs = [o for o in bpy.data.objects if o not in before]
walk_arm = next(o for o in walk_objs if o.type == 'ARMATURE')
clips = {a.name: a for a in bpy.data.actions if a.name.endswith('_Armature') or a.name in ('WolfWalk', 'WolfStand')}
print("WALK actions", list(clips.keys()))
for o in walk_objs:
    bpy.data.objects.remove(o, do_unlink=True)

arm.animation_data_create()
# Exactly two clips leave this file. Copies first, then every other action goes: the first export
# carried six (WolfWalk, WolfWalk.001, WolfWalk_Human.rig, ...) because the imported rig's own
# actions stayed in the blend, and the app picks the first name that contains "Walk" - which was
# one of the duplicates.
for name, action in list(clips.items()):
    copied = action.copy()
    copied.name = 'WolfWalk' if 'Walk' in name else ('WolfStand' if 'Stand' in name else name)
    copied.use_fake_user = True
    print("CLIP", copied.name, "fcurves", len(copied.fcurves))
for action in list(bpy.data.actions):
    if action.name not in ('WolfWalk', 'WolfStand'):
        print("DROP action", action.name)
        bpy.data.actions.remove(action)

walk = bpy.data.actions.get('WolfWalk')
arm.data.pose_position = 'POSE'
arm.animation_data.action = walk
dg = bpy.context.evaluated_depsgraph_get()
def sample(f):
    bpy.context.scene.frame_set(f)
    dg.update()
    pts = []
    for m in meshes:
        ev = m.evaluated_get(dg)
        me = ev.to_mesh()
        pts.extend([ev.matrix_world @ v.co for v in me.vertices])
        ev.to_mesh_clear()
    return pts
a = sample(1); b = sample(12)
if a and len(a) == len(b):
    d = [(x - y).length for x, y in zip(a, b)]
    print("DEFORM max %.4f mean %.4f m" % (max(d), sum(d) / len(d)))
heads = {b.name: b.head.copy() for b in arm.pose.bones}
bpy.context.scene.frame_set(1); bpy.context.view_layer.update()
h1 = {b.name: b.head.copy() for b in arm.pose.bones}
bpy.context.scene.frame_set(12); bpy.context.view_layer.update()
h12 = {b.name: b.head.copy() for b in arm.pose.bones}
moved = sum(1 for k in h1 if (h1[k]-h12[k]).length > 0.005)
print("BONES_MOVED", moved, "of", len(h1))

arm.data.pose_position = 'REST'
arm.animation_data.action = None
bpy.context.scene.frame_set(1)
bpy.context.view_layer.update()
bpy.ops.object.select_all(action='DESELECT')
for o in bpy.data.objects:
    o.select_set(True)
bpy.ops.export_scene.gltf(filepath=DST, export_format='GLB', export_animations=True,
                          export_animation_mode='ACTIONS', export_skins=True, use_selection=True)
print("EXPORTED", DST)
