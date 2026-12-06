import copy
import io
import json
from pathlib import Path
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

from kimodo_generate_batch import generate
from performance_batch import digest, key_for, load, save


class GenerationCacheTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.manifest = load(Path(__file__).resolve().parents[1] / 'examples/performances/soyo_cafe.json')
        self.manifest['assets'] = [asset for asset in self.manifest['assets'] if asset['backend'] == 'kimodo']
        self.kimodo = self.root / 'kimodo'
        self.checkpoint = self.kimodo / 'dl/Kimodo-SOMA-RP-v1.2'
        self.encoder = self.kimodo / 'text_encoders/LLM2Vec-Llama3-8B-Instruct-full'
        for folder in [self.checkpoint, self.encoder, self.kimodo / 'kimodo']:
            folder.mkdir(parents=True, exist_ok=True)
        for path in [self.checkpoint / 'model.safetensors', self.checkpoint / 'config.yaml',
                     self.encoder / 'model.safetensors', self.kimodo / 'kimodo/gen_samples.py']:
            path.write_bytes(b'test')
        self.output = self.root / 'cache'
        self.output.mkdir()
        identity = {'model': self.manifest['generation']['model'], 'steps': self.manifest['generation']['diffusion_steps'],
                    'post_processing': False, 'constraints': 'seated start/end from reference final frame',
                    'reference_sha256': digest(self.manifest['generation']['seated_reference']),
                    'generator_sha256': digest(Path(__file__).with_name('kimodo_generate_batch.py')),
                    'local_loader_sha256': digest(self.kimodo / 'kimodo/gen_samples.py'),
                    'model_config_sha256': digest(self.checkpoint / 'config.yaml'),
                    'weight_identity': {str(path): {'bytes': path.stat().st_size, 'mtime_ns': path.stat().st_mtime_ns}
                                        for path in [self.checkpoint / 'model.safetensors', self.encoder / 'model.safetensors']}}
        for asset in self.manifest['assets']:
            request = {**identity, 'prompt': asset['prompt'], 'seconds': asset['duration_seconds'], 'seed': asset['seed']}
            folder = self.output / key_for(request)
            folder.mkdir()
            (folder / 'motion.npz').write_bytes(b'cached-motion-fixture')
            save(folder / 'request.json', {'request': request, 'output_sha256': digest(folder / 'motion.npz'),
                                         'duration_seconds': asset['duration_seconds']})
        self.manifest_path = self.root / 'manifest.json'
        save(self.manifest_path, self.manifest)

    def test_all_cached_does_not_import_model_or_encoder(self):
        with patch('kimodo_generate_batch.compile_plan'), redirect_stdout(io.StringIO()):
            self.assertEqual(generate(self.manifest_path, self.output, self.kimodo), 0)
        report = load(self.output / 'batch.json')
        self.assertEqual((report['generated'], report['cached'], report['model_loads']), (0, 5, 0))

    def test_modified_cached_motion_is_refused(self):
        next(self.output.glob('*/motion.npz')).write_bytes(b'modified')
        with patch('kimodo_generate_batch.compile_plan'), self.assertRaisesRegex(ValueError, 'Cache identity mismatch'):
            generate(self.manifest_path, self.output, self.kimodo)

    def test_missing_offline_weights_rejected_before_generation(self):
        (self.checkpoint / 'model.safetensors').unlink()
        with patch('kimodo_generate_batch.compile_plan'), self.assertRaisesRegex(ValueError, 'Missing offline input'):
            generate(self.manifest_path, self.output, self.kimodo)


if __name__ == '__main__':
    unittest.main()
