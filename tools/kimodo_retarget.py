"""Retarget a Kimodo SOMA motion onto the arms.glb rig and append it as a glTF clip.

Kimodo writes somaskel77 poses (posed_joints: world joint positions, global_rot_mats: world
rotation per joint). arms.glb carries the standard Mixamo bone set every NPC rig in the mod
borrows clips from, so baking the motion here makes it playable on any rig with those names.

Retarget method: frame 0 is the reference stance. The target's reference pose is solved
swing-only from frame 0's joint directions (so a T-posed rig starts in the clip's hanging-arm
stance), then every later frame applies the source's per-bone world rotation delta from frame 0
on top of that reference. The delta keeps the twist about each bone's aim axis - a body falling
on its back and one falling face down have almost the same spine aim and differ only by that
twist.

Hips translation is carried as a translation channel, scaled by the rigs' head-to-hips length
ratio. A clip named with `@0.3` shortens its XZ travel to 30% (the vertical drop is never
scaled): a knockback generated on its own flies too far back for a tackler starting at a
believable distance to land on the body, so the victim's slide is baked down.

Usage (the numpy here is the Kimodo venv's):
    D:/kimodo/venv/Scripts/python.exe tools/kimodo_retarget.py \
        --clip tackle_face_down=D:/kimodo/samples/kimodo-soma-rp-v1.2/tackle_face_down.npz \
        --clip tackled_on_back=D:/kimodo/samples/kimodo-soma-rp-v1.2/tackled_on_back.npz@0.3

Writes run/models/arms.glb in place, keeping its meshes, skeleton and existing clips.
"""

import argparse
import json
import math
import struct
import sys

import numpy as np

# somaskel77 index order (kimodo.skeleton.build_skeleton(77)).
J = {
    "Hips": 0, "Spine1": 1, "Spine2": 2, "Chest": 3, "Neck1": 4, "Neck2": 5,
    "Head": 6, "HeadEnd": 7,
    "LeftShoulder": 11, "LeftArm": 12, "LeftForeArm": 13, "LeftHand": 14,
    "RightShoulder": 39, "RightArm": 40, "RightForeArm": 41, "RightHand": 42,
    "LeftLeg": 67, "LeftShin": 68, "LeftFoot": 69, "LeftToeBase": 70, "LeftToeEnd": 71,
    "RightLeg": 72, "RightShin": 73, "RightFoot": 74, "RightToeBase": 75, "RightToeEnd": 76,
}

# target bone -> (source joint, source joint giving the bone's aim, target child giving the rest aim)
# A third entry of None means "leaf": aim along the bone from its parent on both rigs.
BONES = [
    ("mixamorig_Hips", "Hips", "Spine1", "mixamorig_Spine"),
    ("mixamorig_Spine", "Spine1", "Spine2", "mixamorig_Chest"),
    ("mixamorig_Chest", "Chest", "Neck1", "mixamorig_Neck"),
    ("mixamorig_Neck", "Neck2", "Head", "mixamorig_Head"),
    ("mixamorig_Head", "Head", "HeadEnd", "mixamorig_HeadTop_End"),
    ("mixamorig_LeftShoulder", "LeftShoulder", "LeftArm", "mixamorig_LeftArm"),
    ("mixamorig_LeftArm", "LeftArm", "LeftForeArm", "mixamorig_LeftForeArm"),
    ("mixamorig_LeftForeArm", "LeftForeArm", "LeftHand", "mixamorig_LeftHand"),
    ("mixamorig_LeftHand", "LeftHand", None, None),
    ("mixamorig_RightShoulder", "RightShoulder", "RightArm", "mixamorig_RightArm"),
    ("mixamorig_RightArm", "RightArm", "RightForeArm", "mixamorig_RightForeArm"),
    ("mixamorig_RightForeArm", "RightForeArm", "RightHand", "mixamorig_RightHand"),
    ("mixamorig_RightHand", "RightHand", None, None),
    ("mixamorig_LeftUpLeg", "LeftLeg", "LeftShin", "mixamorig_LeftLeg"),
    ("mixamorig_LeftLeg", "LeftShin", "LeftFoot", "mixamorig_LeftFoot"),
    ("mixamorig_LeftFoot", "LeftFoot", "LeftToeBase", "mixamorig_LeftToeBase"),
    ("mixamorig_LeftToeBase", "LeftToeBase", None, None),
    ("mixamorig_RightUpLeg", "RightLeg", "RightShin", "mixamorig_RightLeg"),
    ("mixamorig_RightLeg", "RightShin", "RightFoot", "mixamorig_RightFoot"),
    ("mixamorig_RightFoot", "RightFoot", "RightToeBase", "mixamorig_RightToeBase"),
    ("mixamorig_RightToeBase", "RightToeBase", None, None),
]
BONE_PARENT = {
    "mixamorig_Hips": None,
    "mixamorig_Spine": "mixamorig_Hips",
    "mixamorig_Chest": "mixamorig_Spine",
    "mixamorig_Neck": "mixamorig_Chest",
    "mixamorig_Head": "mixamorig_Neck",
    "mixamorig_LeftShoulder": "mixamorig_Chest",
    "mixamorig_LeftArm": "mixamorig_LeftShoulder",
    "mixamorig_LeftForeArm": "mixamorig_LeftArm",
    "mixamorig_LeftHand": "mixamorig_LeftForeArm",
    "mixamorig_RightShoulder": "mixamorig_Chest",
    "mixamorig_RightArm": "mixamorig_RightShoulder",
    "mixamorig_RightForeArm": "mixamorig_RightArm",
    "mixamorig_RightHand": "mixamorig_RightForeArm",
    "mixamorig_LeftUpLeg": "mixamorig_Hips",
    "mixamorig_LeftLeg": "mixamorig_LeftUpLeg",
    "mixamorig_LeftFoot": "mixamorig_LeftLeg",
    "mixamorig_LeftToeBase": "mixamorig_LeftFoot",
    "mixamorig_RightUpLeg": "mixamorig_Hips",
    "mixamorig_RightLeg": "mixamorig_RightUpLeg",
    "mixamorig_RightFoot": "mixamorig_RightLeg",
    "mixamorig_RightToeBase": "mixamorig_RightFoot",
}
SRC_PARENT = {
    "LeftHand": "LeftForeArm", "RightHand": "RightForeArm",
    "LeftToeBase": "LeftFoot", "RightToeBase": "RightFoot",
}
ORDER = [b[0] for b in BONES]
FPS = 30


