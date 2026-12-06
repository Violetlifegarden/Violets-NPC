"""CPU-only, read-only acceptance checks for Kimodo SOMA77 -> glTF clips.

All distances from glTF are meters (including ancestor transforms). Source distances
are reported in source units, conventionally meters. Intent is not semantically
verifiable. No resampling, quaternion repair, or contact correction is performed.
"""
import argparse
import json
import struct
import sys

import numpy as np

try:
    from .kimodo_retarget import BONES, BONE_PARENT, J, ORDER, SRC_PARENT, anatomy_frame, quat_to_mat, read_glb, source_aim
except ImportError:
    from kimodo_retarget import BONES, BONE_PARENT, J, ORDER, SRC_PARENT, anatomy_frame, quat_to_mat, read_glb, source_aim


class Invalid(ValueError):
    def __init__(self, message, bone=None, frame=None):
        super().__init__(message)
        self.bone, self.frame = bone, frame


def _finite(value, shape, label, bone=None):
    value = np.asarray(value, dtype=np.float64)
    if value.shape != shape or not np.isfinite(value).all():
        raise Invalid(f'{label}: expected finite {shape}, got {value.shape}', bone)
    return value


def _quat(value, bone=None):
    norms = np.linalg.norm(value, axis=-1)
    bad = np.flatnonzero(np.abs(norms - 1) > 1e-4)
    if len(bad):
        raise Invalid('non-unit quaternion (not normalized by auditor)', bone, int(bad[0]))


def _source(path):
    with np.load(path, allow_pickle=False) as data:
        joints = np.asarray(data['posed_joints'], dtype=np.float64)
        rotations = np.asarray(data['global_rot_mats'], dtype=np.float64)
        # A singleton batch is accepted explicitly, never silently drop a batch.
        if joints.ndim == 4 and joints.shape[0] == 1:
            joints = joints[0]
            if rotations.ndim == 5 and rotations.shape[0] == 1:
                rotations = rotations[0]
        if joints.ndim != 3 or joints.shape[1:] != (77, 3) or not len(joints):
            raise Invalid('posed_joints must be [T,77,3] or [1,T,77,3], T > 0')
        t = len(joints)
        joints = _finite(joints, (t, 77, 3), 'posed_joints')
        rotations = _finite(rotations, (t, 77, 3, 3), 'global_rot_mats')
        orthogonal = rotations @ np.swapaxes(rotations, -1, -2)
        bad = (np.max(np.abs(orthogonal - np.eye(3)), axis=(-1, -2)) > 1e-3) | (np.abs(np.linalg.det(rotations) - 1) > 1e-3)
        if bad.any():
            frame, joint = np.argwhere(bad)[0]
            raise Invalid('global_rot_mats is not a proper rotation', f'source_joint_{joint}', int(frame))
        contacts = None
        if 'foot_contacts' in data:
            contacts = np.asarray(data['foot_contacts'])
            if contacts.shape == (1, t, 6):
                contacts = contacts[0]
            if contacts.shape != (t, 6) or contacts.dtype != np.bool_:
                raise Invalid('foot_contacts must be bool[T,6], toe columns are [1,4]')
        for key in ('times', 'timestamps'):
            if key in data:
                times = _finite(data[key], (t,), key)
                if not np.allclose(times, np.arange(t) / 30, rtol=0, atol=2e-6):
                    raise Invalid(f'{key} does not match source 30Hz')
    return joints, contacts


def _accessor(gltf, binary, index, typ):
    acc = gltf['accessors'][index]
    if acc.get('sparse') is not None or acc.get('normalized', False):
        raise Invalid('sparse/normalized animation accessor unsupported')
    if acc['componentType'] != 5126 or acc['type'] != typ:
        raise Invalid(f'animation accessor must be FLOAT {typ}')
    view = gltf['bufferViews'][acc['bufferView']]
    if view.get('buffer', 0) != 0 or gltf['buffers'][0].get('uri'):
        raise Invalid('external animation buffer unsupported')
    width = {'SCALAR': 1, 'VEC3': 3, 'VEC4': 4}[typ]
    count = acc['count']
    stride = view.get('byteStride', width * 4)
    start = acc.get('byteOffset', 0)
    base = view.get('byteOffset', 0)
    end = start + (count - 1) * stride + width * 4
    if count <= 0 or stride < width * 4 or stride % 4 or start < 0 or base < 0 or end > view['byteLength'] or base + end > len(binary):
        raise Invalid('invalid accessor bounds/byteStride')
    result = np.ndarray((count, width), dtype='<f4', buffer=binary,
                        offset=base + start, strides=(stride, 4)).astype(np.float64)
    if not np.isfinite(result).all():
        raise Invalid('non-finite animation accessor')
    return result


