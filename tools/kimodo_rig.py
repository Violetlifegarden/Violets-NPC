import argparse
import ast
import hashlib
import json
from pathlib import Path
import re

import numpy as np

from kimodo_retarget import anatomy_frame, mat_to_quat, quat_to_mat, read_glb


SCHEMA = 1
ORIENTATION_LIMIT_DEG = 1.0


def identity(path):
    path = Path(path).resolve(strict=True)
    return {'path': str(path), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}


def save_new(path, value):
    path = Path(path)
    if not path.parent.is_dir():
        raise ValueError(f'Parent directory does not exist: {path.parent}')
    with path.open('x', encoding='utf-8') as stream:
        json.dump(value, stream, ensure_ascii=False, allow_nan=False, indent=2)
        stream.write('\n')


def load(path):
    with Path(path).open(encoding='utf-8') as stream:
        return json.load(stream)


def unit(value):
    value = np.asarray(value, dtype=float)
    length = np.linalg.norm(value)
    if value.shape != (3,) or not np.isfinite(value).all() or length < 1e-8:
        raise ValueError('Missing or degenerate anatomical direction')
    return value / length


def rotation_part(matrix):
    u, _, vt = np.linalg.svd(np.asarray(matrix))
    rotation = u @ vt
    if np.linalg.det(rotation) <= 0:
        raise ValueError('Mirrored transform unsupported')
    return rotation


def frame(aim, secondary):
    x = unit(aim)
    y = unit(np.asarray(secondary) - x * float(x @ secondary))
    return np.column_stack((x, y, np.cross(x, y)))


def source_profile(root):
    root = Path(root).resolve(strict=True)
    definitions = root / 'kimodo/skeleton/definitions.py'
    reference = root / 'kimodo/assets/skeletons/somaskel77/somaskel77_standard_tpose.bvh'
    evidence = [definitions, reference, root / 'kimodo/skeleton/kinematics.py',
                root / 'docs/source/user_guide/output_formats.md']
    tree = ast.parse(definitions.read_text(encoding='utf-8'))
    cls = next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'SOMASkeleton77')
    assignment = next(n for n in cls.body if isinstance(n, ast.Assign) and
                      any(isinstance(t, ast.Name) and t.id == 'bone_order_names_with_parents' for t in n.targets))
    pairs = ast.literal_eval(assignment.value)
    names = [name for name, _ in pairs]
    if len(names) != 77 or len(set(names)) != 77 or names[0] != 'Hips':
        raise ValueError('Unsupported SOMA joint definition')
    parents = [-1 if parent is None else names.index(parent) for _, parent in pairs]
    text = reference.read_text(encoding='utf-8')
    hierarchy, motion = text.split('MOTION', 1)
    tokens = re.findall(r'[{}]|[^\s{}]+', hierarchy)
    offsets, parent_names, channels = {}, {}, []
    at = 1

    def joint(parent):
        nonlocal at
        kind, name = tokens[at:at + 2]
        at += 2
        if kind not in ('ROOT', 'JOINT') or name in offsets or tokens[at] != '{':
            raise ValueError('Unsupported standard reference BVH hierarchy')
        at += 1
        parent_names[name] = parent
        while tokens[at] != '}':
            token = tokens[at]
            if token == 'OFFSET':
                offsets[name] = np.array(tokens[at + 1:at + 4], dtype=float) * 0.01
                at += 4
            elif token == 'CHANNELS':
                count = int(tokens[at + 1])
                channels.extend((name, c) for c in tokens[at + 2:at + 2 + count])
                at += count + 2
            elif token == 'JOINT':
                joint(name)
            else:
                raise ValueError(f'Unsupported standard reference token: {token}')
        at += 1
    joint(None)
    lines = [line.strip() for line in motion.splitlines() if line.strip()]
    if lines[0] != 'Frames: 1' or not lines[1].startswith('Frame Time:'):
        raise ValueError('Fixed reference must contain one documented zero pose')
    values = np.array(' '.join(lines[2:]).split(), dtype=float)
    if len(values) != len(channels) or not np.isfinite(values).all():
        raise ValueError('Invalid fixed reference channels')
    if any(value != 0 for (_, channel), value in zip(channels, values) if channel.endswith('rotation')):
        raise ValueError('Fixed standard reference rotations are not zero')
    positions = {}
    for name, offset in offsets.items():
        parent = parent_names[name]
        positions[name] = offset + (positions[parent] if parent is not None else 0)
    for name, parent in pairs:
        if parent_names.get(name) != (parent if parent is not None else 'Root'):
            raise ValueError(f'BVH and SOMA hierarchy disagree: {name}')
    rest = np.array([positions[n] - positions['Hips'] for n in names])
    return {'schema_version': SCHEMA, 'kind': 'kimodo_somaskel77_standard_tpose',
            'fps': 30, 'units': 'meters', 'coordinates': 'right-handed Y-up +Z-forward',
            'names': names, 'parents': parents, 'rest_positions': rest.tolist(),
            'rest_world_rotations': np.tile(np.eye(3), (77, 1, 1)).tolist(),
            'standing_hips_height': float(-rest[:, 1].min()),
            'orientation_reference': 'standard T BVH zero rotations; canonical NPZ FK, not SEED or mesh bind',
            'evidence': [identity(p) for p in evidence]}


