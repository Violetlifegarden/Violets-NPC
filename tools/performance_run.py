import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time

from performance_batch import ROOT, candidate_path, compile_plan, digest, key_for, load, resolve, save


def execute(command, log):
    started = time.perf_counter()
    env = dict(os.environ, JAVA_HOME='C:/Program Files/BellSoft/LibericaJDK-21', PYTHONUTF8='1')
    with Path(log).open('wb') as stream:
        result = subprocess.run(command, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT)
    return {'exit_code': result.returncode, 'elapsed_seconds': time.perf_counter() - started, 'log': str(log)}


def render(manifest, folder, candidate, final=False):
    reports = folder / ('final-sampling' if final else 'sampling')
    reports.mkdir(exist_ok=True)
    results = []
    for actor in manifest['actors']:
        output = reports / actor['id']
        clips = [asset['clip'] for asset in manifest['assets'] if asset['backend'] == 'kimodo' and actor['id'] in asset['actors']]
        model = candidate / f'{actor["model_id"]}.glb' if final else resolve(actor['base'])
        keys = {'model': digest(model), 'donor': None if final else digest(candidate / 'candidate.glb'), 'clips': clips,
                'scale': actor['scale'], 'yaw': actor['yaw'],
                'sampler': digest(ROOT / 'src/main/kotlin/com/huashanlunjian/glbrender/tools/OffscreenRender.kt')}
        receipt = output / 'sampling.json'
        if receipt.exists():
            previous = load(receipt)
            if previous['key'] != key_for(keys) or any(digest(path) != value for path, value in previous['reports'].items()):
                raise ValueError(f'Sampling cache mismatch for {actor["id"]}; choose a new batch directory')
            results.append({'actor': actor['id'], 'status': 'cached'})
            continue
        if output.exists():
            raise ValueError(f'Incomplete sampling directory: {output}')
        output.mkdir()
        command = [str(ROOT / 'gradlew.bat'), '--offline', 'offscreenRender', f'-Pglb={model}',
                   '-Pclip=' + ','.join(clips), f'-Pscale={actor["scale"]}', f'-Pyaw={actor["yaw"]}',
                   f'-Paudit={output / "poses.json"}', f'-Pout={output / "preview.png"}', '-Ptime=1.5']
        if not final:
            command.append(f'-Pclips={candidate / "candidate.glb"}')
        result = execute(command, output / 'render.log')
        if result['exit_code']:
            raise ValueError(f'{actor["id"]} sampling failed; see {result["log"]}')
        paths = sorted(output.glob('poses*.json'))
        if len(paths) != len(clips) or any(not load(path)['ok'] for path in paths):
            raise ValueError(f'Missing or invalid sampling reports for {actor["id"]}')
        save(receipt, {'key': key_for(keys), 'inputs': keys, 'reports': {str(path): digest(path) for path in paths}, **result})
        results.append({'actor': actor['id'], 'status': 'sampled', **result})
        print(f'[sampled] {actor["id"]}: {len(paths)} clips', flush=True)
    save(reports / 'batch.json', results)
    return reports