class Rig:
    def __init__(self, gltf):
        self.nodes = gltf['nodes']
        self.index = {}
        self.parents = {}
        required = set(ORDER + [b[3] for b in BONES if b[3]])
        for i, node in enumerate(self.nodes):
            name = node.get('name')
            if name in self.index and name in required:
                raise Invalid('duplicate required bone name', name)
            self.index[name] = i
            for child in node.get('children', []):
                if not isinstance(child, int) or child < 0 or child >= len(self.nodes) or child in self.parents:
                    raise Invalid('invalid child index or multiple parents')
                self.parents[child] = i
        for name in required:
            if name not in self.index:
                raise Invalid('missing required bone', name)
        self.order, visiting, visited = [], set(), set()

        def visit(i):
            if i in visiting:
                raise Invalid('node hierarchy cycle')
            if i in visited:
                return
            visiting.add(i)
            if i in self.parents:
                visit(self.parents[i])
            visiting.remove(i)
            visited.add(i)
            self.order.append(i)
        for i in range(len(self.nodes)):
            visit(i)
        self.bind = self.fk({}, 0)

    def fk(self, channels, frame):
        world = np.empty((len(self.nodes), 4, 4))
        for i in self.order:
            node = self.nodes[i]
            name = node.get('name')
            if 'matrix' in node:
                if any(k in node for k in ('translation', 'rotation', 'scale')) or any(n == i for n, _ in channels):
                    raise Invalid('matrix node also has TRS/animation', name)
                local = _finite(node['matrix'], (16,), 'matrix', name).reshape(4, 4, order='F')
                if not np.allclose(local[3], [0, 0, 0, 1]):
                    raise Invalid('non-affine node matrix', name)
            else:
                vals = {}
                for path, default in (('translation', [0, 0, 0]), ('rotation', [0, 0, 0, 1]), ('scale', [1, 1, 1])):
                    vals[path] = _finite(channels[(i, path)][frame] if (i, path) in channels else node.get(path, default), (len(default),), path, name)
                _quat(vals['rotation'], name)
                local = np.eye(4)
                local[:3, :3] = quat_to_mat(vals['rotation']) @ np.diag(vals['scale'])
                local[:3, 3] = vals['translation']
            if abs(np.linalg.det(local[:3, :3])) < 1e-12:
                raise Invalid('singular node transform', name)
            world[i] = world[self.parents[i]] @ local if i in self.parents else local
        if not np.isfinite(world).all():
            raise Invalid('non-finite world transforms')
        return world


def _channels(gltf, binary, rig, anim, frames):
    result = {}
    expected = np.arange(frames) / 30
    for channel in anim['channels']:
        target = channel['target']
        i, path = target['node'], target['path']
        if not isinstance(i, int) or not 0 <= i < len(rig.nodes):
            raise Invalid('invalid animation target node')
        name = rig.nodes[i].get('name')
        if path not in ('rotation', 'translation', 'scale'):
            raise Invalid(f'unsupported animation path: {path}', name)
        sampler = anim['samplers'][channel['sampler']]
        if sampler.get('interpolation', 'LINEAR') != 'LINEAR':
            raise Invalid('only LINEAR sampling supported; no resampling', name)
        times = _accessor(gltf, binary, sampler['input'], 'SCALAR')[:, 0]
        if times.shape != expected.shape:
            raise Invalid('animation frame count does not match source', name)
        bad = np.flatnonzero(np.abs(times - expected) > 2e-6)
        if len(bad) or (np.diff(times) <= 0).any():
            raise Invalid('animation input does not match source 30Hz', name, int(bad[0]) if len(bad) else 0)
        values = _accessor(gltf, binary, sampler['output'], 'VEC4' if path == 'rotation' else 'VEC3')
        if len(values) != frames:
            raise Invalid('animation output frame count mismatch', name)
        if path == 'rotation':
            _quat(values, name)
        if (i, path) in result:
            raise Invalid('duplicate animation channel', name)
        result[i, path] = values
    for name in ORDER:
        if (rig.index[name], 'rotation') not in result:
            raise Invalid('missing required rotation channel', name)
    if (rig.index['mixamorig_Hips'], 'translation') not in result:
        raise Invalid('missing required hips translation channel', 'mixamorig_Hips')
    return result


