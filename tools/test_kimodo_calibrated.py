from copy import deepcopy
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np
from scipy.spatial.transform import Rotation

from kimodo_audit import audit_calibrated
from kimodo_candidate import run_calibrated_candidate
import kimodo_rig as rig
from kimodo_retarget import append_channels, read_glb, write_glb
from test_kimodo_rig import canonical_joints, full_actor_gltf, independent_fk, source77


class CalibratedAuditTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source, _ = source77()
        self.gltf, self.binary, self.mapping, _, _, _ = full_actor_gltf(self.source)
        self.base = self.root / 'base.glb'
        self.config = self.root / 'config.json'
        self.config.write_text(json.dumps({'id': 'test', 'model': 'models/test.glb', 'scale': 0.3,
                                           'yaw_offset': 42, 'ground_offset_y': 0.15}), encoding='utf-8')
        write_glb(self.base, self.gltf, self.binary)
        self.actor = rig.actor_profile(self.base, self.config, self.mapping, self.source)
        self.source_path, self.actor_path = self.root / 'source.json', self.root / 'actor.json'
        rig.save_new(self.source_path, self.source)
        rig.save_new(self.actor_path, self.actor)
        self.rotations = np.repeat(Rotation.from_euler('xyz', [[0, 0, 0], [15, 25, -35], [50, -40, 30],
                                                              [80, 45, -60], [-30, 70, 110]], degrees=True).as_matrix()[:, None], 77, axis=1)
        self.joints = canonical_joints(self.source, self.rotations,
                                      np.array([[0, 1, 0], [0.1, 0.7, 0.2], [0.3, 1.8, 0.5], [0.5, 0.3, 0.9], [0.8, 0.1, 1.2]]))
        self.npz = self.root / 'motion.npz'
        np.savez(self.npz, posed_joints=self.joints, global_rot_mats=self.rotations,
                 foot_contacts=np.zeros((5, 6), dtype=bool))
        self.channels = rig.solve(self.gltf, self.source, self.actor, self.joints, self.rotations)
        self.final = self.root / 'final.glb'
        self.final_gltf, self.final_binary = deepcopy(self.gltf), bytearray(self.binary)
        append_channels(self.final_gltf, self.final_binary, 'motion', self.channels)
        write_glb(self.final, self.final_gltf, self.final_binary)
        self.runtime_path = self.root / 'runtime.json'

    def audit(self, **kwargs):
        result = audit_calibrated(self.final, {'motion': self.npz}, self.source, self.actor, **kwargs)
        json.dumps(result, allow_nan=False)
        return result

    def runtime(self):
        placement = np.eye(4)
        placement[:3, :3] = Rotation.from_euler('y', 42, degrees=True).as_matrix() * 0.3
        placement[:3, 3] = placement[:3, :3] @ [0, 0.15, 0]
        frames = []
        for f in range(5):
            matrices = independent_fk(self.gltf, self.channels, f)
            transforms = {str(b['node']): {'nodeWorldMatrix': matrices[b['node']].flatten(order='F').tolist(),
                                          'placedWorldMatrix': (placement @ matrices[b['node']]).flatten(order='F').tolist()}
                          for b in self.actor['bones'].values()}
            frames.append({'sampledTimeSeconds': f / 30, 'nodeTransforms': transforms})
        return {'clip': 'motion', 'errors': [], 'warnings': [], 'explicitDonor': False, 'directPlayback': True,
                'targetSha256': rig.identity(self.final)['sha256'], 'sourceSha256': rig.identity(self.final)['sha256'],
                'modelScale': 0.3, 'modelYawDegrees': 42, 'groundOffsetY': 0.15,
                'actorProfile': rig.identity(self.actor_path), 'modelConfig': rig.identity(self.config), 'frames': frames,
                'targetChannels': [{'node': i, 'path': path} for i, path in self.channels]}

    def audit_runtime(self, payload):
        self.runtime_path.write_text(json.dumps(payload), encoding='utf-8')
        return self.audit(runtime_path=self.runtime_path)

    def test_full_file_and_independent_runtime_agree(self):
        result = self.audit()
        self.assertEqual(result['errors'], [])
        self.assertEqual(result['orientation_status'], 'verified')
        self.assertEqual(result['contact_status'], 'not_certified')
        self.assertEqual(result['visual_acceptance'], 'not_tested')
        self.assertEqual(len([m for m in result['metrics'] if m['code'] == 'full_orientation']), 21)
        self.assertEqual(self.audit_runtime(self.runtime())['errors'], [])

    def test_wrong_root_translation_is_rejected_even_when_orientations_match(self):
        wrong = {k: v.copy() for k, v in self.channels.items()}
        hips = self.actor['bones']['hips']['node']
        wrong[hips, 'translation'][2, 1] += 0.2
        g, b = deepcopy(self.gltf), bytearray(self.binary)
        append_channels(g, b, 'motion', wrong)
        write_glb(self.final, g, b)
        result = self.audit()
        self.assertTrue(any(e['code'] == 'root_trajectory_limit' for e in result['errors']), result)
        self.assertFalse(any(e['code'] == 'orientation_limit' for e in result['errors']), result)

    def test_end_bone_twist_loss_is_rejected(self):
        wrong = {k: v.copy() for k, v in self.channels.items()}
        hand = self.actor['bones']['leftHand']['node']
        wrong[hand, 'rotation'][3] = Rotation.from_quat(wrong[hand, 'rotation'][3]).__mul__(Rotation.from_euler('x', 70, degrees=True)).as_quat()
        g, b = deepcopy(self.gltf), bytearray(self.binary)
        append_channels(g, b, 'motion', wrong)
        write_glb(self.final, g, b)
        result = self.audit()
        self.assertTrue(any(e['code'] == 'orientation_limit' and e['bone'] == 'leftHand' and e['frame'] == 3 for e in result['errors']), result)

    def test_original_binary_metadata_and_existing_clips_are_protected(self):
        for defect in ('binary', 'mesh', 'accessor', 'old_animation'):
            g, b = deepcopy(self.final_gltf), bytearray(self.final_binary)
            if defect == 'binary':
                b[0] ^= 1
            elif defect == 'mesh':
                g['meshes'][0]['primitives'][0]['mode'] = 4
            elif defect == 'accessor':
                g['accessors'][0]['count'] -= 1
            else:
                g['animations'][0]['name'] = 'changed'
            write_glb(self.final, g, b)
            with self.subTest(defect=defect):
                self.assertTrue(self.audit()['errors'])

    def test_runtime_rejects_nan_times_placement_missing_keys_and_wrong_matrices(self):
        for defect in ('nan_time', 'nan_scale', 'nan_yaw', 'nan_ground', 'equal_grid', 'missing_node', 'wrong_matrix', 'nan_matrix', 'wrong_placement'):
            payload = self.runtime()
            if defect == 'nan_time':
                payload['frames'][2]['sampledTimeSeconds'] = float('nan')
            elif defect.startswith('nan_') and defect != 'nan_matrix':
                payload[{'nan_scale': 'modelScale', 'nan_yaw': 'modelYawDegrees', 'nan_ground': 'groundOffsetY'}[defect]] = float('nan')
            elif defect == 'equal_grid':
                payload['frames'][2]['sampledTimeSeconds'] += 0.001
            elif defect == 'missing_node':
                payload['frames'][2]['nodeTransforms'].pop(str(self.actor['bones']['leftHand']['node']))
            else:
                node = str(self.actor['bones']['leftHand']['node'])
                key = 'placedWorldMatrix' if defect == 'wrong_placement' else 'nodeWorldMatrix'
                payload['frames'][2]['nodeTransforms'][node][key][0] = float('nan') if defect == 'nan_matrix' else 4
            with self.subTest(defect=defect):
                self.assertTrue(self.audit_runtime(payload)['errors'])

    def test_runtime_rejects_wrong_input_or_mixed_playback_receipts(self):
        for defect in ('target', 'source', 'profile', 'config', 'donor', 'not_direct', 'binding_errors'):
            payload = self.runtime()
            if defect in ('target', 'source'):
                payload[defect + 'Sha256'] = '0' * 64
            elif defect in ('profile', 'config'):
                payload['actorProfile' if defect == 'profile' else 'modelConfig']['sha256'] = '0' * 64
            elif defect == 'donor':
                payload['explicitDonor'] = True
            elif defect == 'not_direct':
                payload['directPlayback'] = False
            else:
                payload['errors'] = ['MIXED_SOURCE_NODE_IDS']
            with self.subTest(defect=defect):
                self.assertTrue(self.audit_runtime(payload)['errors'])

    def test_production_role_omission_or_source_swap_is_rejected(self):
        for defect in ('missing', 'swap', 'reflected_frame'):
            actor = deepcopy(self.actor)
            if defect == 'missing':
                del actor['bones']['leftHand']
            elif defect == 'swap':
                actor['bones']['leftHand']['source_joint'] = actor['bones']['rightHand']['source_joint']
            else:
                actor['bones']['leftHand']['material_frame'][0][0] *= -1
            with self.subTest(defect=defect), self.assertRaises(ValueError):
                rig.solve(self.gltf, self.source, actor, self.joints, self.rotations)

    def test_existing_matrix_animation_is_rejected_during_actor_preflight(self):
        g = deepcopy(self.gltf)
        g['animations'][0]['channels'] = [{'target': {'node': 0, 'path': 'rotation'}, 'sampler': 0}]
        write_glb(self.base, g, self.binary)
        with self.assertRaisesRegex(ValueError, 'matrix node'):
            rig.actor_profile(self.base, self.config, self.mapping, self.source)

    def test_candidate_never_overwrites_and_preserves_required_clip_set(self):
        before = self.base.read_bytes()
        output = self.root / 'candidate'
        with contextlib.redirect_stdout(io.StringIO()):
            code = run_calibrated_candidate(self.base, [f'motion={self.npz}@0.4'], output,
                                            self.source_path, self.actor_path, ['motion', 'original_rest'])
        self.assertEqual(code, 0)
        self.assertEqual(self.base.read_bytes(), before)
        manifest = rig.load(output / 'manifest.json')
        self.assertFalse(manifest['published'])
        self.assertFalse(manifest['certified'])
        result = audit_calibrated(output / 'candidate.glb', {'motion': self.npz}, self.source, self.actor, travels={'motion': 0.4})
        self.assertEqual(result['errors'], [])
        self.assertTrue(audit_calibrated(output / 'candidate.glb', {'motion': self.npz}, self.source, self.actor)['errors'])
        with self.assertRaises(FileExistsError):
            run_calibrated_candidate(self.base, [f'motion={self.npz}'], output, self.source_path, self.actor_path, ['motion'])
        with self.assertRaises(ValueError):
            run_calibrated_candidate(self.base, [f'motion={self.npz}'], self.root / 'missing', self.source_path, self.actor_path, ['walk'])
        self.assertFalse((self.root / 'missing').exists())

    def test_changed_placement_cannot_reuse_certification(self):
        self.config.write_text('{}', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'configuration changed'):
            run_calibrated_candidate(self.base, [f'motion={self.npz}'], self.root / 'candidate',
                                     self.source_path, self.actor_path, ['motion'])
        self.assertFalse((self.root / 'candidate').exists())


if __name__ == '__main__':
    unittest.main()