def run(manifest_path, folder, kimodo_root='D:/kimodo', cache=None):
    started = time.perf_counter()
    folder = candidate_path(folder)
    folder.mkdir(exist_ok=True)
    manifest = load(manifest_path)
    plan = compile_plan(manifest)
    save(folder / 'timeline.json', plan)
    cache = candidate_path(cache) if cache else folder / 'generated'
    generation_command = [sys.executable, '-B', str(ROOT / 'tools/kimodo_generate_batch.py'),
                          '--manifest', str(Path(manifest_path).resolve()), '--output', str(cache),
                          '--kimodo-root', kimodo_root]
    generation_result = execute(generation_command, folder / 'generation-command.log')
    if generation_result['exit_code']:
        raise ValueError(f'Generation failed: {generation_result["log"]}')
    generation = load(cache / 'batch.json')
    if any(job['status'] not in ['generated', 'cached'] for job in generation['jobs']):
        raise ValueError('Generation batch has unresolved failures')
    candidate = folder / 'donor'
    sources = generation['jobs']
    if not candidate.exists():
        command = [sys.executable, '-B', str(ROOT / 'tools/kimodo_candidate.py'), '--base', str(ROOT / 'build/scratch/arms.pre-fight.glb'),
                   '--candidate-dir', str(candidate), '--strict-contacts']
        for job in sources:
            command += ['--clip', f'{job["clip"]}={job["source"]}']
        result = execute(command, folder / 'donor-command.log')
        save(folder / 'donor-command.json', result)
    receipt = load(candidate / 'manifest.json')
    if not (candidate / 'candidate.glb').is_file() or 'audit_report' not in receipt:
        raise ValueError('Donor baking failed')
    if digest(candidate / 'candidate.glb') != receipt['output']['sha256'] or digest(candidate / 'audit.json') != receipt['audit_report']['sha256']:
        raise ValueError('Donor candidate or audit was modified')
    if digest(receipt['baseline']['path']) != receipt['baseline']['sha256']:
        raise ValueError('Donor baseline changed')
    if {job['clip'] for job in sources} != {clip['name'] for clip in receipt['clips']}:
        raise ValueError('Donor clip set differs from generation batch')
    for clip in receipt['clips']:
        job = next(job for job in sources if job['clip'] == clip['name'])
        if Path(clip['source']['path']).resolve() != Path(job['source']).resolve() or digest(job['source']) != clip['source']['sha256']:
            raise ValueError('Donor source changed')
    audit = load(candidate / 'audit.json')
    if manifest['generation']['import_policy'] != 'generated_upper_body_on_existing_seated_lower_body':
        raise ValueError('Only the declared seated upper-body composition is supported by this pilot')
    non_contact = [error for error in audit['errors'] if error.get('code') != 'contact_deviation' or error.get('stage') != 'contacts']
    if non_contact:
        raise ValueError(f'Donor has structural/direction errors: {non_contact[:3]}')
    import numpy as np
    from kimodo_audit import _source
    from kimodo_retarget import J
    review = []
    for job in sources:
        positions, _ = _source(job['source'])
        relative = positions - positions[:, 0:1]
        motion = {name: float(np.linalg.norm(relative[:, J[name]] - relative[0, J[name]], axis=1).max())
                  for name in ['LeftHand', 'RightHand', 'Head']}
        flags = []
        if max(motion.values()) < 0.05:
            flags.append('small_source_motion_requires_visual_review')
        if job['asset'] == 'read_list' and max(motion['LeftHand'], motion['RightHand']) > 0.15:
            flags.append('large_hand_motion_may_violate_hands_on_thighs_intent')
        review.append({'asset': job['asset'], 'joint_motion_m': motion, 'review_flags': flags,
                       'semantic_acceptance': 'not_proven_by_numeric_screen'})
    save(folder / 'source-review.json', review)
    reports = render(manifest, folder, candidate)
    models = folder / 'models'
    command = [sys.executable, '-B', str(ROOT / 'tools/performance_batch.py'), 'import', '--manifest', str(Path(manifest_path).resolve()),
               '--reports', str(reports), '--output', str(models)]
    result = execute(command, folder / 'import-command.log')
    if result['exit_code']:
        raise ValueError(f'Import failed: {result["log"]}')
    final = render(manifest, folder, models, final=True)
    verification = []
    for path in sorted(final.glob('*/poses--*.json')):
        report = load(path)
        if not report['ok'] or report['errors'] or report['explicitDonor'] or report['resolvedChannels'] != 22:
            raise ValueError(f'Final own clip sampling failed: {path}')
        contact = {}
        for bone in ['leftToes', 'rightToes']:
            positions = np.asarray([frame['positions'][bone]['world'] for frame in report['frames']])
            contact[bone] = {'height_cm': float(np.abs(positions[:, 1] - report['bindPositions'][bone]['world'][1]).max() * 100),
                             'drift_cm': float(np.linalg.norm(positions[:, [0, 2]] - positions[0, [0, 2]], axis=1).max() * 100)}
            if max(contact[bone].values()) > 5:
                raise ValueError(f'Final seated lower-body contact exceeds 5cm: {path}/{bone}')
        verification.append({'actor': path.parent.name, 'clip': report['clip'], 'contact': contact, 'report_sha256': digest(path)})
    save(folder / 'final-runtime-verification.json', verification)
    imported = load(models / 'import.json')
    script_command = [sys.executable, '-B', str(ROOT / 'tools/performance_batch.py'), 'plan', '--manifest', str(Path(manifest_path).resolve()),
                      '--output', str(folder / 'timeline.json'), '--script', str(ROOT / 'examples/scripts/soyo_cafe.js')]
    if execute(script_command, folder / 'plan-command.log')['exit_code']:
        raise ValueError('Rehearsal compilation failed')
    for actor in manifest['actors']:
        config = {'id': actor['model_id'], 'model': f'models/{actor["model_id"]}.glb', 'scale': actor['scale'],
                  'yaw_offset': actor['yaw'], 'ground_offset_y': 0}
        save(models / f'{actor["model_id"]}.json', config)
    save(folder / 'pipeline.json', {'status': 'candidate', 'metrics': plan['metrics'], 'elapsed_seconds': time.perf_counter() - started,
                                  'generation': {key: generation[key] for key in ['generated', 'cached', 'model_loads', 'elapsed_seconds']},
                                  'donor_status': receipt['status'], 'donor_errors': audit['errors'], 'donor_warnings': audit['warnings'],
                                  'donor_scope': 'diagnostic retarget intermediate only; lower body is not used for seated gestures',
                                  'actor_clips': {actor['actor']: actor['clips'] for actor in imported['actors']},
                                  'source_review': review, 'final_sampling': str(final), 'published': False,
                                  'pending': ['visual acceptance', 'chair support', 'hand-paper synchronization', 'facial backend']})
    print(json.dumps({'status': 'candidate', 'elapsed_seconds': time.perf_counter() - started,
                      'generation_jobs': len(sources), 'actors': len(imported['actors']), 'published': False}), flush=True)
    return 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--manifest', required=True)
    parser.add_argument('--output', required=True)
    parser.add_argument('--kimodo-root', default='D:/kimodo')
    parser.add_argument('--cache', help='Share generated source cache across isolated candidate revisions')
    args = parser.parse_args()
    try:
        return run(args.manifest, args.output, args.kimodo_root, args.cache)
    except (ValueError, OSError, KeyError) as error:
        print(f'[failed] {error}', file=sys.stderr, flush=True)
        return 2


if __name__ == '__main__':
    sys.exit(main())