def read_glb(path):
    with open(path, "rb") as stream:
        data = stream.read()
    magic, version, _ = struct.unpack("<III", data[:12])
    assert magic == 0x46546C67 and version == 2, path
    off, gltf, binary = 12, None, b""
    while off < len(data):
        length, kind = struct.unpack("<II", data[off:off + 8])
        payload = data[off + 8:off + 8 + length]
        if kind == 0x4E4F534A:
            gltf = json.loads(payload)
        elif kind == 0x004E4942:
            binary = bytearray(payload)
        off += 8 + length
    return gltf, binary


def write_glb(path, gltf, binary):
    js = json.dumps(gltf, separators=(",", ":")).encode()
    js += b" " * (-len(js) % 4)
    binary = bytes(binary)
    binary += b"\0" * (-len(binary) % 4)
    total = 12 + 8 + len(js) + 8 + len(binary)
    with open(path, "wb") as f:
        f.write(struct.pack("<III", 0x46546C67, 2, total))
        f.write(struct.pack("<II", len(js), 0x4E4F534A))
        f.write(js)
        f.write(struct.pack("<II", len(binary), 0x004E4942))
        f.write(binary)


def quat_to_mat(q):
    x, y, z, w = q
    return np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ])


def mat_to_quat(m):
    tr = m[0, 0] + m[1, 1] + m[2, 2]
    if tr > 0:
        s = math.sqrt(tr + 1.0) * 2
        q = np.array([(m[2, 1] - m[1, 2]) / s, (m[0, 2] - m[2, 0]) / s,
                      (m[1, 0] - m[0, 1]) / s, 0.25 * s])
    elif m[0, 0] > m[1, 1] and m[0, 0] > m[2, 2]:
        s = math.sqrt(1.0 + m[0, 0] - m[1, 1] - m[2, 2]) * 2
        q = np.array([0.25 * s, (m[0, 1] + m[1, 0]) / s,
                      (m[0, 2] + m[2, 0]) / s, (m[2, 1] - m[1, 2]) / s])
    elif m[1, 1] > m[2, 2]:
        s = math.sqrt(1.0 + m[1, 1] - m[0, 0] - m[2, 2]) * 2
        q = np.array([(m[0, 1] + m[1, 0]) / s, 0.25 * s,
                      (m[1, 2] + m[2, 1]) / s, (m[0, 2] - m[2, 0]) / s])
    else:
        s = math.sqrt(1.0 + m[2, 2] - m[0, 0] - m[1, 1]) * 2
        q = np.array([(m[0, 2] + m[2, 0]) / s, (m[1, 2] + m[2, 1]) / s,
                      0.25 * s, (m[1, 0] - m[0, 1]) / s])
    return q / np.linalg.norm(q)