def _unit(v):
    length = np.linalg.norm(v)
    if not np.isfinite(length) or length < 1e-10:
        raise Invalid('degenerate bone/anatomy direction')
    return v / length


def _anatomy(pos):
    _unit(pos[2] - pos[3])
    _unit(np.cross(pos[1] - pos[0], pos[2] - pos[3]))
    return anatomy_frame(*[p.copy() for p in pos])


def _segments(mask):
    edges = np.diff(np.r_[False, mask, False].astype(int))
    return [(int(a), int(b)) for a, b in zip(np.flatnonzero(edges == 1), np.flatnonzero(edges == -1)) if b - a >= 3]


def audit(glb_path, specs, *, max_direction_deg=5.0, strict_contacts=False,
          contact_height_cm=5.0, contact_drift_cm=5.0,
          source_contact_height=0.08, source_contact_speed=0.25,
          max_source_xz_travel=None):
    """Return {errors, warnings, metrics}; each entry has stage/clip/bone/frame.

    specs maps exact animation names to NPZ paths. Contact limits apply only to
    >=3-frame source toe-contact runs. Contradictory source evidence is warning
    only, even in strict mode. Later bone directions are descriptive, not gates.
    max_source_xz_travel is an optional source-unit displacement hard limit.
    """
    report = {'errors': [], 'warnings': [], 'metrics': []}

    def add(bucket, stage, clip, code, bone=None, frame=None, **extra):
        report[bucket].append(dict(stage=stage, clip=clip, bone=bone, frame=frame, code=code, **extra))

    try:
        for value in (max_direction_deg, contact_height_cm, contact_drift_cm, source_contact_height, source_contact_speed):
            if not np.isfinite(value) or value < 0:
                raise Invalid('thresholds must be finite and nonnegative')
        if max_source_xz_travel is not None and (not np.isfinite(max_source_xz_travel) or max_source_xz_travel < 0):
            raise Invalid('max_source_xz_travel must be finite and nonnegative')
        if not specs:
            raise Invalid('at least one clip specification required')
        gltf, binary = read_glb(glb_path)
        rig = Rig(gltf)
    except (ValueError, KeyError, IndexError, TypeError, OSError, AssertionError, struct.error) as exc:
        add('errors', 'asset', None, 'invalid_asset', getattr(exc, 'bone', None), getattr(exc, 'frame', None), message=str(exc))
        return report
    for clip, path in specs.items():
        stage = 'source'
        try:
            joints, contacts = _source(path)
            frames = len(joints)
            travel = np.linalg.norm((joints[:, J['Hips']] - joints[0, J['Hips']])[:, [0, 2]], axis=1)
            worst = int(travel.argmax())
            add('metrics', stage, clip, 'source_motion', frame=worst, frames=frames, xz_travel=float(travel[worst]), semantic_intent_verified=False)
            if max_source_xz_travel is not None and travel[worst] > max_source_xz_travel:
                add('errors', stage, clip, 'source_travel_limit', frame=worst, value=float(travel[worst]))
            if contacts is None:
                add('warnings', stage, clip, 'missing_contacts', message='No contact acceptance evidence; airborne motion is not assumed erroneous')
            stage = 'animation'
            matches = [a for a in gltf.get('animations', []) if a.get('name') == clip]
            if len(matches) != 1:
                raise Invalid('specified clip missing or duplicated')
            channels = _channels(gltf, binary, rig, matches[0], frames)
            worlds = np.stack([rig.fk(channels, f) for f in range(frames)])
            stage = 'direction'
            names = ['mixamorig_' + n for n in ('Hips', 'Head', 'LeftArm', 'RightArm')]
            align = _anatomy([rig.bind[rig.index[n], :3, 3] for n in names]) @ _anatomy([joints[0, J[n]] for n in ('Hips', 'Head', 'LeftArm', 'RightArm')]).T
            for bone, src, aim, child in BONES:
                i = rig.index[bone]
                if child:
                    have = worlds[:, rig.index[child], :3, 3] - worlds[:, i, :3, 3]
                else:
                    # Leaf aim is a material direction, not its animated parent-to-leaf offset.
                    rest = rig.bind[i, :3, 3] - rig.bind[rig.index[BONE_PARENT[bone]], :3, 3]
                    local = np.linalg.solve(rig.bind[i, :3, :3], rest)
                    have = worlds[:, i, :3, :3] @ local
                angles = []
                for f in range(frames):
                    wanted = _unit(align @ source_aim(joints[f], src, aim, SRC_PARENT.get(src)))
                    angles.append(float(np.degrees(np.arccos(np.clip(_unit(have[f]) @ wanted, -1, 1)))))
                worst = int(np.argmax(angles))
                add('metrics', stage, clip, 'bone_direction', bone, worst, first_deg=angles[0], max_deg=angles[worst])
                if angles[0] > max_direction_deg:
                    add('errors', stage, clip, 'first_direction_limit', bone, 0, degrees=angles[0], limit=max_direction_deg)
            stage = 'contacts'
            if contacts is not None:
                for side, col, joint in (('Left', 1, 70), ('Right', 4, 75)):
                    bone = f'mixamorig_{side}ToeBase'
                    i = rig.index[bone]
                    toe = worlds[:, i, :3, 3]
                    source = joints[:, joint]
                    floor = float(rig.bind[i, 1, 3])
                    runs = _segments(contacts[:, col])
                    add('metrics', stage, clip, 'contact_evidence', bone, runs=len(runs), bind_toe_y_m=floor)
                    for a, b in runs:
                        height = np.abs(toe[a:b, 1] - floor) * 100
                        drift = np.linalg.norm((toe[a:b] - toe[a])[:, [0, 2]], axis=1) * 100
                        h, d = int(height.argmax()), int(drift.argmax())
                        source_height = np.abs(source[a:b, 1] - source[:, 1].min())
                        source_speed = np.linalg.norm(np.diff(source[a:b], axis=0), axis=1) * 30
                        contradiction = bool(source_height.max() > source_contact_height or source_speed.max() > source_contact_speed)
                        add('metrics', stage, clip, 'contact_segment', bone, a + h, start=a, end=b - 1,
                            height_cm=float(height[h]), drift_cm=float(drift[d]), drift_frame=a + d,
                            source_height=float(source_height.max()), source_speed=float(source_speed.max()), contradictory=contradiction)
                        if contradiction:
                            add('warnings', stage, clip, 'source_contact_contradiction', bone, a + int(source_height.argmax()), message='Predicted contact conflicts with source toe position/speed; no grounding inferred')
                        if height[h] > contact_height_cm or drift[d] > contact_drift_cm:
                            bucket = 'errors' if strict_contacts and not contradiction else 'warnings'
                            add(bucket, stage, clip, 'contact_deviation', bone, a + h, height_cm=float(height[h]), drift_cm=float(drift[d]), drift_frame=a + d)
        except (ValueError, KeyError, IndexError, TypeError, OSError, AssertionError, EOFError) as exc:
            add('errors', stage, clip, 'invalid_' + stage, getattr(exc, 'bone', None), getattr(exc, 'frame', None), message=str(exc))
    return report


