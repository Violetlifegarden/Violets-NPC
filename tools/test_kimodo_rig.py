"""Independent painted-axis/SciPy oracles, with a fixed one-degree limit."""

from copy import deepcopy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
from scipy.spatial.transform import Rotation

import kimodo_rig as rig
from kimodo_retarget import append_channels, read_glb, write_glb


LIMIT_DEG = 1.0
AXES = np.eye(3)


def euler(angles):
    return Rotation.from_euler('xyz', angles, degrees=True)


def profile_hash(source):
    return hashlib.sha256(json.dumps(source, sort_keys=True).encode()).hexdigest()


def local_matrix(node, channels=None, f=0, i=0):
    """Independent glTF decoder: SciPy, not kimodo's quaternion conversion."""
    channels = {} if channels is None else channels
    if 'matrix' in node:
        result = np.array(node['matrix'], dtype=float).reshape(4, 4, order='F')
    else:
        result = np.eye(4)
        result[:3, :3] = Rotation.from_quat(node.get('rotation', [0, 0, 0, 1])).as_matrix() * np.array(node.get('scale', [1, 1, 1]))
        result[:3, 3] = node.get('translation', [0, 0, 0])
    scale = np.linalg.norm(result[:3, :3], axis=0)
    if (i, 'rotation') in channels:
        result[:3, :3] = Rotation.from_quat(channels[i, 'rotation'][f]).as_matrix() * scale
    if (i, 'translation') in channels:
        result[:3, 3] = channels[i, 'translation'][f]
    if (i, 'scale') in channels:
        result[:3, :3] = result[:3, :3] / np.linalg.norm(result[:3, :3], axis=0) * channels[i, 'scale'][f]
    return result


def independent_fk(gltf, channels=None, f=0):
    parents = {child: i for i, node in enumerate(gltf['nodes']) for child in node.get('children', [])}
    worlds = {}

    def visit(i):
        if i not in worlds:
            local = local_matrix(gltf['nodes'][i], channels, f, i)
            worlds[i] = visit(parents[i]) @ local if i in parents else local
        return worlds[i]

    return np.array([visit(i) for i in range(len(gltf['nodes']))])


def world_rotation(matrix):
    return matrix[:3, :3] / np.linalg.norm(matrix[:3, :3], axis=0)


def rotation_error(actual, expected):
    return float(np.rad2deg((Rotation.from_matrix(expected).inv() * Rotation.from_matrix(actual)).magnitude()))


def vector_error(actual, expected):
    a, b = np.asarray(actual, dtype=float), np.asarray(expected, dtype=float)
    return float(np.rad2deg(np.arccos(np.clip(a @ b / (np.linalg.norm(a) * np.linalg.norm(b)), -1, 1))))


def canonical_joints(source, rotations, roots):
    """Physical source FK from fixed offsets and independently supplied world rotations."""
    rest = np.array(source['rest_positions'])
    joints = np.empty((len(rotations), len(rest), 3))
    for f in range(len(rotations)):
        for i, parent in enumerate(source['parents']):
            joints[f, i] = roots[f] if parent < 0 else joints[f, parent] + Rotation.from_matrix(rotations[f, parent]).apply(rest[i] - rest[parent])
    return joints


class SmallRig:
    """Hand-authored calibration and material markers independent of the solver."""

    parents = [-1, 0, 1, 2, 3, 4, 5, 2]
    driven = {'hips': (2, 0), 'leftLowerArm': (4, 1), 'leftHand': (6, 2), 'leftFoot': (7, 3)}

    def __init__(self):
        self.alignment = Rotation.from_euler('y', 37, degrees=True)
        self.body_scale = 1.7
        self.anchor = np.array([0.7, 1.6, -0.9])
        angles = [(19, -23, 31), (-14, 29, -17), (11, -28, 16), (24, 13, -21),
                  (-26, 18, 33), (12, -19, 27), (31, 15, -22), (-20, -16, 24)]
        scales = [1.25, 0.9, 1, 1.1, 1, 1, 1, 1]
        names = ['carrier_omega', 'base_offset', 'sacrum_delta', 'torque_relay',
                 'radius_delta', 'sleeve_link', 'carpus_delta', 'tarsus_delta']
        canonical = {2: [0, 0, 0], 3: [0.28, 0.3, 0], 4: [0.6, 0.5, 0],
                     5: [0.82, 0.5, 0], 6: [1.05, 0.5, 0], 7: [0.15, -1, 0]}
        nodes, worlds = [], []
        for i, (name, angle, scale) in enumerate(zip(names, angles, scales)):
            node = {'name': name, 'rotation': euler(angle).as_quat().tolist(), 'scale': [scale] * 3}
            if i < 2:
                node['translation'] = ([0.8, -0.25, 1.1], [-0.2, 0.4, 0.3])[i]
            else:
                desired_position = self.anchor + self.body_scale * self.alignment.apply(canonical[i])
                parent = worlds[self.parents[i]]
                parent_scale = np.linalg.norm(parent[:3, 0])
                node['translation'] = Rotation.from_matrix(world_rotation(parent)).inv().apply((desired_position - parent[:3, 3]) / parent_scale).tolist()
            local = local_matrix(node)
            worlds.append(worlds[self.parents[i]] @ local if self.parents[i] >= 0 else local)
            if i == 0:
                node = {'name': name, 'matrix': local.flatten(order='F').tolist()}
            nodes.append(node)
        for child, parent in enumerate(self.parents):
            if parent >= 0:
                nodes[parent].setdefault('children', []).append(child)
        self.gltf = {'asset': {'version': '2.0'}, 'nodes': nodes, 'scenes': [{'nodes': [0]}],
                     'scene': 0, 'buffers': [{'byteLength': 0}]}
        self.bind = np.array(worlds)
        self.source = {'schema_version': 1, 'kind': 'analytic_fixed_reference', 'fps': 30,
                       'units': 'meters', 'names': ['sacrum', 'radius', 'carpus', 'tarsus'],
                       'parents': [-1, 0, 1, 0], 'rest_positions': [canonical[i] for i in (2, 4, 6, 7)],
                       'rest_world_rotations': np.tile(AXES, (4, 1, 1)).tolist(),
                       'standing_hips_height': 1.0, 'orientation_reference': 'fixed analytic zero pose'}
        bases = {'hips': np.column_stack((AXES[1], AXES[2], AXES[0])),
                 'leftLowerArm': np.diag([1, -1, -1]), 'leftHand': np.diag([1, -1, -1]),
                 'leftFoot': np.column_stack((AXES[2], AXES[1], -AXES[0]))}
        bones = {}
        for role, (i, source_joint) in self.driven.items():
            bind_rotation = Rotation.from_matrix(world_rotation(self.bind[i]))
            source_axes = bases[role]
            local_markers = bind_rotation.inv().apply(self.alignment.apply(source_axes.T)).T
            bones[role] = {'node': i, 'name': names[i], 'source_joint': source_joint,
                           'source_frame': source_axes.tolist(), 'material_frame': local_markers.tolist(),
                           'rest_world_rotation': bind_rotation.as_matrix().tolist()}
        self.actor = {'schema_version': 1, 'kind': 'calibrated_humanoid',
                      'skeleton_sha256': rig.skeleton_key(self.gltf), 'source_sha256': profile_hash(self.source),
                      'alignment': self.alignment.as_matrix().tolist(), 'body_scale': self.body_scale,
                      'bones': bones, 'root_policy': {
                          'translation': 'hips absolute height above fixed source rest floor; preserve XZ in clip space',
                          'ground_correction': 'none', 'contact_solver': 'not_implemented'}}

    def motion(self):
        angles = np.array([
            [[17, -24, 32], [9, 23, -12], [14, -16, 27], [-12, 14, 8]],
            [[-31, 28, 46], [42, -35, 19], [-37, 21, 51], [29, -42, 23]],
            [[75, -13, 106], [-27, 51, 68], [51, 32, -43], [38, 26, -31]],
            [[112, 47, -61], [81, 19, -43], [-66, -28, 12], [64, -33, 45]],
            [[-48, 63, 143], [-53, -41, 97], [83, 44, -19], [-25, 52, 71]],
        ])
        rotations = np.empty((5, 4, 3, 3))
        for f in range(5):
            pose = []
            for i, parent in enumerate(self.source['parents']):
                local = euler(angles[f, i])
                pose.append(pose[parent] * local if parent >= 0 else local)
            rotations[f] = [r.as_matrix() for r in pose]
        roots = np.array([[2.3, 1.0, -1.4], [2.5, 0.65, -1.1], [2.9, 1.8, -0.8],
                          [3.2, 0.2, -0.3], [3.5, -0.15, 0.1]])
        return canonical_joints(self.source, rotations, roots), rotations

    def oracle(self, joints, rotations, travel=1.0):
        """Move bind-pose painted markers; never solve for a local rotation."""
        by_node = {i: joint for i, joint in self.driven.values()}
        output = []
        for f in range(len(joints)):
            worlds = []
            for i, parent in enumerate(self.parents):
                local = local_matrix(self.gltf['nodes'][i])
                world = worlds[parent] @ local if parent >= 0 else local.copy()
                if i in by_node:
                    bind_markers = world_rotation(self.bind[i]).T
                    canonical_markers = self.alignment.inv().apply(bind_markers)
                    posed_markers = Rotation.from_matrix(rotations[f, by_node[i]]).apply(canonical_markers)
                    target_markers = self.alignment.apply(posed_markers)
                    scale = np.linalg.norm(world[:3, :3], axis=0)
                    world[:3, :3] = target_markers.T * scale
                if i == 2:
                    x, y, z = joints[f, 0]
                    displacement = [travel * x, y - 1.0, travel * z]
                    world[:3, 3] = self.anchor + self.body_scale * self.alignment.apply(displacement)
                worlds.append(world)
            output.append(worlds)
        return np.array(output)