def quat_mul(a, b):
    x1, y1, z1, w1 = a
    x2, y2, z2, w2 = b
    return np.array([
        w1 * x2 + x1 * w2 + y1 * z2 - z1 * y2,
        w1 * y2 - x1 * z2 + y1 * w2 + z1 * x2,
        w1 * z2 + x1 * y2 - y1 * x2 + z1 * w2,
        w1 * w2 - x1 * x2 - y1 * y2 - z1 * z2,
    ])


def quat_between(a, b):
    a = a / np.linalg.norm(a)
    b = b / np.linalg.norm(b)
    c = np.cross(a, b)
    w = 1.0 + float(a @ b)
    if w < 1e-8:
        axis = np.cross(a, [1.0, 0.0, 0.0])
        if np.linalg.norm(axis) < 1e-6:
            axis = np.cross(a, [0.0, 1.0, 0.0])
        axis /= np.linalg.norm(axis)
        return np.array([axis[0], axis[1], axis[2], 0.0])
    q = np.array([c[0], c[1], c[2], w])
    return q / np.linalg.norm(q)


def node_local(node):
    t = np.array(node.get("translation", [0.0, 0.0, 0.0]), dtype=np.float64)
    r = np.array(node.get("rotation", [0.0, 0.0, 0.0, 1.0]), dtype=np.float64)
    return t, r


def target_rest(gltf):
    nodes = gltf["nodes"]
    index = {n.get("name"): i for i, n in enumerate(nodes)}
    skeleton = index["Skeleton_v3"]
    pos, rot, local_t, local_r = {}, {}, {}, {}
    stack = [(skeleton, np.zeros(3), np.array([0.0, 0.0, 0.0, 1.0]))]
    while stack:
        i, parent_pos, parent_rot = stack.pop()
        t, r = node_local(nodes[i])
        local_t[i], local_r[i] = t, r
        world_rot = quat_mul(parent_rot, r)
        world_pos = parent_pos + quat_to_mat(parent_rot) @ t
        rot[i], pos[i] = world_rot, world_pos
        for c in nodes[i].get("children", []):
            stack.append((c, world_pos, world_rot))
    return nodes, index, pos, rot, local_t, local_r


def anatomy_frame(hips, head, left, right):
    side = left - right
    side /= np.linalg.norm(side)
    up = head - hips
    up -= side * float(up @ side)
    up /= np.linalg.norm(up)
    forward = np.cross(side, up)
    return np.column_stack([side, up, forward])


def source_aim(joints, bone, aim, src_parent):
    if aim is not None:
        v = joints[J[aim]] - joints[J[bone]]
    else:
        v = joints[J[bone]] - joints[J[src_parent]]
    return v / np.linalg.norm(v)