def audit_runtime(path, specs, *, strict_contacts=False, contact_height_cm=5.0, contact_drift_cm=5.0,
                  source_contact_height=0.08, source_contact_speed=0.25):
    report = {'errors': [], 'warnings': [], 'metrics': []}
    stage, clip = 'runtime', None
    try:
        if any(not np.isfinite(v) or v < 0 for v in (contact_height_cm, contact_drift_cm, source_contact_height, source_contact_speed)):
            raise Invalid('thresholds must be finite and nonnegative')
        with open(path, encoding='utf-8') as stream:
            runtime = json.load(stream)
        clip = runtime['clip']
        for error in runtime['errors']:
            report['errors'].append(dict(stage=stage, clip=clip, bone=None, frame=None, code='runtime_binding', message=str(error)))
        for warning in runtime['warnings']:
            report['warnings'].append(dict(stage=stage, clip=clip, bone=None, frame=None, code='runtime_selection', message=str(warning)))
        if runtime['errors']:
            return report
        if clip not in specs:
            raise Invalid('runtime clip has no explicit source NPZ mapping')
        joints, contacts = _source(specs[clip])
        samples = runtime['frames']
        times = np.asarray([f['sampledTimeSeconds'] for f in samples], dtype=float)
        if not len(times) or not np.isfinite(times).all() or (np.diff(times) <= 0).any():
            raise Invalid('invalid runtime sample times')
        if abs(times[0]) > 2e-6 or abs(times[-1] - (len(joints) - 1) / 30) > 2e-5:
            raise Invalid('runtime duration does not match source')
        if len(times) > 1 and np.diff(times).max() > 1 / 30 + 2e-5:
            raise Invalid('runtime samples must cover source at >=30Hz')
        source_frames = np.rint(times * 30).astype(int)
        for side, key, col, joint in (('Left', 'leftToes', 1, 70), ('Right', 'rightToes', 4, 75)):
            bone = f'{side}Toes'
            toe = _finite([s['positions'][key]['world'] for s in samples], (len(samples), 3), 'runtime toe', bone)
            bind = _finite(runtime['bindPositions'][key]['world'], (3,), 'runtime bind toe', bone)
            if contacts is None:
                report['warnings'].append(dict(stage=stage, clip=clip, bone=bone, frame=None, code='missing_contacts'))
                continue
            for a, b in _segments(contacts[:, col]):
                indices = np.flatnonzero((source_frames >= a) & (source_frames < b))
                if not len(indices):
                    raise Invalid('runtime samples miss a contact segment', bone, a)
                height = np.abs(toe[indices, 1] - bind[1]) * 100
                drift = np.linalg.norm((toe[indices] - toe[indices[0]])[:, [0, 2]], axis=1) * 100
                h, d = int(height.argmax()), int(drift.argmax())
                source = joints[:, joint]
                contradiction = bool(np.abs(source[a:b, 1] - source[:, 1].min()).max() > source_contact_height or np.linalg.norm(np.diff(source[a:b], axis=0), axis=1).max() * 30 > source_contact_speed)
                record = dict(stage=stage, clip=clip, bone=bone, frame=int(source_frames[indices[h]]), code='contact_segment', start=a, end=b - 1, height_cm=float(height[h]), drift_cm=float(drift[d]), contradictory=contradiction)
                report['metrics'].append(record)
                if contradiction:
                    report['warnings'].append(dict(stage=stage, clip=clip, bone=bone, frame=a, code='source_contact_contradiction'))
                if height[h] > contact_height_cm or drift[d] > contact_drift_cm:
                    report['errors' if strict_contacts and not contradiction else 'warnings'].append(dict(record, code='contact_deviation'))
    except (ValueError, KeyError, IndexError, TypeError, OSError, AssertionError, struct.error) as exc:
        report['errors'].append(dict(stage=stage, clip=clip, bone=getattr(exc, 'bone', None), frame=getattr(exc, 'frame', None), code='invalid_runtime', message=str(exc)))
    return report


