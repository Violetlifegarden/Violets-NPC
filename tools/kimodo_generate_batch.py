import argparse
import gc
import json
import os
from pathlib import Path
import sys
import time

import numpy as np

from performance_batch import compile_plan, digest, key_for, load, resolve, save


def generate(manifest_path, output, kimodo_root):
    started = time.perf_counter()
    manifest = load(manifest_path)
    compile_plan(manifest)
    output = Path(output).resolve()
    output.mkdir(exist_ok=True)
    kimodo_root = Path(kimodo_root).resolve()
    library = kimodo_root / 'kimodo'
    checkpoint = kimodo_root / 'dl/Kimodo-SOMA-RP-v1.2'
    encoder_dir = kimodo_root / 'text_encoders/LLM2Vec-Llama3-8B-Instruct-full'
    for path in [checkpoint / 'model.safetensors', checkpoint / 'config.yaml', encoder_dir / 'model.safetensors', library / 'gen_samples.py']:
        if not path.is_file():
            raise ValueError(f'Missing offline input: {path}')
    identity = {'model': manifest['generation']['model'], 'steps': manifest['generation']['diffusion_steps'],
                'post_processing': False, 'constraints': 'seated start/end from reference final frame',
                'reference_sha256': digest(resolve(manifest['generation']['seated_reference'])),
                'generator_sha256': digest(__file__), 'local_loader_sha256': digest(library / 'gen_samples.py'),
                'model_config_sha256': digest(checkpoint / 'config.yaml'),
                'weight_identity': {str(path): {'bytes': path.stat().st_size, 'mtime_ns': path.stat().st_mtime_ns}
                                    for path in [checkpoint / 'model.safetensors', encoder_dir / 'model.safetensors']}}
    records, pending = [], []
    for asset in manifest['assets']:
        if asset['backend'] != 'kimodo':
            continue
        request = {**identity, 'prompt': asset['prompt'], 'seconds': asset['duration_seconds'], 'seed': asset['seed']}
        key = key_for(request)
        folder = output / key
        metadata, motion = folder / 'request.json', folder / 'motion.npz'
        record = {'asset': asset['id'], 'clip': asset['clip'], 'key': key, 'source': str(motion)}
        if metadata.exists():
            receipt = load(metadata)
            if receipt['request'] != request or not motion.is_file() or digest(motion) != receipt['output_sha256']:
                raise ValueError(f'Cache identity mismatch for {asset["id"]}')
            record.update(status='cached', duration_seconds=receipt['duration_seconds'])
        else:
            if folder.exists():
                raise ValueError(f'Incomplete prior generation for {asset["id"]}; inspect {folder}')
            pending.append((asset, request, folder, record))
        records.append(record)
    report = {'schema_version': 1, 'id': manifest['id'], 'offline': True, 'published': False,
              'model_loads': 0, 'generated': 0, 'cached': len(records) - len(pending), 'jobs': records}
    if not pending:
        report['elapsed_seconds'] = time.perf_counter() - started
        save(output / 'batch.json', report)
        print(json.dumps({k: v for k, v in report.items() if k != 'jobs'}), flush=True)
        return 0
    os.environ.update(KIMODO_PORT=str(kimodo_root), KIMODO_CHECKPOINT_DIR=str(checkpoint.parent),
                      KIMODO_ENCODER_DIR=str(encoder_dir), HF_HUB_OFFLINE='1', TRANSFORMERS_OFFLINE='1',
                      HF_HUB_DISABLE_TELEMETRY='1', PYTHONUTF8='1')
    sys.path.insert(0, str(library))
    import torch
    from gen_samples import LocalLLM2Vec, load_kimodo
    from kimodo.constraints import load_constraints_lst
    from kimodo.geometry import matrix_to_axis_angle
    from kimodo.exports.motion_io import save_kimodo_npz
    encoder = LocalLLM2Vec('cpu')
    model, resolved_name = load_kimodo(manifest['generation']['model'], encoder)
    report['model_loads'] = 1
    with np.load(resolve(manifest['generation']['seated_reference']), allow_pickle=False) as reference:
        local = torch.from_numpy(reference['local_rot_mats'][-1:].copy())
        rotation = matrix_to_axis_angle(local).cpu().numpy()[0].tolist()
        root = reference['root_positions'][-1].tolist()
    for asset, request, folder, record in pending:
        job_started = time.perf_counter()
        folder.mkdir()
        try:
            frames = int(asset['duration_seconds'] * model.fps)
            constraint_data = [{'type': 'fullbody', 'frame_indices': [0, frames - 1],
                                'local_joints_rot': [rotation, rotation], 'root_positions': [root, root]}]
            constraints = load_constraints_lst(constraint_data, model.skeleton, device=model.device)
            torch.manual_seed(asset['seed'])
            print(f'[generate] {asset["id"]}: {frames} frames seed={asset["seed"]}', flush=True)
            batch = model([asset['prompt']], [frames], num_denoising_steps=request['steps'], num_samples=1,
                          multi_prompt=False, constraint_lst=constraints, post_processing=False,
                          return_numpy=True, progress_bar=lambda iterator, **kwargs: iterator)
            motion = {key: value[0] for key, value in batch.items()}
            if motion['posed_joints'].shape != (frames, 77, 3) or motion['global_rot_mats'].shape != (frames, 77, 3, 3):
                raise ValueError('Unexpected generated motion shape')
            if not all(np.isfinite(motion[key]).all() for key in ['posed_joints', 'global_rot_mats']):
                raise ValueError('Non-finite generated motion')
            save_kimodo_npz(str(folder / 'motion.npz'), motion)
            elapsed = time.perf_counter() - job_started
            receipt = {'request': request, 'resolved_model': resolved_name, 'constraint_data': constraint_data,
                       'output_sha256': digest(folder / 'motion.npz'), 'duration_seconds': frames / model.fps,
                       'elapsed_seconds': elapsed, 'visual_acceptance': 'pending'}
            save(folder / 'request.json', receipt)
            record.update(status='generated', duration_seconds=frames / model.fps, elapsed_seconds=elapsed)
            report['generated'] += 1
            print(f'[generated] {asset["id"]}: {elapsed:.2f}s', flush=True)
        except Exception as error:
            record.update(status='failed', error=f'{type(error).__name__}: {error}')
            save(folder / 'failure.json', record)
            print(f'[failed] {asset["id"]}: {record["error"]}', flush=True)
        report['elapsed_seconds'] = time.perf_counter() - started
        save(output / 'batch.json', report)
    del model, encoder
    gc.collect()
    torch.cuda.empty_cache()
    print(json.dumps({k: v for k, v in report.items() if k != 'jobs'}), flush=True)
    return int(any(record['status'] == 'failed' for record in records))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--manifest', required=True)
    parser.add_argument('--output', required=True)
    parser.add_argument('--kimodo-root', default='D:/kimodo')
    args = parser.parse_args()
    try:
        return generate(args.manifest, args.output, args.kimodo_root)
    except Exception as error:
        print(f'[failed] {type(error).__name__}: {error}', file=sys.stderr, flush=True)
        return 2


if __name__ == '__main__':
    sys.exit(main())