# Extra landmarks pad the parser's required 77-joint layout.
BODY = [
    ('hips', 'Hips', None, [0, 0, 0]),
    ('spine', 'Spine1', 'hips', [0, 0.25, 0]),
    ('chest', 'Chest', 'spine', [0, 0.55, 0]),
    ('neck', 'Neck2', 'chest', [0, 0.85, 0]),
    ('head', 'Head', 'neck', [0, 1.15, 0]),
    ('leftShoulder', 'LeftShoulder', 'chest', [0.2, 0.62, 0]),
    ('leftUpperArm', 'LeftArm', 'leftShoulder', [0.35, 0.62, 0]),
    ('leftLowerArm', 'LeftForeArm', 'leftUpperArm', [0.7, 0.62, 0]),
    ('leftHand', 'LeftHand', 'leftLowerArm', [1, 0.62, 0]),
    ('leftMiddle', 'LeftHandMiddle1', 'leftHand', [1.18, 0.62, 0]),
    ('leftIndex', 'LeftHandIndex1', 'leftHand', [1.14, 0.62, 0.06]),
    ('leftLittle', 'LeftHandPinky1', 'leftHand', [1.1, 0.62, -0.06]),
    ('rightShoulder', 'RightShoulder', 'chest', [-0.2, 0.62, 0]),
    ('rightUpperArm', 'RightArm', 'rightShoulder', [-0.35, 0.62, 0]),
    ('rightLowerArm', 'RightForeArm', 'rightUpperArm', [-0.7, 0.62, 0]),
    ('rightHand', 'RightHand', 'rightLowerArm', [-1, 0.62, 0]),
    ('rightMiddle', 'RightHandMiddle1', 'rightHand', [-1.18, 0.62, 0]),
    ('rightIndex', 'RightHandIndex1', 'rightHand', [-1.14, 0.62, -0.06]),
    ('rightLittle', 'RightHandPinky1', 'rightHand', [-1.1, 0.62, 0.06]),
    ('leftUpperLeg', 'LeftLeg', 'hips', [0.15, -0.1, 0]),
    ('leftLowerLeg', 'LeftShin', 'leftUpperLeg', [0.15, -0.55, 0]),
    ('leftFoot', 'LeftFoot', 'leftLowerLeg', [0.15, -1, 0]),
    ('leftToes', 'LeftToeBase', 'leftFoot', [0.15, -1, 0.25]),
    ('rightUpperLeg', 'RightLeg', 'hips', [-0.15, -0.1, 0]),
    ('rightLowerLeg', 'RightShin', 'rightUpperLeg', [-0.15, -0.55, 0]),
    ('rightFoot', 'RightFoot', 'rightLowerLeg', [-0.15, -1, 0]),
    ('rightToes', 'RightToeBase', 'rightFoot', [-0.15, -1, 0.25]),
]


def source77():
    index = {role: i for i, (role, _, _, _) in enumerate(BODY)}
    names = [name for _, name, _, _ in BODY]
    parents = [-1 if parent is None else index[parent] for _, _, parent, _ in BODY]
    points = [point for _, _, _, point in BODY]
    for i in range(77 - len(BODY)):
        names.append(f'Auxiliary{i:02d}')
        parents.append(0)
        points.append([0.005 * i, 0.05 + 0.003 * i, -0.1])
    return {'schema_version': 1, 'kind': 'kimodo_somaskel77_standard_tpose', 'fps': 30,
            'names': names, 'parents': parents, 'rest_positions': points,
            'rest_world_rotations': np.tile(AXES, (77, 1, 1)).tolist(),
            'standing_hips_height': 1.0, 'units': 'meters'}, index