def build_clip(gltf, index, pos, rot, local_t, local_r, joints, grot, name, travel_scale):
    frames = joints.shape[0]
    nodes = gltf["nodes"]

    src_frame = anatomy_frame(joints[0, J["Hips"]], joints[0, J["Head"]],
                              joints[0, J["LeftArm"]], joints[0, J["RightArm"]])
    tgt_frame = anatomy_frame(pos[index["mixamorig_Hips"]], pos[index["mixamorig_Head"]],
                              pos[index["mixamorig_LeftArm"]], pos[index["mixamorig_RightArm"]])
    align = tgt_frame @ src_frame.T

    # Rest data: world rotation, rest aim, aim expressed in the bone's own frame.
    rest_world, aim_local = {}, {}
    for bone, src, aim, child in BONES:
        i = index[bone]
        rest_world[bone] = quat_to_mat(rot[i])
        if child is not None:
            direction = pos[index[child]] - pos[i]
        else:
            direction = pos[i] - pos[index[BONE_PARENT[bone]]]
        direction /= np.linalg.norm(direction)
        aim_local[bone] = rest_world[bone].T @ direction

    # Reference stance: swing-only solve of clip frame 0 onto the target's rest pose.
    ref_world = {}
    for bone, src, aim, child in BONES:
        parent = BONE_PARENT[bone]
        parent_world = ref_world[parent] if parent else np.eye(3)
        src_parent = SRC_PARENT.get(src)
        wanted = align @ source_aim(joints[0], src, aim, src_parent)
        have = parent_world @ (quat_to_mat(local_r[index[bone]]) @ aim_local[bone])
        # The swing is a world rotation; it has to be applied to the bone's rest world rotation
        # before converting back into the parent's frame. Pre-multiplying it onto the local quat
        # applies it in the parent's frame instead, which only agrees when the parent is upright.
        desired = quat_to_mat(quat_between(have, wanted)) @ parent_world @ quat_to_mat(local_r[index[bone]])
        local = mat_to_quat(parent_world.T @ desired)
        local /= np.linalg.norm(local)
        ref_world[bone] = parent_world @ quat_to_mat(local)

    # Per frame: source world rotation delta from frame 0 drives the reference world pose.
    quats = {bone: [] for bone in ORDER}
    for t in range(frames):
        world = {}
        for bone, src, aim, child in BONES:
            s = J[src]
            delta = grot[t, s] @ grot[0, s].T
            desired = align @ delta @ align.T @ ref_world[bone]
            parent = BONE_PARENT[bone]
            parent_world = world[parent] if parent else np.eye(3)
            q = mat_to_quat(parent_world.T @ desired)
            if quats[bone] and float(q @ quats[bone][-1]) < 0:
                q = -q
            quats[bone].append(q)
            world[bone] = parent_world @ quat_to_mat(q)

    # Hips translation: frame-0 delta, mapped into the rig and scaled by body size.
    scale = (np.linalg.norm(pos[index["mixamorig_Head"]] - pos[index["mixamorig_Hips"]])
             / np.linalg.norm(joints[0, J["Head"]] - joints[0, J["Hips"]]))
    hips_rest = local_t[index["mixamorig_Hips"]]
    translations = []
    for t in range(frames):
        delta = joints[t, J["Hips"]] - joints[0, J["Hips"]]
        delta = np.array([delta[0] * travel_scale, delta[1], delta[2] * travel_scale])
        translations.append(hips_rest + scale * (align @ delta))

    # Ground the reference stance. The hips translation is relative to frame 0, so a clip that opens in a
    # crouch (the kimodo fight sets all do) keeps the target at its standing hips height while the legs
    # copy the crouch, which leaves the feet hovering. Drop the whole clip by the amount the frame-0 pose
    # misses the rig's own bind toe height.
    def lowest_toe(frame):
        world, position = {}, {}
        for bone, src, aim, child in BONES:
            i = index[bone]
            parent = BONE_PARENT[bone]
            parent_world = world[parent] if parent else np.eye(3)
            parent_pos = position[parent] if parent else np.zeros(3)
            local_offset = translations[frame] if bone == "mixamorig_Hips" else local_t[i]
            world[bone] = parent_world @ quat_to_mat(quats[bone][frame])
            position[bone] = parent_pos + parent_world @ local_offset
        return min(position["mixamorig_LeftToeBase"][1], position["mixamorig_RightToeBase"][1])

    bind_low = min(pos[index["mixamorig_LeftToeBase"]][1],
                   pos[index["mixamorig_RightToeBase"]][1])
    drop = bind_low - lowest_toe(0)
    for p in translations:
        p[1] += drop
    # Deeper crouches later in a clip sink further than the frame-0 stance did on the shorter source legs.
    # Lift the hips per frame by whatever keeps the lower toe at the bind height, never pushing it down.
    for t in range(frames):
        deficit = bind_low - lowest_toe(t)
        if deficit > 0:
            translations[t][1] += deficit

    # Sanity report: skeleton FK at start / middle / end, face normal from chest anatomy.
    report = []
    for t in (0, frames // 2, frames - 1):
        world, position = {}, {}
        for bone, src, aim, child in BONES:
            i = index[bone]
            parent = BONE_PARENT[bone]
            parent_world = world[parent] if parent else np.eye(3)
            parent_pos = position[parent] if parent else np.zeros(3)
            local_offset = translations[t] if bone == "mixamorig_Hips" else local_t[i]
            world[bone] = parent_world @ quat_to_mat(quats[bone][t])
            position[bone] = parent_pos + parent_world @ local_offset
        up = position["mixamorig_Neck"] - position["mixamorig_Hips"]
        side = position["mixamorig_LeftArm"] - position["mixamorig_RightArm"]
        normal = np.cross(side / np.linalg.norm(side), up / np.linalg.norm(up))
        report.append((t, translations[t], float(normal[1] if np.linalg.norm(normal) else 0.0),
                       float(position["mixamorig_Head"][1]), float(position["mixamorig_LeftFoot"][1])))
    return quats, translations, scale, report


def append_clip(gltf, binary, name, quats, translations):
    index = {n.get("name"): i for i, n in enumerate(gltf["nodes"])}
    values = {(index[bone], "rotation"): quats[bone] for bone in ORDER}
    values[index["mixamorig_Hips"], "translation"] = translations
    append_channels(gltf, binary, name, values)


def append_channels(gltf, binary, name, values):
    if any(a.get("name", "").casefold() == name.casefold() for a in gltf.get("animations", [])):
        raise ValueError(f"Clip already exists: {name}")
    count = len(next(iter(values.values())))
    if count < 2 or any(len(v) != count for v in values.values()):
        raise ValueError("Animation channels must have matching frame counts >= 2")
    times = (np.arange(count, dtype=np.float32) / FPS).tolist()
    gltf.setdefault("bufferViews", [])
    gltf.setdefault("accessors", [])

    def add_accessor(values, typ, count):
        payload = np.asarray(values, dtype=np.float32).tobytes()
        view = len(gltf["bufferViews"])
        gltf["bufferViews"].append({"buffer": 0, "byteLength": len(payload),
                                    "byteOffset": len(binary)})
        binary.extend(payload)
        while len(binary) % 4:
            binary.append(0)
        acc = {"bufferView": view, "componentType": 5126, "count": count, "type": typ}
        if typ == "SCALAR":
            acc["min"] = [float(min(values))]
            acc["max"] = [float(max(values))]
        gltf["accessors"].append(acc)
        return len(gltf["accessors"]) - 1

    time_acc = add_accessor(times, "SCALAR", len(times))
    samplers, channels = [], []
    for (node, path), samples in values.items():
        if path not in ("rotation", "translation") or not 0 <= node < len(gltf["nodes"]):
            raise ValueError("Unsupported animation target")
        out = add_accessor(samples, "VEC4" if path == "rotation" else "VEC3", len(times))
        samplers.append({"input": time_acc, "interpolation": "LINEAR", "output": out})
        channels.append({"sampler": len(samplers) - 1,
                         "target": {"node": node, "path": path}})
    gltf.setdefault("animations", []).append(
        {"name": name, "channels": channels, "samplers": samplers})
    gltf["buffers"][0]["byteLength"] = len(binary)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--glb", default="run/models/arms.glb")
    ap.add_argument("--clip", action="append", required=True,
                    help="name=path.npz[@travel_scale]; repeat for more clips")
    ap.add_argument("--out", default=None)
    args = ap.parse_args()

    gltf, binary = read_glb(args.glb)
    nodes, index, pos, rot, local_t, local_r = target_rest(gltf)
    existing = {a.get("name") for a in gltf.get("animations", [])}

    for spec in args.clip:
        name, path = spec.split("=", 1)
        travel = 1.0
        if "@" in path:
            path, tail = path.rsplit("@", 1)
            travel = float(tail)
        if name in existing:
            print(f"clip {name} already in {args.glb}; remove it first", file=sys.stderr)
            sys.exit(1)
        existing.add(name)
        if not name.strip() or not math.isfinite(travel) or travel < 0:
            raise ValueError(f"Invalid clip specification: {spec}")
        with np.load(path, allow_pickle=False) as d:
            joints = np.asarray(d["posed_joints"], dtype=np.float64)
            grot = np.asarray(d["global_rot_mats"], dtype=np.float64)
        if joints.ndim != 3 or joints.shape[1:] != (77, 3) or len(joints) < 2:
            raise ValueError(f"{path}: expected posed_joints (T,77,3), T >= 2; got {joints.shape}")
        if grot.shape != (len(joints), 77, 3, 3):
            raise ValueError(f"{path}: global_rot_mats shape does not match posed_joints")
        if not np.isfinite(joints).all() or not np.isfinite(grot).all():
            raise ValueError(f"{path}: source contains non-finite values")
        if (np.max(np.abs(grot @ np.swapaxes(grot, -1, -2) - np.eye(3))) > 1e-3
                or np.max(np.abs(np.linalg.det(grot) - 1)) > 1e-3):
            raise ValueError(f"{path}: source matrices are not rotations")
        quats, translations, scale, report = build_clip(
            gltf, index, pos, rot, local_t, local_r, joints, grot, name, travel)
        append_clip(gltf, binary, name, quats, translations)
        print(f"[clip] {name}: {joints.shape[0]} frames, body scale {scale:.3f}, travel x{travel}")
        for t, hips, forward_y, head_y, foot_y in report:
            face = "face-up" if forward_y > 0.5 else ("face-down" if forward_y < -0.5 else "upright/side")
            print(f"    t={t:3d} hips {np.round(hips, 2)} head.y {head_y:.2f} foot.y {foot_y:.2f} "
                  f"forward.y {forward_y:+.2f} -> {face}")

    out = args.out or args.glb
    write_glb(out, gltf, binary)
    print(f"[glb] {out} ({len(gltf.get('animations', []))} clips, {len(binary)} bytes)")


if __name__ == "__main__":
    main()