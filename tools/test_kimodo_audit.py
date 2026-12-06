"""Synthetic SOMA77 and tiny actual GLB acceptance tests; no checked-in binaries."""
import contextlib
import copy
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest

import numpy as np

try:
    from . import kimodo_audit as audit_module
    from .kimodo_retarget import BONES, BONE_PARENT, J, ORDER
except ImportError:
    import kimodo_audit as audit_module
    from kimodo_retarget import BONES, BONE_PARENT, J, ORDER


class AuditTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.glb = Path(self.temp.name) / 'tiny.glb'
        self.npz = Path(self.temp.name) / 'source.npz'
        self.frames = 9
        self.nodes = [{'name': 'asset', 'matrix': np.diag([0.01, 0.01, 0.01, 1]).flatten(order='F').tolist(), 'children': [1]},
                      {'name': 'intermediate', 'translation': [0, 0, 0], 'scale': [1, 1, 1], 'children': [2]}]
        self.index = {name: i + 2 for i, name in enumerate(ORDER)}
        offsets = {
            'Hips': [0, 100, 0], 'Spine': [0, 15, 0], 'Chest': [0, 15, 0],
            'Neck': [0, 15, 0], 'Head': [0, 10, 0],
            'LeftShoulder': [10, 0, 0], 'LeftArm': [10, 0, 0],
            'LeftForeArm': [25, 0, 0], 'LeftHand': [20, 0, 0],
            'RightShoulder': [-10, 0, 0], 'RightArm': [-10, 0, 0],
            'RightForeArm': [-25, 0, 0], 'RightHand': [-20, 0, 0],
            'LeftUpLeg': [10, 0, 0], 'LeftLeg': [0, -40, 0],
            'LeftFoot': [0, -40, 0], 'LeftToeBase': [0, -20, 10],
            'RightUpLeg': [-10, 0, 0], 'RightLeg': [0, -40, 0],
            'RightFoot': [0, -40, 0], 'RightToeBase': [0, -20, 10],
        }
        for bone in ORDER:
            self.nodes.append({'name': bone, 'translation': offsets[bone.removeprefix('mixamorig_')], 'children': []})
        for bone, parent in BONE_PARENT.items():
            if parent:
                self.nodes[self.index[parent]]['children'].append(self.index[bone])
        self.index['mixamorig_HeadTop_End'] = len(self.nodes)
        self.nodes.append({'name': 'mixamorig_HeadTop_End', 'translation': [0, 10, 0]})
        self.nodes[self.index['mixamorig_Head']]['children'].append(len(self.nodes) - 1)
        positions = {}
        for bone in ORDER:
            positions[bone] = np.array(offsets[bone.removeprefix('mixamorig_')], dtype=float) * 0.01
            if BONE_PARENT[bone]:
                positions[bone] += positions[BONE_PARENT[bone]]
        positions['mixamorig_HeadTop_End'] = positions['mixamorig_Head'] + [0, 0.1, 0]
        source = np.zeros((77, 3))
        for bone, src, aim, child in BONES:
            source[J[src]] = positions[bone]
            if aim:
                source[J[aim]] = positions[child]
        self.joints = np.repeat(source[None], self.frames, axis=0)
        self.rotations = np.tile(np.eye(3), (self.frames, 77, 1, 1))
        self.contacts = np.ones((self.frames, 6), dtype=bool)
        self.channels = {(bone, 'rotation'): np.tile([0., 0., 0., 1.], (self.frames, 1)) for bone in ORDER}
        self.channels['mixamorig_Hips', 'translation'] = np.tile([0., 100., 0.], (self.frames, 1))
        self.times = np.arange(self.frames, dtype=np.float32) / 30
        self.interpolation = 'LINEAR'
        self.stride = False
        self.save_source()
        self.save_glb()

    def save_source(self, contacts=True):
        data = dict(posed_joints=self.joints, global_rot_mats=self.rotations)
        if contacts:
            data['foot_contacts'] = self.contacts
        np.savez(self.npz, **data)

    def save_glb(self):
        gltf = dict(asset={'version': '2.0'}, nodes=self.nodes, buffers=[{'byteLength': 0}],
                    bufferViews=[], accessors=[], animations=[], scenes=[{'nodes': [0]}], scene=0)
        binary = bytearray()

        def accessor(values, typ):
            values = np.asarray(values, dtype='<f4').reshape(len(values), -1)
            width = values.shape[1]
            if self.stride:
                stored = np.zeros((len(values), width + 2), dtype='<f4')
                stored[:, 1:width + 1] = values
                payload = stored.tobytes()
            else:
                payload = values.tobytes()
            view = dict(buffer=0, byteOffset=len(binary), byteLength=len(payload))
            if self.stride:
                view['byteStride'] = (width + 2) * 4
            gltf['bufferViews'].append(view)
            binary.extend(payload)
            acc = dict(bufferView=len(gltf['bufferViews']) - 1, componentType=5126, count=len(values), type=typ)
            if self.stride:
                acc['byteOffset'] = 4
            gltf['accessors'].append(acc)
            return len(gltf['accessors']) - 1
        time_index = accessor(self.times, 'SCALAR')
        anim = dict(name='test', samplers=[], channels=[])
        for (bone, path), values in self.channels.items():
            out = accessor(values, 'VEC4' if path == 'rotation' else 'VEC3')
            anim['samplers'].append(dict(input=time_index, output=out, interpolation=self.interpolation))
            anim['channels'].append(dict(sampler=len(anim['samplers']) - 1, target=dict(node=self.index[bone], path=path)))
        gltf['animations'].append(anim)
        gltf['buffers'][0]['byteLength'] = len(binary)
        text = json.dumps(gltf).encode()
        text += b' ' * (-len(text) % 4)
        binary += b'\0' * (-len(binary) % 4)
        with self.glb.open('wb') as stream:
            stream.write(struct.pack('<III', 0x46546C67, 2, 28 + len(text) + len(binary)))
            stream.write(struct.pack('<II', len(text), 0x4E4F534A))
            stream.write(text)
            stream.write(struct.pack('<II', len(binary), 0x004E4942))
            stream.write(binary)

    def run_audit(self, **kwargs):
        result = audit_module.audit(self.glb, {'test': self.npz}, **kwargs)
        json.dumps(result, allow_nan=False)
        return result

    def test_valid_and_json_schema(self):
        result = self.run_audit(strict_contacts=True)
        self.assertEqual([], result['errors'])
        self.assertEqual([], result['warnings'])
        for bucket in result.values():
            for entry in bucket:
                self.assertTrue({'stage', 'clip', 'bone', 'frame', 'code'} <= entry.keys())

    def test_coordinate_error_first_frame(self):
        q = [0, 0, np.sin(np.pi / 8), np.cos(np.pi / 8)]
        self.channels['mixamorig_Hips', 'rotation'][:] = q
        self.save_glb()
        self.assertTrue(any(e['code'] == 'first_direction_limit' for e in self.run_audit()['errors']))

    def test_full_ancestor_scale_and_matrix(self):
        self.nodes[1]['scale'] = [2, 2, 2]
        self.channels['mixamorig_Hips', 'translation'][4, 1] += 10
        self.save_glb()
        result = self.run_audit()
        segments = [m for m in result['metrics'] if m['code'] == 'contact_segment']
        self.assertAlmostEqual(20, segments[0]['height_cm'], places=4)
        self.assertEqual(4, segments[0]['frame'])
        # A nonuniform ancestor scale must affect positions, not just rotations.
        self.nodes[1]['scale'] = [3, 2, 4]
        self.channels['mixamorig_Hips', 'translation'][4] += [10, 0, 10]
        self.save_glb()
        segments = [m for m in self.run_audit()['metrics'] if m['code'] == 'contact_segment']
        self.assertAlmostEqual(50, segments[0]['drift_cm'], places=4)

    def test_missing_channels(self):
        for key in [('mixamorig_LeftHand', 'rotation'), ('mixamorig_Hips', 'translation')]:
            with self.subTest(key=key):
                saved = self.channels.pop(key)
                self.save_glb()
                self.assertIn('missing required', self.run_audit()['errors'][0]['message'])
                self.channels[key] = saved

    def test_missing_clip_and_bone(self):
        result = audit_module.audit(self.glb, {'absent': self.npz})
        self.assertTrue(result['errors'])
        self.nodes[self.index['mixamorig_LeftHand']]['name'] = 'not_a_bone'
        self.save_glb()
        self.assertEqual('mixamorig_LeftHand', self.run_audit()['errors'][0]['bone'])

    def test_unnamed_nodes_do_not_count_as_duplicate_required_bones(self):
        del self.nodes[0]['name']
        del self.nodes[1]['name']
        self.save_glb()
        result = self.run_audit(strict_contacts=True)
        self.assertEqual([], result['errors'])
        self.assertEqual([], result['warnings'])
        self.nodes.append({'name': 'mixamorig_LeftHand'})
        self.save_glb()
        error = self.run_audit()['errors'][0]
        self.assertEqual('duplicate required bone name', error['message'])
        self.assertEqual('mixamorig_LeftHand', error['bone'])

    def test_bad_times_and_quaternions(self):
        for defect in ('times', 'quat', 'count', 'sampling'):
            with self.subTest(defect=defect):
                times = self.times.copy()
                if defect == 'times':
                    self.times[4] += 0.001
                elif defect == 'quat':
                    self.channels['mixamorig_Hips', 'rotation'][4, 3] = 2
                elif defect == 'count':
                    self.times = self.times[:-1]
                else:
                    self.interpolation = 'CUBICSPLINE'
                self.save_glb()
                self.assertTrue(self.run_audit()['errors'])
                self.times = times
                self.channels['mixamorig_Hips', 'rotation'][4, 3] = 1
                self.interpolation = 'LINEAR'

    def test_mid_contact_hover_not_global_min(self):
        self.channels['mixamorig_Hips', 'translation'][4, 1] += 20
        self.save_glb()
        warning = [w for w in self.run_audit()['warnings'] if w['code'] == 'contact_deviation'][0]
        self.assertEqual(4, warning['frame'])
        self.assertAlmostEqual(20, warning['height_cm'], places=4)
        self.assertTrue(any(e['code'] == 'contact_deviation' for e in self.run_audit(strict_contacts=True)['errors']))

    def test_real_airborne_not_contact_failure(self):
        self.contacts[3:6] = False
        self.joints[3:6, :, 1] += 1
        self.channels['mixamorig_Hips', 'translation'][3:6, 1] += 100
        self.save_source()
        self.save_glb()
        self.assertEqual([], self.run_audit(strict_contacts=True)['errors'])
        self.assertEqual([], self.run_audit(strict_contacts=True)['warnings'])

    def test_contradictory_contacts_warning_even_strict(self):
        self.joints[3:6, :, 1] += 1
        self.channels['mixamorig_Hips', 'translation'][3:6, 1] += 100
        self.save_source()
        self.save_glb()
        result = self.run_audit(strict_contacts=True)
        self.assertEqual([], result['errors'])
        self.assertTrue(any(w['code'] == 'source_contact_contradiction' for w in result['warnings']))

    def test_contact_columns_and_missing_contacts(self):
        self.contacts = np.ones((self.frames, 4), dtype=bool)
        self.save_source()
        self.assertTrue(self.run_audit()['errors'])
        self.contacts = np.zeros((self.frames, 6), dtype=bool)
        # Only toe column 1 (left) is authoritative, not heel columns 0/3.
        self.contacts[:, 1] = True
        self.contacts[:, 3] = True
        self.channels['mixamorig_Hips', 'translation'][4, 1] += 20
        self.save_source()
        self.save_glb()
        segments = [m for m in self.run_audit()['metrics'] if m['code'] == 'contact_segment']
        self.assertEqual(['mixamorig_LeftToeBase'], [m['bone'] for m in segments])
        self.save_source(contacts=False)
        self.assertTrue(any(w['code'] == 'missing_contacts' for w in self.run_audit()['warnings']))

    def test_byte_stride(self):
        self.stride = True
        self.save_glb()
        self.assertEqual([], self.run_audit(strict_contacts=True)['errors'])

    def test_nonfinite_source_and_bad_rotation_and_shape(self):
        original = self.joints.copy()
        for defect in ('nan', 'rotation', 'shape', 'reflection'):
            with self.subTest(defect=defect):
                self.joints = original.copy()
                self.rotations[:] = np.eye(3)
                if defect == 'nan':
                    self.joints[4, 70, 1] = np.nan
                elif defect == 'rotation':
                    self.rotations[4, 70, 0, 0] = 2
                elif defect == 'reflection':
                    self.rotations[4, 70, 0, 0] = -1
                else:
                    self.joints = self.joints[:, :76]
                self.save_source()
                self.assertTrue(self.run_audit()['errors'])

    def test_later_direction_not_hard_gate_and_travel_limit(self):
        self.joints[4, J['LeftForeArm']] += [0, 1, 0]
        self.joints[:, J['Hips'], 0] += np.linspace(0, 0.5, self.frames)
        self.save_source(contacts=False)
        self.assertEqual([], self.run_audit()['errors'])
        self.assertTrue(any(e['code'] == 'source_travel_limit' for e in self.run_audit(max_source_xz_travel=0.1)['errors']))

    def test_runtime_cli_rejects_unsupported_source_travel_limit(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            with self.assertRaises(SystemExit) as failure:
                audit_module.main(['--runtime-report', str(self.glb.with_suffix('.json')),
                                   '--clip', 'test=' + str(self.npz), '--max-source-xz-travel', '0.1'])
        self.assertEqual(2, failure.exception.code)
        self.assertIn('--max-source-xz-travel is only supported with --glb', err.getvalue())
        self.assertEqual('', out.getvalue())

    def test_cli_exit_and_json(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = audit_module.main(['--glb', str(self.glb), '--clip', 'test=' + str(self.npz)])
        self.assertEqual(0, code)
        self.assertEqual([], json.loads(out.getvalue())['errors'])
        with contextlib.redirect_stdout(io.StringIO()):
            code = audit_module.main(['--glb', str(self.glb), '--clip', 'missing=' + str(self.npz)])
        self.assertEqual(1, code)


if __name__ == '__main__':
    unittest.main()
