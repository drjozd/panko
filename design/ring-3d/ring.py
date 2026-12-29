"""Panko ring 3D model: builds the ring, renders it in the three colours, exports a .glb.

Usage: python3 ring.py OUT_DIR [size_px] [samples] [colour ...]
Dimensions in millimetres, taken as proportions from the Large black ring (inner about 21 mm, band 8 mm wide).
"""
import bpy, bmesh, math, sys, os
from mathutils import Vector

OUT = sys.argv[1]
SIZE = int(sys.argv[2]) if len(sys.argv) > 2 else 640
SAMPLES = int(sys.argv[3]) if len(sys.argv) > 3 else 96
WANT = [a for a in sys.argv[4:] if not a.startswith("--")] or ["black", "silver", "rose_gold"]

R_IN, R_SHELL_IN, R_OUT, HALF_W = 10.5, 12.35, 13.1, 4.0
SEG = 192

COLOURS = {
    # base colour, roughness
    "black": ((0.012, 0.012, 0.014), 0.16),
    "silver": ((0.80, 0.80, 0.81), 0.12),
    "rose_gold": ((0.90, 0.56, 0.44), 0.13),
}


def revolve(name, profile, a0=0.0, a1=2 * math.pi, seg=SEG, smooth=True):
    """Revolve a closed (r, z) profile around Z. A part arc gets end caps."""
    full = abs((a1 - a0) - 2 * math.pi) < 1e-6
    bm = bmesh.new()
    rings = []
    n = seg if full else seg + 1
    for i in range(n):
        a = a0 + (a1 - a0) * i / seg
        rings.append([bm.verts.new((r * math.cos(a), r * math.sin(a), z)) for r, z in profile])
    m = len(profile)
    for i in range(seg if full else seg):
        A, B = rings[i], rings[(i + 1) % n]
        for j in range(m):
            bm.faces.new((A[j], B[j], B[(j + 1) % m], A[(j + 1) % m]))
    if not full:
        bm.faces.new(list(reversed(rings[0])))
        bm.faces.new(rings[-1])
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)
    bm.free()
    ob = bpy.data.objects.new(name, me)
    bpy.context.collection.objects.link(ob)
    if smooth:
        for p in me.polygons:
            p.use_smooth = True
        mod = ob.modifiers.new("edge", "EDGE_SPLIT")
        mod.split_angle = math.radians(40)
    return ob


def rounded(points, radius, steps=6):
    """Round every corner of a closed (r, z) polygon."""
    out = []
    n = len(points)
    for i in range(n):
        p0, p1, p2 = Vector(points[i - 1]), Vector(points[i]), Vector(points[(i + 1) % n])
        r = radius[i] if isinstance(radius, (list, tuple)) else radius
        if r <= 0:
            out.append(tuple(p1))
            continue
        d0, d1 = (p0 - p1).normalized(), (p2 - p1).normalized()
        a, b = p1 + d0 * r, p1 + d1 * r
        for s in range(steps + 1):
            t = s / steps
            q = (1 - t) ** 2 * a + 2 * t * (1 - t) * p1 + t ** 2 * b
            out.append((q.x, q.y))
    return out


def mat_metal(name, col, rough):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*col, 1)
    b.inputs["Metallic"].default_value = 1.0
    b.inputs["Roughness"].default_value = rough
    if name == "black":  # dark glossy coating over steel, like the real ring
        b.inputs["Metallic"].default_value = 0.6
        b.inputs["Coat Weight"].default_value = 1.0
        b.inputs["Coat Roughness"].default_value = 0.05
    return m