def body_basis(role):
    if role in ('hips', 'spine', 'chest', 'neck', 'head'):
        return np.column_stack((AXES[1], AXES[2], AXES[0]))
    if role.endswith(('UpperLeg', 'LowerLeg')):
        return np.column_stack((-AXES[1], AXES[2], -AXES[0]))
    if role.endswith(('Foot', 'Toes')):
        return np.column_stack((AXES[2], AXES[1], -AXES[0]))
    return np.diag([1, -1, -1]) if role.startswith('left') else np.diag([-1, -1, 1])


def full_actor_gltf(source):
    """Non-Mixamo body with independently specified world positions/orientations."""
    yaw = Rotation.from_euler('y', -28, degrees=True)
    size, origin = 1.8, np.array([0.4, 2.1, -0.7])
    wrapper = np.eye(4)
    wrapper[:3, :3] = euler([21, -16, 34]).as_matrix() * 1.3
    wrapper[:3, 3] = [0.3, -0.2, 0.6]
    nodes = [{'name': 'external_carrier', 'matrix': wrapper.flatten(order='F').tolist()}]
    worlds, node_index, mapping = [wrapper], {}, {}

    def add(name, parent, position, orientation, scale):
        parent_world = worlds[parent]
        parent_rotation = Rotation.from_matrix(world_rotation(parent_world))
        parent_scale = np.linalg.norm(parent_world[:3, 0])
        local_rotation = parent_rotation.inv() * orientation
        local_position = parent_rotation.inv().apply((position - parent_world[:3, 3]) / parent_scale)
        node = {'name': name, 'rotation': local_rotation.as_quat().tolist(),
                'translation': local_position.tolist(), 'scale': [scale / parent_scale] * 3}
        i = len(nodes)
        nodes.append(node)
        nodes[parent].setdefault('children', []).append(i)
        world = np.eye(4)
        world[:3, :3], world[:3, 3] = orientation.as_matrix() * scale, position
        worlds.append(world)
        return i

    for k, (role, _, parent_role, point) in enumerate(BODY):
        parent = node_index[parent_role] if parent_role else 0
        position = origin + size * yaw.apply(point)
        if role == 'leftHand':
            relay_position = (worlds[parent][:3, 3] + position) / 2
            parent = add('unmapped_cuff', parent, relay_position, euler([19, 33, -24]), 1.1)
        orientation = euler([13 + k * 7, -22 + k * 3, 31 - k * 5])
        node_index[role] = add(f'actor_{role}_rivet', parent, position, orientation, 1.1)
        mapping[role] = f'actor_{role}_rivet'
    gltf = {'asset': {'version': '2.0'}, 'nodes': nodes, 'scenes': [{'nodes': [0]}],
            'scene': 0, 'buffers': [{'byteLength': 0}], 'animations': [{'name': 'original_rest', 'channels': [], 'samplers': []}],
            'bufferViews': [], 'accessors': []}
    binary = bytearray()

    def add(values, typ, dtype='<f4'):
        payload = np.asarray(values, dtype=dtype).tobytes()
        gltf['bufferViews'].append({'buffer': 0, 'byteOffset': len(binary), 'byteLength': len(payload)})
        binary.extend(payload)
        binary.extend(b'\0' * (-len(binary) % 4))
        gltf['accessors'].append({'bufferView': len(gltf['bufferViews']) - 1, 'count': len(values),
                                  'componentType': 5123 if dtype == '<u2' else 5126, 'type': typ})
        return len(gltf['accessors']) - 1

    # Inverse binds use mesh-local space, not merely inverse(world).
    skin_joints = list(range(1, len(nodes)))
    points = [np.linalg.solve(wrapper, np.r_[worlds[i][:3, 3], 1])[:3] for i in skin_joints]
    position_accessor = add(points, 'VEC3')
    joint_accessor = add([[slot, 0, 0, 0] for slot in range(len(skin_joints))], 'VEC4', '<u2')
    weight_accessor = add([[1, 0, 0, 0]] * len(skin_joints), 'VEC4')
    inverse_accessor = add([np.linalg.solve(worlds[i], wrapper).flatten(order='F') for i in skin_joints], 'MAT4')
    gltf['skins'] = [{'joints': skin_joints, 'skeleton': node_index['hips'], 'inverseBindMatrices': inverse_accessor}]
    gltf['meshes'] = [{'primitives': [{'mode': 0, 'attributes': {'POSITION': position_accessor,
                                                               'JOINTS_0': joint_accessor, 'WEIGHTS_0': weight_accessor}}]}]
    nodes[0].update({'mesh': 0, 'skin': 0})
    gltf['buffers'][0]['byteLength'] = len(binary)
    return gltf, binary, mapping, np.array(worlds), yaw, size


def accessor_array(gltf, binary, i):
    accessor = gltf['accessors'][i]
    view = gltf['bufferViews'][accessor['bufferView']]
    width = {'SCALAR': 1, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}[accessor['type']]
    dtype = np.dtype({5126: '<f4', 5123: '<u2'}[accessor['componentType']])
    offset = view.get('byteOffset', 0) + accessor.get('byteOffset', 0)
    stride = view.get('byteStride', width * dtype.itemsize)
    values = np.array([np.frombuffer(binary, dtype=dtype, count=width, offset=offset + k * stride)
                       for k in range(accessor['count'])])
    return values[:, 0] if width == 1 else values


