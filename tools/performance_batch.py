import argparse
import copy
import hashlib
import json
import math
from pathlib import Path
import re
import sys
import time

import numpy as np

from glb_skirt_fix import world_matrices
from kimodo_audit import _accessor
from kimodo_retarget import read_glb, write_glb

ROOT = Path(__file__).resolve().parents[1]


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def load(path):
    return json.loads(Path(path).read_text(encoding='utf-8'))


def save(path, value):
    path = Path(path)
    path.write_text(json.dumps(value, ensure_ascii=False, allow_nan=False, indent=2) + '\n', encoding='utf-8')


def resolve(value):
    path = Path(value)
    return path if path.is_absolute() else ROOT / path


def candidate_path(value):
    path = Path(value).resolve()
    if path.is_relative_to((ROOT / 'run').resolve()):
        raise ValueError('Candidate tools cannot write to the game run directory')
    return path


def key_for(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def report_identity(reports):
    return {path.relative_to(reports).as_posix(): digest(path) for path in sorted(reports.glob('*/poses--*.json'))}


def pages(text):
    result, current = [], ''
    for char in text:
        if len((current + char).encode('utf-16-le')) // 2 > 54:
            result.append(current)
            current = ''
        current += char
    if current:
        result.append(current)
    return result


def compile_plan(manifest):
    source = resolve(manifest['source'])
    if digest(source) != manifest['source_sha256']:
        raise ValueError('Source snapshot changed; review the performance manifest')
    raw = source.read_text(encoding='utf-8').splitlines()
    actors = {actor['id'] for actor in manifest['actors']}
    for actor in manifest['actors']:
        if not re.fullmatch(r'[a-z][a-z0-9_]*', actor['id']) or not re.fullmatch(r'[a-z][a-z0-9_]*', actor['model_id']):
            raise ValueError('Actor ids must be safe names')
    for asset in manifest['assets']:
        if not re.fullmatch(r'[a-z][a-z0-9_]*', asset['id']) or not re.fullmatch(r'[a-z][a-z0-9_]*', asset['clip']):
            raise ValueError('Asset ids and clips must be safe names')
        if not math.isfinite(asset['duration_seconds']) or not 0 < asset['duration_seconds'] <= 10:
            raise ValueError('Clip duration must be between zero and ten seconds')
    assets = {asset['id']: asset for asset in manifest['assets']}
    if len(assets) != len(manifest['assets']):
        raise ValueError('Duplicate asset id')
    if len({asset['clip'] for asset in assets.values()}) != len(assets):
        raise ValueError('Duplicate clip name')
    plan = {'id': manifest['id'], 'source_sha256': digest(source), 'beats': [], 'total_ticks': 0,
            'expression_backend': manifest['expression_backend'], 'interactions': manifest['interactions']}
    used = set()
    for beat in manifest['beats']:
        cursor, rows, line_ticks = 0, [], {}
        for number in beat['source_lines']:
            if number in used:
                raise ValueError(f'Duplicate source line {number}')
            used.add(number)
            match = re.fullmatch(r'\s*(?:(\w+)\s+)?("(?:[^"\\]|\\.)*")\s*:?', raw[number - 1])
            if not match:
                raise ValueError(f'Unsupported source text at L{number}')
            channel, literal = match.groups()
            channel = channel or 'choice'
            if channel not in actors | {'n', 'anon_in', 'choice'}:
                raise ValueError(f'Unsupported channel {channel}')
            line_ticks[number] = cursor
            chunks = pages(json.loads(literal))
            for index, text in enumerate(chunks):
                ticks = max(40, math.ceil(len(text.encode('utf-16-le')) // 2 * 20 / 6))
                rows.append({'line': number, 'channel': channel, 'text': text, 'at': cursor,
                             'ticks': ticks, 'page': index + 1, 'pages': len(chunks)})
                cursor += ticks
            cursor += 6
        cues = []
        for cue in manifest['body_cues']:
            if cue['line'] not in line_ticks:
                continue
            asset = assets[cue['asset']]
            if cue['actor'] not in asset['actors']:
                raise ValueError(f"Asset {asset['id']} is not assigned to {cue['actor']}")
            at = line_ticks[cue['line']] + cue['offset_ticks']
            cues.append({**cue, 'at': at, 'clip': asset['clip'], 'duration_ticks': math.ceil(asset['duration_seconds'] * 20)})
        cues.sort(key=lambda cue: cue['at'])
        for actor in actors:
            actor_cues = [cue for cue in cues if cue['actor'] == actor]
            if any(a['at'] + a['duration_ticks'] > b['at'] for a, b in zip(actor_cues, actor_cues[1:])):
                raise ValueError(f'Overlapping body cues for {actor} in {beat["id"]}')
        duration = max([cursor] + [cue['at'] + cue['duration_ticks'] for cue in cues]) + 10
        expressions = [{**cue, 'at': line_ticks[cue['line']], 'status': 'deferred_not_rendered'}
                       for cue in manifest['expression_cues'] if cue['line'] in line_ticks]
        gaze = [{**cue, 'at': line_ticks[cue['line']], 'rendered': False}
                for cue in manifest['gaze_cues'] if cue['line'] in line_ticks]
        plan['beats'].append({**beat, 'start_tick': plan['total_ticks'], 'duration_ticks': duration,
                              'rows': rows, 'body': cues, 'expressions': expressions, 'gaze': gaze})
        plan['total_ticks'] += duration
    for cue in manifest['body_cues'] + manifest['expression_cues'] + manifest['gaze_cues']:
        if cue['line'] not in used:
            raise ValueError(f'Cue references unselected L{cue["line"]}')
    for a, b in zip(plan['beats'], plan['beats'][1:]):
        if a['exit'] != b['entry']:
            raise ValueError(f'Incompatible beat states: {a["id"]} -> {b["id"]}')
    plan['metrics'] = {'source_texts': len(used), 'body_uses': sum(len(b['body']) for b in plan['beats']),
                       'unique_assets': len(assets), 'existing_assets': sum(a['backend'] == 'existing' for a in assets.values()),
                       'generation_jobs': sum(a['backend'] == 'kimodo' for a in assets.values()),
                       'expression_cues_deferred': sum(len(b['expressions']) for b in plan['beats'])}
    return plan


def sample_clip(gltf, binary, name, times):
    matches = [animation for animation in gltf.get('animations', []) if animation['name'] == name]
    if len(matches) != 1:
        raise ValueError(f'Expected exactly one {name}')
    result = {}
    for channel in matches[0]['channels']:
        sampler = matches[0]['samplers'][channel['sampler']]
        if sampler.get('interpolation', 'LINEAR') != 'LINEAR':
            raise ValueError('Only LINEAR clips supported')
        key = (channel['target']['node'], channel['target']['path'])
        source_times = _accessor(gltf, binary, sampler['input'], 'SCALAR')[:, 0]
        values = _accessor(gltf, binary, sampler['output'], 'VEC4' if key[1] == 'rotation' else 'VEC3')
        samples = []
        for t in times:
            i = max(0, min(int(np.searchsorted(source_times, t, side='right')) - 1, len(source_times) - 2))
            u = np.clip((t - source_times[i]) / (source_times[i + 1] - source_times[i]), 0, 1)
            start, end = values[i], values[i + 1]
            if key[1] == 'rotation' and start @ end < 0:
                end = -end
            value = start * (1 - u) + end * u
            if key[1] == 'rotation':
                value /= np.linalg.norm(value)
            samples.append(value)
        result[key] = np.asarray(samples)
    return result


def blend_quaternions(base, motion, weights):
    motion = np.where((base * motion).sum(axis=1, keepdims=True) < 0, -motion, motion)
    result = base * (1 - weights[:, None]) + motion * weights[:, None]
    return result / np.linalg.norm(result, axis=1, keepdims=True)


def append_pose(gltf, binary, name, times, channels):
    if name in {animation['name'] for animation in gltf.get('animations', [])}:
        raise ValueError(f'Duplicate output clip {name}')

    def accessor(values, kind):
        array = np.asarray(values, dtype='<f4')
        binary.extend(b'\0' * (-len(binary) % 4))
        index = len(gltf['bufferViews'])
        gltf['bufferViews'].append({'buffer': 0, 'byteOffset': len(binary), 'byteLength': array.nbytes})
        binary.extend(array.tobytes())
        value = {'bufferView': index, 'componentType': 5126, 'count': len(array), 'type': kind}
        if kind == 'SCALAR':
            value.update(min=[float(array.min())], max=[float(array.max())])
        gltf['accessors'].append(value)
        return len(gltf['accessors']) - 1

    time_index = accessor(times, 'SCALAR')
    animation = {'name': name, 'samplers': [], 'channels': []}
    for (node, path), values in channels.items():
        output = accessor(values, 'VEC4' if path == 'rotation' else 'VEC3')
        animation['channels'].append({'sampler': len(animation['samplers']), 'target': {'node': node, 'path': path}})
        animation['samplers'].append({'input': time_index, 'output': output, 'interpolation': 'LINEAR'})
    gltf.setdefault('animations', []).append(animation)
    gltf['buffers'][0]['byteLength'] = len(binary)


def merge_actor(manifest, actor, reports, output):
    gltf, binary = read_glb(resolve(actor['base']))
    prefix = bytes(binary)
    original = copy.deepcopy(gltf)
    names = {node.get('name'): i for i, node in enumerate(gltf['nodes'])}
    world, parents = world_matrices(gltf)
    sampling = load(reports / 'sampling.json')
    if sampling['inputs']['model'] != digest(resolve(actor['base'])) or any(digest(path) != value for path, value in sampling['reports'].items()):
        raise ValueError('Target sampling inputs or reports changed')
    hips = names[actor['bones']['hips']]
    lower = {hips}
    for name in ['leftToes', 'rightToes']:
        current = names[actor['bones'][name]]
        while current != hips:
            lower.add(current)
            current = parents[current]
    results = []
    for asset in manifest['assets']:
        if asset['backend'] != 'kimodo' or actor['id'] not in asset['actors']:
            continue
        report = load(reports / f'poses--{asset["clip"]}.json')
        if not report['ok'] or report['errors'] or report['resolvedChannels'] != report['sourceChannels']:
            raise ValueError(f'Unbound gesture: {actor["id"]}/{asset["id"]}')
        if digest(report['target']) != digest(resolve(actor['base'])):
            raise ValueError('Target pose report does not match actor base')
        times = np.asarray([frame['sampledTimeSeconds'] for frame in report['frames']])
        channels = sample_clip(gltf, binary, 'soyo_seated_probe', np.zeros(len(times)))
        reference = {key: value.copy() for key, value in channels.items()}
        blend = manifest['generation']['endpoint_blend_seconds']
        u = np.clip(np.minimum(times, times[-1] - times) / blend, 0, 1)
        weights = u ** 3 * (10 - 15 * u + 6 * u * u)
        for index, channel in enumerate(report['targetChannels']):
            key = (channel['node'], channel['path'])
            if key not in channels:
                raise ValueError(f'Unexpected target channel {key}')
            if channel['path'] != 'rotation' or channel['node'] in lower:
                continue
            values = np.asarray([frame['targetValues'][index] for frame in report['frames']])
            channels[key] = blend_quaternions(channels[key], values, weights)
        max_angle = max(float(np.degrees(2 * np.arccos(np.clip(np.abs((reference[key] * value).sum(axis=1)), 0, 1))).max())
                        for key, value in channels.items() if key[1] == 'rotation')
        if max_angle < 1:
            raise ValueError(f'No usable upper-body motion in {asset["id"]}')
        contact = {}
        for label in ['leftToes', 'rightToes']:
            positions = []
            for frame in range(len(times)):
                current = copy.deepcopy(gltf)
                for (node, path), value in channels.items():
                    current['nodes'][node][path] = value[frame].tolist()
                posed, _ = world_matrices(current)
                positions.append(posed[names[actor['bones'][label]]][:3, 3] * actor['scale'])
            positions = np.asarray(positions)
            floor = world[names[actor['bones'][label]]][1, 3] * actor['scale']
            contact[label] = {'height_cm': float(np.abs(positions[:, 1] - floor).max() * 100),
                              'drift_cm': float(np.linalg.norm(positions[:, [0, 2]] - positions[0, [0, 2]], axis=1).max() * 100)}
        if any(value['height_cm'] > 5 or value['drift_cm'] > 5 for value in contact.values()):
            raise ValueError(f'Existing seated lower-body contact failed for {actor["id"]}')
        append_pose(gltf, binary, asset['clip'], times, channels)
        results.append({'asset': asset['id'], 'clip': asset['clip'], 'frames': len(times), 'contact': contact,
                        'max_authored_upper_body_angle_deg': max_angle,
                        'endpoint_max_component_gap': max(float(np.abs(value[[0, -1]] - reference[key][[0, -1]]).max()) for key, value in channels.items()),
                        'lower_body_policy': 'existing seated first pose; no synthetic gesture',
                        'source_report_sha256': digest(reports / f'poses--{asset["clip"]}.json'),
                        'visual_acceptance': 'pending', 'hand_object_contact': 'not_evaluated'})
    if bytes(binary[:len(prefix)]) != prefix or gltf['meshes'] != original['meshes'] or gltf['skins'] != original['skins']:
        raise ValueError('Actor geometry or skin changed')
    if Path(output).exists():
        raise ValueError(f'Refusing to overwrite {output}')
    write_glb(output, gltf, binary)
    return {'actor': actor['id'], 'base_sha256': digest(resolve(actor['base'])), 'output': str(output),
            'output_sha256': digest(output), 'clips': [animation['name'] for animation in gltf['animations']],
            'gestures': results, 'mesh_skin_binary_prefix_unchanged': True,
            'status': 'candidate_pending_visual_and_interaction_acceptance'}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=['plan', 'import'])
    parser.add_argument('--manifest', required=True)
    parser.add_argument('--output', required=True)
    parser.add_argument('--reports')
    parser.add_argument('--script', help='Compile the plan and the checked-in rehearsal template into a single show source')
    args = parser.parse_args()
    started = time.perf_counter()
    try:
        manifest = load(args.manifest)
        plan = compile_plan(manifest)
        output = candidate_path(args.output)
        if args.mode == 'plan':
            save(output, plan)
            if args.script:
                template = (ROOT / 'examples/scripts/shared/performance.js').read_text(encoding='utf-8')
                source = 'var PERFORMANCE_PLAN = ' + json.dumps(plan, ensure_ascii=False, separators=(',', ':')) + ';\n' + template
                candidate_path(args.script).write_text(source, encoding='utf-8')
            print(json.dumps({'status': 'planned', **plan['metrics'], 'total_ticks': plan['total_ticks']}, ensure_ascii=False))
        else:
            output.mkdir(exist_ok=True)
            identity = key_for({'manifest': manifest, 'tool': digest(__file__),
                                'inputs': {actor['id']: digest(resolve(actor['base'])) for actor in manifest['actors']},
                                'reports': report_identity(Path(args.reports))})
            receipt = output / 'import.json'
            if receipt.exists():
                cached = load(receipt)
                if cached['key'] != identity or any(digest(actor['output']) != actor['output_sha256'] for actor in cached['actors']):
                    raise ValueError('Cached import inputs or outputs changed; choose a new output directory')
                print(json.dumps({'status': 'cached', 'actors': len(cached['actors']), 'elapsed_seconds': time.perf_counter() - started}))
                return 0
            actors = [merge_actor(manifest, actor, Path(args.reports) / actor['id'], output / f'{actor["model_id"]}.glb')
                      for actor in manifest['actors']]
            save(receipt, {'key': identity, 'actors': actors, 'elapsed_seconds': time.perf_counter() - started,
                           'visual_acceptance': 'pending', 'published': False})
            print(json.dumps({'status': 'candidate', 'actors': len(actors), 'clips': [len(actor['clips']) for actor in actors],
                              'elapsed_seconds': time.perf_counter() - started}))
        return 0
    except (ValueError, OSError, KeyError) as error:
        print(f'[failed] {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