def mat_plain(name, col, rough=0.5, metallic=0.0, emit=None, strength=0.0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*col, 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metallic
    if emit:
        b.inputs["Emission Color"].default_value = (*emit, 1)
        b.inputs["Emission Strength"].default_value = strength
    return m


def mat_resin():
    m = bpy.data.materials.new("resin")
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (0.93, 0.95, 0.96, 1)
    b.inputs["Roughness"].default_value = 0.03
    b.inputs["IOR"].default_value = 1.5
    b.inputs["Transmission Weight"].default_value = 1.0
    return m


def arc_box(name, r0, r1, z0, z1, a_mid, a_span, mat, seg=24, rad=0.06):
    prof = rounded([(r0, z0), (r1, z0), (r1, z1), (r0, z1)], rad, 3)
    ob = revolve(name, prof, a_mid - a_span / 2, a_mid + a_span / 2, seg)
    ob.data.materials.append(mat)
    return ob


def build(shell_mat):
    parts = []
    # Metal shell: flat outer face, chamfered shoulders, a thin lip on each side.
    shell = rounded([
        (R_SHELL_IN, -HALF_W), (R_OUT - 0.42, -HALF_W), (R_OUT, -HALF_W + 0.75),
        (R_OUT, HALF_W - 0.75), (R_OUT - 0.42, HALF_W), (R_SHELL_IN, HALF_W),
    ], [0.02, 0.12, 0.25, 0.25, 0.12, 0.02], 5)
    ob = revolve("shell", shell)
    ob.data.materials.append(shell_mat)
    parts.append(ob)

    # Clear resin lining, gently domed toward the finger (comfort fit).
    e = 0.012
    resin = rounded([
        (R_SHELL_IN - e, -HALF_W + e), (R_SHELL_IN - e, HALF_W - e),
        (R_IN + 0.25, HALF_W - e), (R_IN, HALF_W - 1.3), (R_IN, -HALF_W + 1.3), (R_IN + 0.25, -HALF_W + e),
    ], [0.02, 0.02, 0.5, 0.9, 0.9, 0.5], 6)
    ob = revolve("resin", resin)
    ob.data.materials.append(mat_resin())
    parts.append(ob)

    pcb = mat_plain("pcb", (0.02, 0.05, 0.035), 0.45)
    copper = mat_plain("gold_pads", (0.83, 0.62, 0.25), 0.3, 1.0)
    chip = mat_plain("chip", (0.015, 0.015, 0.018), 0.35)
    tin = mat_plain("tin", (0.62, 0.62, 0.64), 0.35, 1.0)
    cell = mat_plain("battery", (0.55, 0.56, 0.58), 0.4, 1.0)
    white = mat_plain("silk", (0.85, 0.85, 0.83), 0.6)
    green = mat_plain("led_green", (0.1, 0.5, 0.15), 0.3, emit=(0.1, 1.0, 0.25), strength=0.25)
    red = mat_plain("led_red", (0.5, 0.08, 0.05), 0.3, emit=(1.0, 0.1, 0.05), strength=0.15)
    dark = mat_plain("photodiode", (0.03, 0.02, 0.05), 0.15)

    rp = R_SHELL_IN - 0.25  # PCB outer radius
    D = math.radians
    # Flexible board around most of the ring, the curved battery fills the rest.
    parts.append(arc_box("board", rp - 0.14, rp, -2.9, 2.9, D(90), D(235), pcb, 96, 0.03))
    parts.append(arc_box("battery", rp - 1.05, rp, -3.0, 3.0, D(270), D(112), cell, 64, 0.3))
    # Sensor island (the part that faces the finger pad): photodiode between two lights.
    parts.append(arc_box("sensor_pd", rp - 0.75, rp - 0.14, -1.0, 1.0, D(90), D(9), dark, 8))
    parts.append(arc_box("led_g1", rp - 0.6, rp - 0.14, -0.55, 0.55, D(78), D(4.5), green, 6))
    parts.append(arc_box("led_g2", rp - 0.6, rp - 0.14, -0.55, 0.55, D(102), D(4.5), green, 6))
    parts.append(arc_box("led_r", rp - 0.6, rp - 0.14, -2.2, -1.4, D(90), D(4.5), red, 6))
    # Chips and small parts along the board.
    for i, (a, span, z0, z1, h, m) in enumerate([
        (128, 17, -1.6, 1.6, 0.75, chip),   # the Bluetooth chip
        (150, 9, -2.2, -0.2, 0.6, chip),
        (150, 6, 0.6, 2.2, 0.5, tin),
        (165, 4, -1.0, 1.0, 0.45, tin),
        (52, 12, -1.3, 1.3, 0.7, chip),    # motion sensor
        (36, 5, -2.2, -0.9, 0.45, tin),
        (36, 5, 0.9, 2.2, 0.45, tin),
        (22, 7, -1.2, 1.2, 0.55, chip),
    ]):
        parts.append(arc_box(f"part{i}", rp - 0.14 - h, rp - 0.14, z0, z1, D(a), D(span), m, 10))
    for i, a in enumerate(range(-20, 201, 7)):
        if 70 < a < 110 or 118 < a < 160 or 44 < a < 60:
            continue
        parts.append(arc_box(f"pad{i}", rp - 0.2, rp - 0.14, 2.3, 2.7, D(a), D(2.2), copper, 3, 0.0))
        parts.append(arc_box(f"cap{i}", rp - 0.42, rp - 0.14, -2.7, -2.25, D(a + 2), D(2.6), white if i % 3 else tin, 3, 0.02))
    return parts


def look_at(ob, target):
    d = Vector(target) - ob.location
    ob.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()


def softbox(name, loc, size, power, target=(0, 0, 0), col=(1, 1, 1)):
    l = bpy.data.lights.new(name, "AREA")
    l.shape = "RECTANGLE"
    l.size, l.size_y = size
    l.energy = power
    l.color = col
    ob = bpy.data.objects.new(name, l)
    ob.location = loc
    look_at(ob, target)
    bpy.context.collection.objects.link(ob)
    return ob


def scene_setup():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.unit_settings.scale_length = 0.001
    sc.render.engine = "CYCLES"
    sc.cycles.samples = SAMPLES
    sc.cycles.use_denoising = True
    sc.cycles.max_bounces = 14
    sc.cycles.transmission_bounces = 12
    sc.cycles.glossy_bounces = 8
    sc.cycles.caustics_refractive = False
    sc.cycles.caustics_reflective = False
    sc.render.film_transparent = True
    sc.render.resolution_x = sc.render.resolution_y = SIZE
    sc.render.image_settings.file_format = "PNG"
    sc.render.image_settings.color_mode = "RGBA"
    sc.view_settings.view_transform = "Standard"
    sc.view_settings.look = "None"
    # World: a soft studio gradient, so the metal has something to mirror.
    w = bpy.data.worlds.new("studio")
    w.use_nodes = True
    nt = w.node_tree
    bg = nt.nodes["Background"]
    tc = nt.nodes.new("ShaderNodeTexCoord")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    mr = nt.nodes.new("ShaderNodeMapRange")
    nt.links.new(tc.outputs["Generated"], sep.inputs[0])
    nt.links.new(sep.outputs["Z"], mr.inputs["Value"])
    mr.inputs["From Min"].default_value = -1
    mr.inputs["From Max"].default_value = 1
    nt.links.new(mr.outputs[0], ramp.inputs[0])
    e = ramp.color_ramp.elements
    e[0].position, e[0].color = 0.0, (0.30, 0.30, 0.31, 1)
    e[1].position, e[1].color = 1.0, (0.95, 0.95, 0.97, 1)
    mid = ramp.color_ramp.elements.new(0.5)
    mid.color = (0.42, 0.42, 0.44, 1)
    nt.links.new(ramp.outputs[0], bg.inputs["Color"])
    bg.inputs["Strength"].default_value = 0.6
    sc.world = w
    return sc


def main():
    os.makedirs(OUT, exist_ok=True)
    sc = scene_setup()
    mats = {k: mat_metal(k, *v) for k, v in COLOURS.items()}
    parts = build(mats["black"])
    root = bpy.data.objects.new("PankoRing", None)
    bpy.context.collection.objects.link(root)
    for p in parts:
        p.parent = root
    # Lying on its side, tipped toward the viewer like the old photo, sensor at the far inside wall.
    root.rotation_euler = (math.radians(0), 0, math.radians(8))

    cam_d = bpy.data.cameras.new("cam")
    cam_d.lens = 112
    cam = bpy.data.objects.new("cam", cam_d)
    cam.location = (0, -78, 62)
    look_at(cam, (0, 0.5, -0.6))
    bpy.context.collection.objects.link(cam)
    sc.camera = cam

    softbox("key", (-45, -35, 70), (60, 60), 1.3e5)
    softbox("rim", (55, 50, 35), (30, 80), 1.0e5)
    softbox("top", (0, 10, 95), (50, 50), 0.5e5)
    # Tall narrow lights low in front: they draw the bright streaks down the band.
    softbox("streak_l", (-46, -58, -52), (9, 60), 0.32e5, (0, 0, 0))
    softbox("streak_r", (52, -52, -52), (4, 60), 0.14e5, (0, 0, 0))
    softbox("under", (0, -70, -60), (160, 30), 0.1e5, (0, 0, 0))

    shell = bpy.data.objects["shell"]
    for name in WANT:
        shell.data.materials[0] = mats[name]
        sc.render.filepath = os.path.join(OUT, f"ring_{name}.png")
        bpy.ops.render.render(write_still=True)
        print("rendered", name)

    if "--no-glb" not in sys.argv:
        for o in bpy.data.objects:
            o.select_set(o in parts or o is root)
        shell.data.materials[0] = mats["black"]
        bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "panko-ring.glb"), use_selection=True, export_apply=True)


main()