class AnalyticRigTests(unittest.TestCase):
    def setUp(self):
        self.fixture = SmallRig()

    def assert_rotation(self, actual, expected, label=''):
        error = rotation_error(actual, expected)
        self.assertLessEqual(error, LIMIT_DEG, f'{label}: world orientation error {error:.6f} deg')

    def assert_pose(self, fixture, channels, joints, rotations, travel=1.0):
        expected = fixture.oracle(joints, rotations, travel)
        for f in range(len(joints)):
            actual = independent_fk(fixture.gltf, channels, f)
            for i in range(len(actual)):
                self.assert_rotation(world_rotation(actual[i]), world_rotation(expected[f, i]), f'frame {f}, node {i}')
                np.testing.assert_allclose(actual[i, :3, 3], expected[f, i, :3, 3], rtol=0, atol=2e-7,
                                           err_msg=f'frame {f}, node {i} position')
                np.testing.assert_allclose(np.linalg.norm(actual[i, :3, :3], axis=0),
                                           np.linalg.norm(expected[f, i, :3, :3], axis=0), rtol=0, atol=2e-7)
                for bone in fixture.actor['bones'].values():
                    if bone['node'] == i:
                        material = np.array(bone['material_frame'])
                        for axis in (0, 1):
                            self.assertLessEqual(vector_error(world_rotation(actual[i]) @ material[:, axis],
                                                             world_rotation(expected[f, i]) @ material[:, axis]), LIMIT_DEG)
        return expected

    def test_fk_decodes_matrix_scales_and_local_translation_in_parent_space(self):
        fx = self.fixture
        channels = {(2, 'translation'): np.array([[0.37, -0.24, 0.53]] * 5),
                    (1, 'rotation'): euler([[9, 31, -27], [-18, 42, 67], [55, -28, 12], [101, 16, -43], [32, 76, 49]]).as_quat(),
                    (3, 'scale'): np.array([[1.2, 1.2, 1.2]] * 5)}
        hierarchy = rig.Hierarchy(fx.gltf)
        np.testing.assert_allclose(hierarchy.bind, fx.bind, atol=2e-12)
        for f in range(5):
            world = hierarchy.fk(channels, f)
            np.testing.assert_allclose(world, independent_fk(fx.gltf, channels, f), atol=2e-12)
            # Nested point transforms catch parent-space mistakes without invoking solve.
            local_point = local_matrix(fx.gltf['nodes'][1], channels, f, 1) @ np.r_[channels[2, 'translation'][f], 1]
            expected_point = local_matrix(fx.gltf['nodes'][0]) @ local_point
            np.testing.assert_allclose(world[2, :, 3], expected_point, atol=2e-12)
        self.assertGreater(np.linalg.norm(world[2, :3, 3] - channels[2, 'translation'][-1]), 0.5)

    def test_multiaxis_parent_conversion_matches_independent_world_and_material_axes(self):
        fx = self.fixture
        joints, rotations = fx.motion()
        before = deepcopy((fx.gltf, fx.source, fx.actor, joints.tolist(), rotations.tolist()))
        channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        self.assert_pose(fx, channels, joints, rotations)
        self.assertEqual(set(channels), {(i, 'rotation') for i, _ in fx.driven.values()} | {(2, 'translation')})
        for (node, path), values in channels.items():
            if path == 'rotation':
                np.testing.assert_allclose(np.linalg.norm(values, axis=1), 1, atol=1e-12)
                self.assertTrue(np.all(np.sum(values[1:] * values[:-1], axis=1) >= 0), node)
        self.assertEqual((fx.gltf, fx.source, fx.actor, joints.tolist(), rotations.tolist()), before)

    def test_pure_twist_preserves_aim_but_rotates_second_material_axis(self):
        fx = self.fixture
        angles = [0, 35, 80, 125, 170]
        rotations = np.tile(AXES, (5, 4, 1, 1))
        rotations[:, 1] = rotations[:, 2] = Rotation.from_euler('x', np.array(angles)[:, None], degrees=True).as_matrix()
        joints = canonical_joints(fx.source, rotations, np.tile([0, 1, 0], (5, 1)))
        np.testing.assert_allclose(joints, np.tile(joints[0], (5, 1, 1)), atol=1e-12)
        channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        expected = self.assert_pose(fx, channels, joints, rotations)
        material = np.array(fx.actor['bones']['leftLowerArm']['material_frame'])
        first = world_rotation(expected[0, 4]) @ material
        last = world_rotation(independent_fk(fx.gltf, channels, 4)[4]) @ material
        self.assertLessEqual(vector_error(first[:, 0], last[:, 0]), LIMIT_DEG)
        self.assertAlmostEqual(vector_error(first[:, 1], last[:, 1]), 170, places=8)
        aim_only = {key: value.copy() for key, value in channels.items()}
        aim_only[4, 'rotation'][:] = channels[4, 'rotation'][0]
        self.assertGreater(vector_error(world_rotation(independent_fk(fx.gltf, aim_only, 4)[4]) @ material[:, 1], last[:, 1]), LIMIT_DEG)
        with self.assertRaises(AssertionError):
            self.assert_pose(fx, aim_only, joints, rotations)

    def test_parent_twist_is_inherited_once_through_static_intermediates(self):
        fx = self.fixture
        yaw = Rotation.from_euler('y', np.array([0, 35, 80, 135, 210])[:, None], degrees=True)
        rotations = np.repeat(yaw.as_matrix()[:, None], 4, axis=1)
        joints = canonical_joints(fx.source, rotations, np.tile([0, 1, 0], (5, 1)))
        channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        expected = self.assert_pose(fx, channels, joints, rotations)
        for i in (3, 5):
            self.assertNotIn((i, 'rotation'), channels)
            for f in range(5):
                actual = independent_fk(fx.gltf, channels, f)
                relative = np.linalg.solve(actual[fx.parents[i]], actual[i])
                np.testing.assert_allclose(relative, local_matrix(fx.gltf['nodes'][i]), atol=2e-12)
        # Cancelling or applying a parent's twist twice must both fail the oracle.
        parent = independent_fk(fx.gltf, channels, 3)[5]
        extra = fx.alignment * yaw[3] * fx.alignment.inv()
        for label, wrong_world in [('cancelled', world_rotation(fx.bind[6])),
                                   ('doubled', extra.apply(world_rotation(expected[3, 6]).T).T)]:
            with self.subTest(negative_control=label):
                wrong = {key: value.copy() for key, value in channels.items()}
                wrong[6, 'rotation'][3] = (Rotation.from_matrix(world_rotation(parent)).inv() * Rotation.from_matrix(wrong_world)).as_quat()
                self.assertGreater(rotation_error(wrong_world, world_rotation(expected[3, 6])), LIMIT_DEG)
                with self.assertRaises(AssertionError):
                    self.assert_pose(fx, wrong, joints, rotations)

    def test_terminal_hand_and_foot_rotation_does_not_require_a_child_aim(self):
        fx = self.fixture
        rotations = np.tile(AXES, (5, 4, 1, 1))
        rotations[:, 2] = euler([[0, 0, 0], [25, -15, 35], [-42, 31, 17], [65, 24, -53], [87, -36, 74]]).as_matrix()
        rotations[:, 3] = euler([[0, 0, 0], [-18, 42, 11], [37, -29, 51], [-56, 17, 83], [72, 48, -31]]).as_matrix()
        joints = canonical_joints(fx.source, rotations, np.tile([0, 1, 0], (5, 1)))
        np.testing.assert_allclose(joints, np.tile(joints[0], (5, 1, 1)), atol=1e-12)
        channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        expected = self.assert_pose(fx, channels, joints, rotations)
        for i in (6, 7):
            self.assertFalse(fx.gltf['nodes'][i].get('children'))
            self.assertGreater(rotation_error(world_rotation(expected[-1, i]), world_rotation(fx.bind[i])), 45)
            dropped = {key: value.copy() for key, value in channels.items()}
            dropped[i, 'rotation'][:] = channels[i, 'rotation'][0]
            with self.subTest(omitted_end_bone=i), self.assertRaises(AssertionError):
                self.assert_pose(fx, dropped, joints, rotations)

    def test_crop_and_different_leadin_have_identical_overlap_without_recalibration(self):
        fx = self.fixture
        joints, rotations = fx.motion()
        full = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        crop = rig.solve(fx.gltf, fx.source, fx.actor, joints[2:], rotations[2:])
        alternate_rotations = rotations.copy()
        alternate_rotations[:2] = euler([[152, -39, 71], [-87, 61, -122]]).as_matrix()[:, None]
        roots = joints[:, 0].copy()
        roots[:2] = [[-7, 2.5, 4], [6, 0.1, -5]]
        alternate_joints = canonical_joints(fx.source, alternate_rotations, roots)
        alternate = rig.solve(fx.gltf, fx.source, fx.actor, alternate_joints, alternate_rotations)
        self.assert_pose(fx, full, joints, rotations)
        self.assert_pose(fx, crop, joints[2:], rotations[2:])
        self.assert_pose(fx, alternate, alternate_joints, alternate_rotations)
        for f in range(3):
            baseline = independent_fk(fx.gltf, full, f + 2)
            for candidate, sample in ((crop, f), (alternate, f + 2)):
                actual = independent_fk(fx.gltf, candidate, sample)
                np.testing.assert_allclose(actual[:, :3, 3], baseline[:, :3, 3], atol=2e-12)
                for i, _ in fx.driven.values():
                    self.assert_rotation(world_rotation(actual[i]), world_rotation(baseline[i]))

    def test_absolute_root_height_keeps_crouch_jump_and_fall_without_foot_locks(self):
        fx = self.fixture
        rotations = np.repeat(Rotation.from_euler('z', np.array([0, 0, 0, 90, -90])[:, None], degrees=True).as_matrix()[:, None], 4, axis=1)
        roots = np.array([[0, 1, 0], [0, 0.55, 0], [0, 1.85, 0], [0, 0.12, 0], [0, -0.15, 0]])
        joints = canonical_joints(fx.source, rotations, roots)
        channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        expected = self.assert_pose(fx, channels, joints, rotations)
        actual = np.array([independent_fk(fx.gltf, channels, f) for f in range(5)])
        np.testing.assert_allclose(actual[:, 2, 1, 3], fx.anchor[1] + 1.7 * np.array([0, -0.45, 0.85, -0.88, -1.15]), atol=2e-12)
        foot_y = actual[:, 7, 1, 3]
        self.assertLess(foot_y[1], fx.bind[7, 1, 3] - 0.7)
        self.assertGreater(foot_y[2], fx.bind[7, 1, 3] + 1.4)
        self.assertLess(actual[4, 2, 1, 3], 0)  # No implicit floor clamp.
        self.assertGreater(np.ptp(foot_y), 2)
        clamped = {key: value.copy() for key, value in channels.items()}
        parent = independent_fk(fx.gltf)[1]
        for f in range(5):
            wanted = expected[f, 2, :3, 3].copy()
            wanted[1] += max(0, fx.bind[7, 1, 3] - expected[f, 7, 1, 3])
            clamped[2, 'translation'][f] = np.linalg.solve(parent, np.r_[wanted, 1])[:3]
        with self.assertRaises(AssertionError):
            self.assert_pose(fx, clamped, joints, rotations)

    def test_xz_is_absolute_clip_space_not_first_frame_zero_and_travel_ignores_y(self):
        fx = self.fixture
        joints, rotations = fx.motion()
        for travel in (0, 0.35, 1):
            with self.subTest(travel=travel):
                channels = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations, travel)
                self.assert_pose(fx, channels, joints, rotations, travel)
                actual = np.array([independent_fk(fx.gltf, channels, f)[2, :3, 3] for f in range(5)])
                np.testing.assert_allclose(actual[:, 1], fx.anchor[1] + 1.7 * (joints[:, 0, 1] - 1), atol=2e-12)
                first_offset = actual[0, [0, 2]] - fx.anchor[[0, 2]]
                self.assertAlmostEqual(np.linalg.norm(first_offset), 1.7 * travel * np.hypot(2.3, -1.4), places=11)
                if travel:
                    self.assertGreater(np.linalg.norm(first_offset), 1)
        for travel in (-0.01, float('nan'), float('inf')):
            with self.subTest(invalid_travel=travel), self.assertRaisesRegex(ValueError, 'travel'):
                rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations, travel)

    def test_profile_source_and_skeleton_identity_tampering_is_rejected(self):
        fx = self.fixture
        joints, rotations = fx.motion()
        cases = []
        source = deepcopy(fx.source)
        source['rest_positions'][1][0] += 0.1
        cases.append(('source reference', fx.gltf, source, fx.actor, 'another source'))
        source = deepcopy(fx.source)
        source['orientation_reference'] = 'different fixed calibration'
        cases.append(('source identity', fx.gltf, source, fx.actor, 'another source'))
        for field in ('skeleton_sha256', 'source_sha256'):
            actor = deepcopy(fx.actor)
            actor[field] = '0' * 64
            cases.append((field, fx.gltf, fx.source, actor, 'identity|another source'))
        for field, value in [('name', 'renamed'), ('translation', [0, 0, 0]), ('scale', [2, 2, 2])]:
            gltf = deepcopy(fx.gltf)
            gltf['nodes'][4][field] = value
            cases.append((f'skeleton {field}', gltf, fx.source, fx.actor, 'skeleton identity'))
        gltf = deepcopy(fx.gltf)
        gltf['skins'] = [{'joints': [2, 6, 4, 7]}]
        cases.append(('skin joint association', gltf, fx.source, fx.actor, 'skeleton identity'))
        for field, value in [('name', 'forged name'), ('node', 5)]:
            actor = deepcopy(fx.actor)
            actor['bones']['leftHand'][field] = value
            cases.append((f'profile node {field}', fx.gltf, fx.source, actor, 'node identity'))
        for which in ('source', 'actor'):
            source, actor = deepcopy(fx.source), deepcopy(fx.actor)
            (source if which == 'source' else actor)['schema_version'] = 999
            cases.append((f'{which} schema', fx.gltf, source, actor, 'schema'))
        for label, gltf, source, actor, message in cases:
            with self.subTest(tamper=label), self.assertRaisesRegex(ValueError, message):
                rig.solve(gltf, source, actor, joints, rotations)

    def test_legacy_world_swing_times_rest_local_is_rejected_by_independent_oracle(self):
        fx = self.fixture
        joints, rotations = fx.motion()
        correct = rig.solve(fx.gltf, fx.source, fx.actor, joints, rotations)
        expected = self.assert_pose(fx, correct, joints, rotations)
        wrong = {key: value.copy() for key, value in correct.items()}
        material = np.array(fx.actor['bones']['leftLowerArm']['material_frame'])
        rest_local = Rotation.from_matrix(world_rotation(local_matrix(fx.gltf['nodes'][4])))
        aim_errors, orientation_errors = [], []
        for f in range(5):
            parent = independent_fk(fx.gltf, correct, f)[3]
            have = Rotation.from_matrix(world_rotation(parent)).apply(rest_local.apply(material[:, 0]))
            wanted = world_rotation(expected[f, 4]) @ material[:, 0]
            swing_world, _ = Rotation.align_vectors(wanted[None], have[None])
            self.assertLessEqual(vector_error(swing_world.apply(have), wanted), LIMIT_DEG)
            # Deliberately reproduce the old error, not a random corrupt quat.
            wrong[4, 'rotation'][f] = (swing_world * rest_local).as_quat()
            observed = world_rotation(independent_fk(fx.gltf, wrong, f)[4])
            aim_errors.append(vector_error(observed @ material[:, 0], wanted))
            orientation_errors.append(rotation_error(observed, world_rotation(expected[f, 4])))
        self.assertGreater(max(aim_errors), 20)
        self.assertGreater(max(orientation_errors), 20)
        with self.assertRaises(AssertionError):
            self.assert_pose(fx, wrong, joints, rotations)

    def test_append_channels_preserves_existing_binary_and_all_old_associations(self):
        fx = self.fixture
        gltf = fx.gltf
        binary = bytearray(range(32))
        gltf.update({'bufferViews': [], 'accessors': [], 'materials': [{'name': 'untouched_material'}]})

        def add(values, typ, component=5126, stride=None):
            payload = np.asarray(values, dtype='<f4' if component == 5126 else '<u2').tobytes()
            view = {'buffer': 0, 'byteOffset': len(binary), 'byteLength': len(payload)}
            if stride is not None:
                view['byteStride'] = stride
            gltf['bufferViews'].append(view)
            binary.extend(payload)
            binary.extend(b'\0' * (-len(binary) % 4))
            gltf['accessors'].append({'bufferView': len(gltf['bufferViews']) - 1, 'byteOffset': 0,
                                      'componentType': component, 'type': typ, 'count': len(values)})
            return len(gltf['accessors']) - 1

        position = add([[0, 0, 0, 91], [1, 0, 0, 92], [0, 1, 0, 93]], 'VEC3', stride=16)
        indices = add([0, 1, 2], 'SCALAR', 5123)
        joint_attr = add([[0, 0, 0, 0]] * 3, 'VEC4', 5123)
        weights = add([[1, 0, 0, 0]] * 3, 'VEC4')
        inverse_bind = add([np.linalg.inv(fx.bind[i]).flatten(order='F') for i in (2, 4, 6, 7)], 'MAT4')
        old_time = add([0, 0.5], 'SCALAR')
        old_rotations = add(euler([[0, 0, 0], [12, 23, 34]]).as_quat(), 'VEC4')
        gltf['meshes'] = [{'name': 'existing_mesh', 'primitives': [{'attributes': {
            'POSITION': position, 'JOINTS_0': joint_attr, 'WEIGHTS_0': weights}, 'indices': indices, 'material': 0}]}]
        gltf['nodes'][0].update({'mesh': 0, 'skin': 0})
        gltf['skins'] = [{'name': 'existing_skin', 'joints': [2, 4, 6, 7], 'skeleton': 2, 'inverseBindMatrices': inverse_bind}]
        gltf['animations'] = [{'name': 'KeepOriginal', 'extras': {'marker': 'keep exact'},
                               'channels': [{'sampler': 0, 'target': {'node': 6, 'path': 'rotation'}}],
                               'samplers': [{'input': old_time, 'output': old_rotations, 'interpolation': 'STEP'}]}]
        gltf['buffers'][0]['byteLength'] = len(binary)
        fx.actor['skeleton_sha256'] = rig.skeleton_key(gltf)
        joints, rotations = fx.motion()
        samples = rig.solve(gltf, fx.source, fx.actor, joints, rotations)
        before, old_binary = deepcopy(gltf), bytes(binary)
        with tempfile.TemporaryDirectory() as temp:
            base, output = Path(temp) / 'base.glb', Path(temp) / 'appended.glb'
            write_glb(base, gltf, binary)
            original_file = base.read_bytes()
            append_channels(gltf, binary, 'analytic_motion', samples)
            self.assertEqual(bytes(binary[:len(old_binary)]), old_binary)
            for field in ('nodes', 'skins', 'meshes', 'materials', 'scenes', 'asset'):
                self.assertEqual(gltf[field], before[field], field)
            for field in ('bufferViews', 'accessors', 'animations'):
                self.assertEqual(gltf[field][:len(before[field])], before[field], field)
            self.assertEqual(gltf['buffers'][0]['byteLength'], len(binary))
            write_glb(output, gltf, binary)
            loaded, loaded_binary = read_glb(output)
            self.assertEqual(base.read_bytes(), original_file)
            self.assertEqual(bytes(loaded_binary[:len(old_binary)]), old_binary)
            self.assertEqual(loaded, gltf)
            clip, decoded = loaded['animations'][-1], {}
            for channel in clip['channels']:
                sampler = clip['samplers'][channel['sampler']]
                self.assertEqual(sampler['interpolation'], 'LINEAR')
                np.testing.assert_allclose(accessor_array(loaded, loaded_binary, sampler['input']), np.arange(5) / 30, atol=1e-8)
                target = channel['target']
                key = (target['node'], target['path'])
                decoded[key] = accessor_array(loaded, loaded_binary, sampler['output'])
                np.testing.assert_array_equal(decoded[key], np.asarray(samples[key], dtype=np.float32))
                view = loaded['bufferViews'][loaded['accessors'][sampler['output']]['bufferView']]
                self.assertGreaterEqual(view['byteOffset'], len(old_binary))
                self.assertEqual(view['byteOffset'] % 4, 0)
            self.assertEqual(set(decoded), set(samples))
            # Compare float32 storage with quantized inputs, not unquantized float64 values.
            self.assert_pose(fx, samples, joints, rotations)
            expected = fx.oracle(joints, rotations)
            for f in range(5):
                quantized = independent_fk(gltf, {k: np.asarray(v, dtype=np.float32) for k, v in samples.items()}, f)
                actual = independent_fk(loaded, decoded, f)
                np.testing.assert_array_equal(actual, quantized)
                for i in range(len(actual)):
                    self.assert_rotation(world_rotation(actual[i]), world_rotation(expected[f, i]))
        for name, values in [('keeporiginal', samples), ('one_frame', {k: v[:1] for k, v in samples.items()}),
                             ('mismatched', {**samples, (2, 'translation'): samples[2, 'translation'][:3]})]:
            candidate, data = deepcopy(gltf), bytearray(binary)
            with self.subTest(invalid_append=name), self.assertRaises(ValueError):
                append_channels(candidate, data, name, values)
            self.assertEqual(candidate, gltf)
            self.assertEqual(data, binary)

    def test_body_frames_match_explicit_anatomical_axes_and_palm_twist(self):
        source, mapping = source77()
        points = np.array(source['rest_positions'])
        anatomy, frames = rig.body_frames(points.copy(), source['names'], mapping)
        self.assert_rotation(anatomy, AXES)
        for role, actual in frames.items():
            self.assert_rotation(actual, body_basis(role), role)
        for pose in euler([[0, 0, 0], [31, -24, 43], [78, 15, -39], [-51, 46, 82], [139, -37, 21]]):
            transformed = pose.apply(points) * 1.9 + [2.1, -0.7, 3.4]
            anatomy, frames = rig.body_frames(transformed, source['names'], mapping)
            self.assert_rotation(anatomy, pose.as_matrix())
            for role, actual in frames.items():
                self.assert_rotation(actual, pose.apply(body_basis(role).T).T, role)
        twist = Rotation.from_euler('x', 70, degrees=True)
        modified = points.copy()
        hand = points[mapping['leftHand']]
        for role in ('leftMiddle', 'leftIndex', 'leftLittle'):
            modified[mapping[role]] = hand + twist.apply(points[mapping[role]] - hand)
        _, twisted = rig.body_frames(modified, source['names'], mapping)
        for role in ('leftShoulder', 'leftUpperArm', 'leftLowerArm', 'leftHand'):
            expected = twist.apply(body_basis(role).T).T
            self.assert_rotation(twisted[role], expected)
            self.assertLessEqual(vector_error(twisted[role][:, 0], body_basis(role)[:, 0]), LIMIT_DEG)
            self.assertAlmostEqual(vector_error(twisted[role][:, 1], body_basis(role)[:, 1]), 70, places=8)

    def test_actor_profile_calibrates_real_nonmixamo_body_and_static_relay(self):
        source, source_index = source77()
        gltf, binary, mapping, bind, yaw, size = full_actor_gltf(source)
        with tempfile.TemporaryDirectory() as temp:
            model, config = Path(temp) / 'actor.glb', Path(temp) / 'placement.json'
            write_glb(model, gltf, binary)
            config.write_text(json.dumps({'id': 'synthetic', 'scale': 0.03, 'yaw_offset': 1.1, 'ground_offset_y': -0.2}), encoding='utf-8')
            before = model.read_bytes()
            actor = rig.actor_profile(model, config, mapping, source)
            self.assertEqual(model.read_bytes(), before)
            self.assert_rotation(np.array(actor['alignment']), yaw.as_matrix())
            self.assertAlmostEqual(actor['body_scale'], size, places=12)
            self.assertEqual(actor['source_sha256'], profile_hash(source))
            self.assertEqual(actor['skeleton_sha256'], rig.skeleton_key(gltf))
            self.assertEqual(actor['placement']['scale'], 0.03)
            self.assertEqual(actor['placement']['yaw_offset'], 1.1)
            self.assertEqual(actor['existing_clips'], ['original_rest'])
            self.assertEqual(actor['root_policy']['ground_correction'], 'none')
            self.assertEqual(actor['root_policy']['contact_solver'], 'not_implemented')
            self.assertFalse(actor['certified'])
            self.assertLessEqual(actor['skin']['max_static_bind_residual'], 1e-5)
            self.assertEqual({item['node'] for item in actor['skin']['weighted_nodes']}, set(gltf['skins'][0]['joints']))
            self.assertEqual({item['name'] for item in actor['auxiliary_strategy']['weighted_unmapped']},
                             {'unmapped_cuff'} | {mapping[role] for role in mapping if role.endswith(('Middle', 'Index', 'Little'))})
            inverse_accessor = gltf['skins'][0]['inverseBindMatrices']
            inverses = accessor_array(gltf, binary, inverse_accessor).reshape(-1, 4, 4).transpose(0, 2, 1)
            points = accessor_array(gltf, binary, gltf['meshes'][0]['primitives'][0]['attributes']['POSITION'])
            for slot, node in enumerate(gltf['skins'][0]['joints']):
                deformed = bind[node] @ inverses[slot] @ np.r_[points[slot], 1]
                np.testing.assert_allclose(deformed, bind[0] @ np.r_[points[slot], 1], rtol=0, atol=2e-6)
            for role, bone in actor['bones'].items():
                self.assertEqual(bone['source_joint'], source_index[role])
                self.assert_rotation(np.array(bone['rest_world_rotation']), world_rotation(bind[bone['node']]))
                observed_markers = world_rotation(bind[bone['node']]) @ np.array(bone['material_frame'])
                self.assert_rotation(observed_markers, yaw.apply(body_basis(role).T).T, role)
            motion_rotation = euler([[17, -28, 39], [-36, 51, 74], [81, 24, -53], [114, -41, 27], [-61, 72, 133]])
            rotations = np.repeat(motion_rotation.as_matrix()[:, None], 77, axis=1)
            joints = canonical_joints(source, rotations, np.tile([0, 1, 0], (5, 1)))
            channels = rig.solve(gltf, source, actor, joints, rotations)
            for f in range(5):
                world = independent_fk(gltf, channels, f)
                for bone in actor['bones'].values():
                    i = bone['node']
                    painted = yaw.inv().apply(world_rotation(bind[i]).T)
                    expected = yaw.apply(motion_rotation[f].apply(painted)).T
                    self.assert_rotation(world_rotation(world[i]), expected, f'profile bone {i}')
            bad_mappings = [dict(mapping, leftHand='missing_bone'), {k: v for k, v in mapping.items() if k != 'leftIndex'},
                            dict(mapping, leftHand=mapping['leftLowerArm'])]
            for bad in bad_mappings:
                with self.subTest(invalid_mapping=bad.get('leftHand')), self.assertRaises(ValueError):
                    rig.actor_profile(model, config, bad, source)
            nonuniform = deepcopy(gltf)
            nonuniform['nodes'][1]['scale'] = [1, 1.1, 1]
            write_glb(model, nonuniform, binary)
            with self.assertRaisesRegex(ValueError, 'Nonuniform'):
                rig.actor_profile(model, config, mapping, source)
            bad_binary = bytearray(binary)
            view = gltf['bufferViews'][gltf['accessors'][inverse_accessor]['bufferView']]
            inverse_values = np.frombuffer(bad_binary, dtype='<f4', count=len(inverses) * 16,
                                           offset=view['byteOffset']).reshape(-1, 16)
            inverse_values[0, 12] += 0.1
            write_glb(model, gltf, bad_binary)
            with self.assertRaisesRegex(ValueError, 'bind residual'):
                rig.actor_profile(model, config, mapping, source)

    def test_source_profile_parses_temporary_77_joint_bvh_not_external_assets(self):
        source, _ = source77()
        names, parents = source['names'], source['parents']
        positions = np.array(source['rest_positions'])
        children = {i: [j for j, parent in enumerate(parents) if parent == i] for i in range(77)}

        def bvh_joint(i):
            offset = [3, 110, -4] if i == 0 else (100 * (positions[i] - positions[parents[i]])).tolist()
            return '\n'.join([f'JOINT {names[i]}', '{', 'OFFSET ' + ' '.join(map(str, offset)),
                              'CHANNELS 3 Zrotation Xrotation Yrotation',
                              *(bvh_joint(child) for child in children[i]), '}'])

        pairs = [(name, None if parent < 0 else names[parent]) for name, parent in zip(names, parents)]
        hierarchy = 'HIERARCHY\nROOT Root\n{\nOFFSET 11 22 33\nCHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation\n' + bvh_joint(0) + '\n}\nMOTION\nFrames: 1\nFrame Time: 0.0333333333\n'
        zero_pose = [0] * (6 + 77 * 3)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            definitions = root / 'kimodo/skeleton/definitions.py'
            reference = root / 'kimodo/assets/skeletons/somaskel77/somaskel77_standard_tpose.bvh'
            definitions.parent.mkdir(parents=True)
            reference.parent.mkdir(parents=True)
            definitions.write_text('class SOMASkeleton77:\n    bone_order_names_with_parents = ' + repr(pairs) + '\n', encoding='utf-8')
            reference.write_text(hierarchy + ' '.join(map(str, zero_pose)) + '\n', encoding='utf-8')
            # Stub only provenance; the BVH/AST parsing and validation remain real.
            def evidence(path):
                return {'path': str(Path(path).resolve()), 'sha256': 'e' * 64}

            with patch.object(rig, 'identity', side_effect=evidence):
                actual = rig.source_profile(root)
                self.assertEqual(actual['schema_version'], 1)
                self.assertEqual(actual['names'], names)
                self.assertEqual(actual['parents'], parents)
                np.testing.assert_allclose(actual['rest_positions'], positions, atol=1e-12)
                np.testing.assert_allclose(actual['rest_world_rotations'], np.tile(AXES, (77, 1, 1)), atol=1e-12)
                self.assertAlmostEqual(actual['standing_hips_height'], 1)
                self.assertEqual(len(actual['evidence']), 4)
                nonzero = zero_pose.copy()
                nonzero[8] = 1
                reference.write_text(hierarchy + ' '.join(map(str, nonzero)) + '\n', encoding='utf-8')
                with self.assertRaisesRegex(ValueError, 'rotations are not zero'):
                    rig.source_profile(root)
                reference.write_text(hierarchy.replace('Frames: 1', 'Frames: 2') + ' '.join(map(str, zero_pose)) + '\n', encoding='utf-8')
                with self.assertRaisesRegex(ValueError, 'one documented zero pose'):
                    rig.source_profile(root)

    def test_motion_accepts_canonical_fk_and_rejects_bad_reference_rotation_and_time(self):
        source, _ = source77()
        rotations = np.empty((5, 77, 3, 3))
        for f in range(5):
            pose = []
            for i, parent in enumerate(source['parents']):
                local = euler([8 + 7 * f + i % 5, -13 + 11 * f - i % 3, 19 - 9 * f + i % 7])
                pose.append(pose[parent] * local if parent >= 0 else local)
            rotations[f] = [rotation.as_matrix() for rotation in pose]
        joints = canonical_joints(source, rotations, np.array([[1, 1, -2], [1.1, 0.6, -1.8], [1.3, 1.8, -1.4], [1.7, 0.2, -1], [2, -0.1, -0.7]]))
        valid = {'posed_joints': joints, 'global_rot_mats': rotations, 'times': np.arange(5) / 30}
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'motion.npz'
            for batched in (False, True):
                payload = dict(valid)
                if batched:
                    payload['posed_joints'], payload['global_rot_mats'] = joints[None], rotations[None]
                np.savez(path, **payload)
                read_joints, read_rotations = rig.motion(path, source)
                np.testing.assert_array_equal(read_joints, joints)
                np.testing.assert_array_equal(read_rotations, rotations)
            cases = []
            wrong_joints = joints.copy()
            wrong_joints[2, 8, 0] += 0.02
            cases.append(('wrong canonical reference', {**valid, 'posed_joints': wrong_joints}, 'canonical reference'))
            reflected = rotations.copy()
            reflected[1, 4, :, 0] *= -1
            cases.append(('reflected rotation', {**valid, 'global_rot_mats': reflected}, 'invalid rotations'))
            sheared = rotations.copy()
            sheared[3, 2, 0, 1] += 0.1
            cases.append(('nonorthogonal rotation', {**valid, 'global_rot_mats': sheared}, 'invalid rotations'))
            nonfinite = joints.copy()
            nonfinite[1, 3, 0] = np.nan
            cases.append(('nonfinite positions', {**valid, 'posed_joints': nonfinite}, 'Nonfinite'))
            cases.append(('one frame', {'posed_joints': joints[:1], 'global_rot_mats': rotations[:1]}, 'at least two frames'))
            cases.append(('wrong joint count', {'posed_joints': joints[:, :76], 'global_rot_mats': rotations[:, :76]}, 'SOMA77'))
            cases.append(('wrong frame rate', {**valid, 'times': np.arange(5) / 24}, '30Hz'))
            cases.append(('nonzero timestamp origin', {**valid, 'timestamps': np.arange(5) / 30 + 0.1}, '30Hz'))
            for label, payload, message in cases:
                np.savez(path, **payload)
                with self.subTest(invalid_motion=label), self.assertRaisesRegex(ValueError, message):
                    rig.motion(path, source)


if __name__ == '__main__':
    unittest.main()