class Hierarchy:
    def __init__(self, gltf):
        self.nodes = gltf['nodes']
        self.parents = [-1] * len(self.nodes)
        for i, node in enumerate(self.nodes):
            for child in node.get('children', []):
                if type(child) is not int or not 0 <= child < len(self.nodes) or self.parents[child] != -1:
                    raise ValueError('Invalid child or multiple node parents')
                self.parents[child] = i
        self.order, seen, active = [], set(), set()

        def visit(i):
            if i in active:
                raise ValueError('Cyclic node hierarchy')
            if i in seen:
                return
            active.add(i)
            if self.parents[i] >= 0:
                visit(self.parents[i])
            active.remove(i)
            seen.add(i)
            self.order.append(i)
        for i in range(len(self.nodes)):
            visit(i)
        self.local, self.local_rotations, self.local_scales = [], [], []
        for node in self.nodes:
            if 'matrix' in node:
                if any(k in node for k in ('translation', 'rotation', 'scale')):
                    raise ValueError('Node mixes matrix and TRS')
                matrix = np.asarray(node['matrix'], dtype=float).reshape(4, 4, order='F')
            else:
                q = np.asarray(node.get('rotation', [0, 0, 0, 1]), dtype=float)
                if q.shape != (4,) or abs(np.linalg.norm(q) - 1) > 1e-4:
                    raise ValueError('Non-unit rest quaternion')
                matrix = np.eye(4)
                matrix[:3, :3] = quat_to_mat(q) @ np.diag(node.get('scale', [1, 1, 1]))
                matrix[:3, 3] = node.get('translation', [0, 0, 0])
            if not np.isfinite(matrix).all() or not np.allclose(matrix[3], [0, 0, 0, 1]):
                raise ValueError('Invalid rest transform')
            lengths = np.linalg.norm(matrix[:3, :3], axis=0)
            if min(lengths) <= 1e-8:
                raise ValueError('Singular rest transform')
            rotation = matrix[:3, :3] / lengths
            if not np.allclose(rotation.T @ rotation, np.eye(3), atol=1e-5) or np.linalg.det(rotation) <= 0:
                raise ValueError('Mirrored or sheared rest transform unsupported')
            self.local.append(matrix)
            self.local_rotations.append(rotation)
            self.local_scales.append(lengths)
        self.bind = self.fk({})

    def fk(self, channels, f=0):
        world = np.empty((len(self.nodes), 4, 4))
        for i in self.order:
            local = self.local[i].copy()
            if (i, 'rotation') in channels:
                local[:3, :3] = quat_to_mat(channels[i, 'rotation'][f]) @ np.diag(self.local_scales[i])
            if (i, 'translation') in channels:
                local[:3, 3] = channels[i, 'translation'][f]
            if (i, 'scale') in channels:
                rotation = local[:3, :3] / np.linalg.norm(local[:3, :3], axis=0)
                local[:3, :3] = rotation @ np.diag(channels[i, 'scale'][f])
            p = self.parents[i]
            world[i] = world[p] @ local if p >= 0 else local
        return world