def audit_calibrated(glb_path, specs, source, actor, *, runtime_path=None, travels=None):
    from kimodo_rig import Hierarchy, ORIENTATION_LIMIT_DEG, asset_key, identity, motion, validate_profiles

    import hashlib
    report = {'schema_version': 1, 'errors': [], 'warnings': [], 'metrics': [],
              'inputs': {'source_profile_sha256': hashlib.sha256(json.dumps(source, sort_keys=True).encode()).hexdigest(),
                         'actor_profile_sha256': hashlib.sha256(json.dumps(actor, sort_keys=True).encode()).hexdigest()},
              'visual_acceptance': 'not_tested', 'orientation_limit_deg': ORIENTATION_LIMIT_DEG}
    stage, clip = 'asset', None
    try:
        if not specs:
            raise Invalid('At least one calibrated clip must be specified')
        report['inputs']['model'] = identity(glb_path)
        gltf, binary = read_glb(glb_path)
        validate_profiles(source, actor, gltf)
        original = actor['asset_identity']
        if asset_key(gltf, original['accessor_count'], original['view_count']) != original['sha256']:
            raise Invalid('Original asset metadata changed')
        length = actor['binary_byte_length']
        if len(binary) < length or hashlib.sha256(binary[:length]).hexdigest() != actor['binary_sha256']:
            raise Invalid('Original mesh, weights or bind binary changed')
        if gltf.get('animations', [])[:len(original['existing_animations'])] != original['existing_animations']:
            raise Invalid('Existing actor animations changed')
        rig = Hierarchy(gltf)
        align = np.asarray(actor['alignment'])
        placement = actor['placement']
        runtime = None
        if runtime_path is not None:
            with open(runtime_path, encoding='utf-8') as stream:
                runtime = json.load(stream)
            report['inputs']['runtime'] = identity(runtime_path)
            if runtime['errors'] or runtime['explicitDonor'] or not runtime.get('directPlayback', False):
                raise Invalid('Runtime did not directly play all own channels')
            if runtime.get('targetSha256') != report['inputs']['model']['sha256'] or runtime.get('sourceSha256') != report['inputs']['model']['sha256']:
                raise Invalid('Runtime sampled a different final model or source')
            runtime_profile = runtime.get('actorProfile')
            runtime_config = runtime.get('modelConfig')
            if not runtime_profile or identity(runtime_profile['path'])['sha256'] != runtime_profile['sha256']:
                raise Invalid('Runtime actor profile receipt is missing or stale')
            with open(runtime_profile['path'], encoding='utf-8') as stream:
                if json.load(stream) != actor:
                    raise Invalid('Runtime used a different actor profile')
            if not runtime_config or runtime_config['sha256'] != actor['config']['sha256'] or identity(runtime_config['path'])['sha256'] != runtime_config['sha256']:
                raise Invalid('Runtime used a different placement configuration')
            actual_placement = _finite([runtime['modelScale'], runtime['modelYawDegrees'], runtime.get('groundOffsetY', 0)], (3,), 'runtime placement')
            expected_placement = _finite([placement['scale'], placement['yaw_offset'], placement['ground_offset_y']], (3,), 'profile placement')
            if np.max(np.abs(actual_placement - expected_placement)) > 1e-5:
                raise Invalid('Runtime placement does not match actor profile')
        report['inputs']['sources'] = {name: identity(path) for name, path in specs.items()}
        for clip, path in specs.items():
            stage = 'source'
            joints, rotations = motion(path, source)
            _, contacts = _source(path)
            count = len(joints)
            stage = 'animation'
            matches = [a for a in gltf.get('animations', []) if a.get('name') == clip]
            if len(matches) != 1:
                raise Invalid('Specified calibrated clip missing or duplicated')
            animation = matches[0]
            channels = {}
            for channel in animation['channels']:
                i, kind = channel['target']['node'], channel['target']['path']
                if type(i) is not int or not 0 <= i < len(rig.nodes) or kind not in ('rotation', 'translation'):
                    raise Invalid('Invalid calibrated channel target')
                sampler = animation['samplers'][channel['sampler']]
                if sampler.get('interpolation', 'LINEAR') != 'LINEAR':
                    raise Invalid('Calibrated clips require LINEAR samples')
                times = _accessor(gltf, binary, sampler['input'], 'SCALAR')[:, 0]
                if len(times) != count or not np.allclose(times, np.arange(count) / 30, rtol=0, atol=2e-6):
                    raise Invalid('Calibrated sampling time mismatch')
                values = _accessor(gltf, binary, sampler['output'], 'VEC4' if kind == 'rotation' else 'VEC3')
                if len(values) != count or (i, kind) in channels:
                    raise Invalid('Duplicate channel or incorrect value count')
                if kind == 'rotation':
                    _quat(values, rig.nodes[i].get('name'))
                channels[i, kind] = values
            expected = {(bone['node'], 'rotation') for bone in actor['bones'].values()}
            expected.add((actor['bones']['hips']['node'], 'translation'))
            if set(channels) != expected:
                raise Invalid('Calibrated channels differ from actor profile')
            if runtime is not None:
                bound = [(c['node'], c['path']) for c in runtime['targetChannels']]
                if len(bound) != len(expected) or set(bound) != expected:
                    raise Invalid('Runtime channel targets differ from final actor channels')
            worlds = np.stack([rig.fk(channels, f) for f in range(count)])
            if runtime is not None:
                if runtime['clip'] != clip:
                    raise Invalid('Runtime clip name mismatch')
                samples = runtime['frames']
                times = _finite([s['sampledTimeSeconds'] for s in samples], (len(samples),), 'runtime sample times')
                if len(times) < count or abs(times[0]) > 2e-6 or abs(times[-1] - (count - 1) / 30) > 2e-5 or (np.diff(times) <= 0).any() or np.diff(times).max() > 1 / 30 + 2e-5:
                    raise Invalid('Runtime did not cover the full 30Hz source')
                nearest = np.abs(times[:, None] - np.arange(count)[None] / 30).argmin(axis=0)
                if np.max(np.abs(times[nearest] - np.arange(count) / 30)) > 2e-5:
                    raise Invalid('Runtime samples miss source key times')
                yaw = np.radians(placement['yaw_offset'])
                c, s = np.cos(yaw), np.sin(yaw)
                placed = np.eye(4)
                placed[:3, :3] = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]]) * placement['scale']
                placed[:3, 3] = placed[:3, :3] @ [0, placement['ground_offset_y'], 0]
                for bone in actor['bones'].values():
                    i = bone['node']
                    for f, sample in enumerate(nearest):
                        record = samples[sample]['nodeTransforms'][str(i)]
                        matrix = _finite(record['nodeWorldMatrix'], (16,), 'runtime node matrix').reshape(4, 4, order='F')
                        world = _finite(record['placedWorldMatrix'], (16,), 'runtime placed matrix').reshape(4, 4, order='F')
                        if np.max(np.abs(worlds[f, i] - matrix)) > 2e-4 or np.max(np.abs(world - placed @ matrix)) > 2e-4:
                            raise Invalid('Runtime matrix differs from final-file FK or placement', bone['name'], f)
                        worlds[f, i] = matrix
            stage = 'orientation'
            for role, bone in actor['bones'].items():
                i, s = bone['node'], bone['source_joint']
                have = worlds[:, i, :3, :3]
                u, _, vt = np.linalg.svd(have)
                material = (u @ vt) @ np.asarray(bone['material_frame'])
                canonical = np.einsum('ab,tbc->tac', align.T, material)
                desired = rotations[:, s] @ np.asarray(bone['source_frame'])
                difference = np.swapaxes(desired, -1, -2) @ canonical
                angles = np.degrees(np.arccos(np.clip((np.trace(difference, axis1=-2, axis2=-1) - 1) / 2, -1, 1)))
                worst = int(angles.argmax())
                metric = dict(stage=stage, clip=clip, bone=role, frame=worst, code='full_orientation', max_deg=float(angles[worst]))
                report['metrics'].append(metric)
                if angles[worst] > ORIENTATION_LIMIT_DEG:
                    report['errors'].append(dict(metric, code='orientation_limit', limit=ORIENTATION_LIMIT_DEG))
            stage = 'root'
            travel = (travels or {}).get(clip, 1.0)
            if not np.isfinite(travel) or travel < 0:
                raise Invalid('Invalid calibrated travel factor')
            hips = actor['bones']['hips']['node']
            bind = rig.bind[hips, :3, 3]
            actual = worlds[:, hips, :3, 3]
            canonical = (actual - bind) @ align / actor['body_scale']
            wanted = joints[:, 0] - [0, source['standing_hips_height'], 0]
            wanted[:, [0, 2]] *= travel
            errors = np.linalg.norm(canonical - wanted, axis=1)
            worst = int(errors.argmax())
            report['metrics'].append(dict(stage=stage, clip=clip, bone='hips', frame=worst, code='root_trajectory', max_source_m=float(errors[worst]), travel=travel))
            if errors[worst] > 2e-4:
                report['errors'].append(dict(stage=stage, clip=clip, bone='hips', frame=worst, code='root_trajectory_limit', max_source_m=float(errors[worst]), limit_source_m=2e-4))
            stage = 'contacts'
            for side, col in (('left', 1), ('right', 4)):
                role = side + 'Toes'
                i = actor['bones'][role]['node']
                toe = worlds[:, i, :3, 3] * placement['scale']
                floor = rig.bind[i, 1, 3] * placement['scale']
                if contacts is None:
                    report['warnings'].append(dict(stage=stage, clip=clip, bone=role, code='missing_contacts'))
                    continue
                joint = actor['bones'][role]['source_joint']
                for a, b in _segments(contacts[:, col]):
                    height = np.abs(toe[a:b, 1] - floor) * 100
                    drift = np.linalg.norm((toe[a:b] - toe[a])[:, [0, 2]], axis=1) * 100
                    source_toe = joints[:, joint]
                    contradiction = bool(np.abs(source_toe[a:b, 1] - source_toe[:, 1].min()).max() > 0.08 or np.linalg.norm(np.diff(source_toe[a:b], axis=0), axis=1).max() * 30 > 0.25)
                    record = dict(stage=stage, clip=clip, bone=role, frame=a + int(height.argmax()), code='contact_segment',
                                  height_cm=float(height.max()), drift_cm=float(drift.max()), contradictory=contradiction)
                    report['metrics'].append(record)
                    if contradiction or height.max() > 5 or drift.max() > 5:
                        report['warnings'].append(dict(record, code='source_contact_contradiction' if contradiction else 'contact_deviation'))
    except (ValueError, KeyError, IndexError, TypeError, OSError, AssertionError, struct.error, EOFError) as exc:
        report['errors'].append(dict(stage=stage, clip=clip, bone=getattr(exc, 'bone', None), frame=getattr(exc, 'frame', None), code='invalid_' + stage, message=str(exc)))
    report['orientation_status'] = 'rejected' if report['errors'] else 'verified'
    report['contact_status'] = 'not_certified'
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument('--glb')
    inputs.add_argument('--runtime-report', help='JSON sampled by offscreenRender -Paudit, includes target model placement')
    parser.add_argument('--clip', action='append', required=True, help='name=path.npz (repeatable)')
    parser.add_argument('--source-profile')
    parser.add_argument('--actor-profile')
    parser.add_argument('--calibrated-glb', help='Final actor GLB when checking a runtime calibrated report')
    parser.add_argument('--travel', action='append', default=[], help='Calibrated clip=factor; defaults to 1')
    parser.add_argument('--max-direction-deg', type=float, default=5)
    parser.add_argument('--strict-contacts', action='store_true')
    parser.add_argument('--contact-height-cm', type=float, default=5)
    parser.add_argument('--contact-drift-cm', type=float, default=5)
    parser.add_argument('--source-contact-height', type=float, default=0.08)
    parser.add_argument('--source-contact-speed', type=float, default=0.25)
    parser.add_argument('--max-source-xz-travel', type=float)
    args = parser.parse_args(argv)
    if args.runtime_report and args.max_source_xz_travel is not None:
        parser.error('--max-source-xz-travel is only supported with --glb')
    specs = {}
    for value in args.clip:
        name, sep, path = value.partition('=')
        if not sep or not name or not path or name in specs:
            parser.error('--clip requires unique name=path')
        specs[name] = path
    if args.travel and not args.source_profile:
        parser.error('--travel requires calibrated profiles')
    if args.source_profile or args.actor_profile or args.calibrated_glb:
        if not args.source_profile or not args.actor_profile or (args.runtime_report and not args.calibrated_glb):
            parser.error('Calibrated audit requires both profiles and a final GLB for runtime reports')
        if args.strict_contacts or args.max_source_xz_travel is not None or args.max_direction_deg != 5 or args.contact_height_cm != 5 or args.contact_drift_cm != 5 or args.source_contact_height != 0.08 or args.source_contact_speed != 0.25:
            parser.error('Legacy audit overrides are not supported by calibrated audit')
        from kimodo_rig import load
        travels = {}
        for value in args.travel:
            name, sep, factor = value.partition('=')
            if not sep or name not in specs or name in travels:
                parser.error('--travel requires unique specified clip=factor')
            try:
                travels[name] = float(factor)
            except ValueError:
                parser.error('--travel factor must be numeric')
        result = audit_calibrated(args.glb or args.calibrated_glb, specs, load(args.source_profile), load(args.actor_profile), runtime_path=args.runtime_report, travels=travels)
        print(json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2))
        return int(bool(result['errors']))
    kwargs = vars(args).copy()
    del kwargs['glb'], kwargs['clip'], kwargs['runtime_report'], kwargs['source_profile'], kwargs['actor_profile'], kwargs['calibrated_glb'], kwargs['travel']
    result = (audit_runtime(args.runtime_report, specs, **{k: kwargs[k] for k in (
        'strict_contacts', 'contact_height_cm', 'contact_drift_cm', 'source_contact_height', 'source_contact_speed')})
              if args.runtime_report else audit(args.glb, specs, **kwargs))
    print(json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2))
    return int(bool(result['errors']))


if __name__ == '__main__':
    sys.exit(main())