def skeleton_key(gltf):
    value = {'nodes': [{k: n[k] for k in ('name', 'children', 'matrix', 'translation', 'rotation', 'scale') if k in n}
                       for n in gltf['nodes']], 'skins': gltf.get('skins', []), 'scenes': gltf.get('scenes', [])}
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def asset_key(gltf, accessor_count, view_count):
    value = {k: v for k, v in gltf.items() if k not in ('animations', 'buffers', 'accessors', 'bufferViews')}
    value['accessors'] = gltf.get('accessors', [])[:accessor_count]
    value['bufferViews'] = gltf.get('bufferViews', [])[:view_count]
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def skin_report(gltf, binary, rig):
    components = {5121: 'u1', 5123: '<u2', 5126: '<f4'}
    widths = {'MAT4': 16, 'VEC4': 4}

    def accessor(index):
        item = gltf['accessors'][index]
        if item.get('sparse') is not None or item['componentType'] not in components:
            raise ValueError('Unsupported skin accessor')
        view = gltf['bufferViews'][item['bufferView']]
        if view.get('buffer', 0) != 0 or gltf['buffers'][0].get('uri'):
            raise ValueError('External skin buffer unsupported')
        width, count = widths[item['type']], item['count']
        dtype = np.dtype(components[item['componentType']])
        stride = view.get('byteStride', dtype.itemsize * width)
        offset = view.get('byteOffset', 0) + item.get('byteOffset', 0)
        if count <= 0 or offset < 0 or stride < width * dtype.itemsize or offset + (count - 1) * stride + width * dtype.itemsize > len(binary):
            raise ValueError('Invalid skin accessor bounds')
        value = np.ndarray((count, width), dtype=dtype, buffer=binary, offset=offset, strides=(stride, dtype.itemsize)).copy()
        if item.get('normalized'):
            value = value.astype(float) / np.iinfo(dtype).max
        if not np.isfinite(value).all():
            raise ValueError('Nonfinite skin data')
        return value

    usage = {}
    residual = 0.
    for mesh_node, node in enumerate(gltf['nodes']):
        if 'skin' not in node or 'mesh' not in node:
            continue
        skin = gltf['skins'][node['skin']]
        joints = skin['joints']
        if not joints or any(type(i) is not int or not 0 <= i < len(rig.nodes) for i in joints):
            raise ValueError('Invalid skin joint nodes')
        inverses = accessor(skin['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1) if 'inverseBindMatrices' in skin else np.tile(np.eye(4), (len(joints), 1, 1))
        if len(inverses) != len(joints):
            raise ValueError('Skin inverse bind count mismatch')
        for primitive in gltf['meshes'][node['mesh']]['primitives']:
            attributes = primitive['attributes']
            for key in attributes:
                if not key.startswith('JOINTS_'):
                    continue
                weights = accessor(attributes['WEIGHTS_' + key[7:]])
                slots = accessor(attributes[key]).astype(int)
                if weights.shape != slots.shape or np.min(weights) < 0 or np.max(slots) >= len(joints):
                    raise ValueError('Invalid skin weights or joint slots')
                for slot in np.unique(slots[weights > 0]):
                    joint = joints[int(slot)]
                    usage[joint] = usage.get(joint, 0) + int(np.count_nonzero((slots == slot) & (weights > 0)))
                    check = rig.bind[joint] @ inverses[slot] - rig.bind[mesh_node]
                    residual = max(residual, float(np.max(np.abs(check))))
    if not usage:
        raise ValueError('Actor has no weighted skin joints')
    if residual > 1e-3:
        raise ValueError(f'Static skin bind residual exceeds 0.001 node units: {residual}')
    return {'max_static_bind_residual': residual,
            'weighted_nodes': [{'node': i, 'name': rig.nodes[i].get('name'), 'positive_weight_references': count}
                               for i, count in sorted(usage.items())],
            'visual_acceptance': 'not_tested'}


def body_frames(positions, names, mapping):
    p = lambda role: positions[mapping[role]]
    anatomy = anatomy_frame(p('hips'), p('head'), p('leftUpperArm'), p('rightUpperArm'))
    up, forward = anatomy[:, 1], anatomy[:, 2]
    result = {}
    for role in ('hips', 'spine', 'chest', 'neck', 'head'):
        child = {'hips': 'spine', 'spine': 'chest', 'chest': 'neck', 'neck': 'head'}.get(role)
        aim = p(child) - p(role) if child else up
        if np.linalg.norm(aim) < 1e-6:
            aim = up
        result[role] = frame(aim, forward)
    for side in ('left', 'right'):
        hand = p(side + 'Hand')
        along = p(side + 'Middle') - hand
        across = p(side + 'Index') - p(side + 'Little')
        palm = unit(np.cross(along, across))
        for role, child in (('Shoulder', 'UpperArm'), ('UpperArm', 'LowerArm'), ('LowerArm', 'Hand')):
            result[side + role] = frame(p(side + child) - p(side + role), palm)
        result[side + 'Hand'] = frame(along, palm)
        for role, child in (('UpperLeg', 'LowerLeg'), ('LowerLeg', 'Foot')):
            result[side + role] = frame(p(side + child) - p(side + role), forward)
        result[side + 'Foot'] = frame(p(side + 'Toes') - p(side + 'Foot'), up)
        result[side + 'Toes'] = frame(p(side + 'Toes') - p(side + 'Foot'), up)
    return anatomy, result


SOURCE_NAMES = {
    'hips': 'Hips', 'spine': 'Spine1', 'chest': 'Chest', 'neck': 'Neck2', 'head': 'Head',
    'leftShoulder': 'LeftShoulder', 'leftUpperArm': 'LeftArm', 'leftLowerArm': 'LeftForeArm', 'leftHand': 'LeftHand',
    'rightShoulder': 'RightShoulder', 'rightUpperArm': 'RightArm', 'rightLowerArm': 'RightForeArm', 'rightHand': 'RightHand',
    'leftUpperLeg': 'LeftLeg', 'leftLowerLeg': 'LeftShin', 'leftFoot': 'LeftFoot', 'leftToes': 'LeftToeBase',
    'rightUpperLeg': 'RightLeg', 'rightLowerLeg': 'RightShin', 'rightFoot': 'RightFoot', 'rightToes': 'RightToeBase',
    **{side + part: prefix + 'Hand' + finger + '1'
       for side, prefix in (('left', 'Left'), ('right', 'Right'))
       for part, finger in (('Middle', 'Middle'), ('Index', 'Index'), ('Little', 'Pinky'))},
}


def actor_profile(model, config, mapping, source):
    gltf, binary = read_glb(model)
    rig = Hierarchy(gltf)
    scale_ratios = [float(max(s) / min(s)) for s in rig.local_scales]
    if max(scale_ratios) > 1 + 1e-4:
        raise ValueError('Nonuniform scale exceeds the declared roundoff-only support (ratio 1.0001)')
    index = {}
    for role, name in mapping.items():
        matches = [i for i, n in enumerate(rig.nodes) if n.get('name') == name]
        if len(matches) != 1:
            raise ValueError(f'Bone is missing or ambiguous: {role}={name}')
        index[role] = matches[0]
    if set(index) != set(SOURCE_NAMES) or len(set(index.values())) != len(index):
        raise ValueError('Actor mapping must contain unique complete body and palm landmarks')
    for side in ('left', 'right'):
        for parent_role, child_role in (('UpperArm', 'LowerArm'), ('LowerArm', 'Hand'), ('UpperLeg', 'LowerLeg'), ('LowerLeg', 'Foot'), ('Foot', 'Toes')):
            parent, child = index[side + parent_role], index[side + child_role]
            while child >= 0 and child != parent:
                child = rig.parents[child]
            if child != parent:
                raise ValueError(f'Anatomical chain is not ancestral: {side}{parent_role}')
    for i in index.values():
        if 'matrix' in rig.nodes[i]:
            raise ValueError('Animated actor nodes must use TRS, not matrix')
    for animation in gltf.get('animations', []):
        for channel in animation.get('channels', []):
            target = channel['target']
            i = target.get('node')
            if i is not None and (type(i) is not int or not 0 <= i < len(rig.nodes)):
                raise ValueError('Existing animation has invalid target node')
            if i is not None and 'matrix' in rig.nodes[i] and target['path'] in ('rotation', 'translation', 'scale'):
                raise ValueError('Existing animation targets a matrix node with TRS')
    skin = skin_report(gltf, binary, rig)
    source_index = {role: source['names'].index(name) for role, name in SOURCE_NAMES.items()}
    src_positions = np.asarray(source['rest_positions'])
    src_anatomy, src_frames = body_frames(src_positions, source['names'], source_index)
    target_positions = rig.bind[:, :3, 3]
    tgt_anatomy, tgt_frames = body_frames(target_positions, None, index)
    align = tgt_anatomy @ src_anatomy.T
    bones = {}
    for role in src_frames:
        i, s = index[role], source_index[role]
        rotation = rotation_part(rig.bind[i, :3, :3])
        bones[role] = {'node': i, 'name': rig.nodes[i].get('name'), 'source_joint': s,
                       'source_frame': src_frames[role].tolist(),
                       'material_frame': (rotation.T @ tgt_frames[role]).tolist(),
                       'rest_world_rotation': rotation.tolist()}
    hips, head = index['hips'], index['head']
    scale = (np.linalg.norm(target_positions[head] - target_positions[hips]) /
             np.linalg.norm(src_positions[source_index['head']] - src_positions[source_index['hips']]))
    cfg = load(config)
    if not np.isfinite([cfg.get('scale', 1), cfg.get('yaw_offset', 0), cfg.get('ground_offset_y', 0)]).all() or cfg.get('scale', 1) <= 0:
        raise ValueError('Invalid actor placement configuration')
    return {'schema_version': SCHEMA, 'kind': 'calibrated_humanoid', 'model': identity(model),
            'skeleton_sha256': skeleton_key(gltf), 'binary_sha256': hashlib.sha256(binary).hexdigest(),
            'binary_byte_length': len(binary),
            'asset_identity': {'sha256': asset_key(gltf, len(gltf.get('accessors', [])), len(gltf.get('bufferViews', []))),
                               'accessor_count': len(gltf.get('accessors', [])), 'view_count': len(gltf.get('bufferViews', [])),
                               'existing_animations': gltf.get('animations', [])},
            'source_sha256': hashlib.sha256(json.dumps(source, sort_keys=True).encode()).hexdigest(),
            'placement': {k: cfg.get(k, default) for k, default in (('id', ''), ('scale', 1), ('yaw_offset', 0), ('ground_offset_y', 0))},
            'config': identity(config), 'alignment': align.tolist(), 'body_scale': float(scale), 'bones': bones,
            'scale_support': {'max_local_axis_ratio': max(scale_ratios), 'limit': 1.0001,
                              'policy': 'preserve exact affine transforms; polar orientation, roundoff-only anisotropy'},
            'landmarks': {role: {'node': i, 'name': rig.nodes[i].get('name')} for role, i in index.items()},
            'skin': skin,
            'auxiliary_strategy': {'policy': 'retain rest local transform and inherit animated ancestors',
                                   'weighted_unmapped': [n for n in skin['weighted_nodes'] if n['node'] not in {b['node'] for b in bones.values()}],
                                   'limitations': 'no recovered MMD constraints or custom twist distribution; deformation requires visual review'},
            'root_policy': {'translation': 'hips absolute height above fixed source rest floor; preserve XZ in clip space',
                            'heading': 'source full hips rotation; no separate entity movement or heading extraction',
                            'ground_correction': 'none', 'contact_solver': 'not_implemented'},
            'capabilities': {'body_orientation': 'numeric_candidate', 'palms_and_feet': 'numeric_candidate',
                             'fingers': 'rest_only', 'auxiliary_bones': 'inherit_rest_local',
                             'contacts': 'not_certified', 'skin_deformation': 'visual_review_required', 'game': 'not_tested'},
            'existing_clips': [a.get('name') for a in gltf.get('animations', [])], 'certified': False}


def validate_profiles(source, actor, gltf):
    if source['schema_version'] != SCHEMA or actor['schema_version'] != SCHEMA:
        raise ValueError('Unsupported profile schema')
    if actor['source_sha256'] != hashlib.sha256(json.dumps(source, sort_keys=True).encode()).hexdigest():
        raise ValueError('Actor profile belongs to another source reference')
    if actor['skeleton_sha256'] != skeleton_key(gltf):
        raise ValueError('Actor skeleton identity changed')
    if source.get('kind') == 'kimodo_somaskel77_standard_tpose':
        required = {role for role in SOURCE_NAMES if not role.endswith(('Middle', 'Index', 'Little'))}
        if set(actor['bones']) != required:
            raise ValueError('Production actor profile must contain the complete body role set')
        for role, bone in actor['bones'].items():
            s = bone['source_joint']
            if type(s) is not int or not 0 <= s < len(source['names']) or source['names'][s] != SOURCE_NAMES[role]:
                raise ValueError(f'Production source role mismatch: {role}')
        rest = np.asarray(source['rest_world_rotations'])
        if rest.shape != (77, 3, 3) or not np.isfinite(rest).all() or not np.allclose(rest, np.eye(3), atol=1e-8):
            raise ValueError('Canonical zero reference must have identity world rotations')
    matrices = [actor['alignment']]
    nodes = []
    for role, bone in actor['bones'].items():
        i, s = bone['node'], bone['source_joint']
        if type(i) is not int or not 0 <= i < len(gltf['nodes']) or gltf['nodes'][i].get('name') != bone['name']:
            raise ValueError(f'Actor node identity changed: {role}')
        if type(s) is not int or not 0 <= s < len(source['names']):
            raise ValueError(f'Invalid source joint: {role}')
        if 'matrix' in gltf['nodes'][i]:
            raise ValueError('Animated actor nodes must use TRS, not matrix')
        nodes.append(i)
        matrices.extend([bone['source_frame'], bone['material_frame']])
    if len(nodes) != len(set(nodes)) or not np.isfinite(actor['body_scale']) or actor['body_scale'] <= 0:
        raise ValueError('Duplicate driven nodes or invalid body scale')
    for matrix in matrices:
        matrix = np.asarray(matrix)
        if matrix.shape != (3, 3) or not np.isfinite(matrix).all() or not np.allclose(matrix.T @ matrix, np.eye(3), atol=1e-5) or abs(np.linalg.det(matrix) - 1) > 1e-5:
            raise ValueError('Calibration frames must be proper rotations')


def motion(path, source):
    with np.load(path, allow_pickle=False) as data:
        joints = np.asarray(data['posed_joints'], dtype=float)
        rotations = np.asarray(data['global_rot_mats'], dtype=float)
        if joints.ndim == 4 and joints.shape[0] == 1:
            joints, rotations = joints[0], rotations[0]
        if joints.ndim != 3 or joints.shape[1:] != (77, 3) or len(joints) < 2 or rotations.shape != (len(joints), 77, 3, 3):
            raise ValueError('Expected SOMA77 positions and full world rotations, at least two frames')
        if not np.isfinite(joints).all() or not np.isfinite(rotations).all():
            raise ValueError('Nonfinite motion')
        if np.max(np.abs(rotations @ rotations.swapaxes(-1, -2) - np.eye(3))) > 1e-3 or np.max(np.abs(np.linalg.det(rotations) - 1)) > 1e-3:
            raise ValueError('Motion contains invalid rotations')
        positions = np.asarray(source['rest_positions'])
        for i, parent in enumerate(source['parents']):
            if parent >= 0:
                expected = rotations[:, parent] @ (positions[i] - positions[parent])
                if np.max(np.linalg.norm(joints[:, i] - joints[:, parent] - expected, axis=1)) > 2e-4:
                    raise ValueError(f'Motion does not use the declared canonical reference: {source["names"][i]}')
        for key in ('times', 'timestamps'):
            if key in data and not np.allclose(data[key], np.arange(len(joints)) / 30, rtol=0, atol=2e-6):
                raise ValueError('Motion timestamps must be 30Hz')
    return joints, rotations


def solve(gltf, source, actor, joints, rotations, travel=1.0):
    validate_profiles(source, actor, gltf)
    if not np.isfinite(travel) or travel < 0:
        raise ValueError('Invalid XZ travel factor')
    rig = Hierarchy(gltf)
    align = np.array(actor['alignment'])
    bones = {b['node']: b for b in actor['bones'].values()}
    count = len(joints)
    result = {(i, 'rotation'): np.empty((count, 4)) for i in bones}
    hips = actor['bones']['hips']['node']
    result[hips, 'translation'] = np.empty((count, 3))
    bind_hips = rig.bind[hips, :3, 3]
    source_origin = np.array([0., source['standing_hips_height'], 0.])
    for f in range(count):
        world_rotations, world_transforms = {}, {}
        for i in rig.order:
            parent = rig.parents[i]
            parent_rotation = world_rotations[parent] if parent >= 0 else np.eye(3)
            parent_matrix = world_transforms[parent] if parent >= 0 else np.eye(4)
            local = rig.local[i].copy()
            if i in bones:
                bone = bones[i]
                desired = align @ rotations[f, bone['source_joint']] @ np.array(bone['source_frame']) @ np.array(bone['material_frame']).T
                local_rotation = parent_rotation.T @ desired
                quaternion = mat_to_quat(local_rotation)
                if f and quaternion @ result[i, 'rotation'][f - 1] < 0:
                    quaternion = -quaternion
                result[i, 'rotation'][f] = quaternion
                local[:3, :3] = local_rotation @ np.diag(rig.local_scales[i])
            else:
                local_rotation = rig.local_rotations[i]
            if i == hips:
                delta = joints[f, 0] - source_origin
                delta[[0, 2]] *= travel
                wanted = bind_hips + actor['body_scale'] * (align @ delta)
                local[:3, 3] = np.linalg.solve(parent_matrix, np.r_[wanted, 1])[:3]
                result[i, 'translation'][f] = local[:3, 3]
            world_rotations[i] = parent_rotation @ local_rotation
            world_transforms[i] = parent_matrix @ local
    return result


def main():
    parser = argparse.ArgumentParser(description='Create fixed source or actor calibration profiles without generating motion or modifying models.')
    sub = parser.add_subparsers(dest='operation', required=True)
    source = sub.add_parser('source')
    source.add_argument('--kimodo-root', required=True)
    source.add_argument('--out', required=True)
    actor = sub.add_parser('actor')
    actor.add_argument('--model', required=True)
    actor.add_argument('--config', required=True)
    actor.add_argument('--mapping', required=True)
    actor.add_argument('--source-profile', required=True)
    actor.add_argument('--out', required=True)
    args = parser.parse_args()
    if args.operation == 'source':
        profile = source_profile(args.kimodo_root)
    else:
        profile = actor_profile(args.model, args.config, load(args.mapping), load(args.source_profile))
    save_new(args.out, profile)
    print(args.out)


if __name__ == '__main__':
    main()
