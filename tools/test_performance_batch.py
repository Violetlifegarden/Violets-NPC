import copy
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np

from performance_batch import ROOT, blend_quaternions, candidate_path, compile_plan, key_for, load, pages, report_identity


class PerformancePlanTests(unittest.TestCase):
    def setUp(self):
        self.manifest = load(Path(__file__).resolve().parents[1] / 'examples/performances/soyo_cafe.json')

    def test_source_and_deduplicated_batch(self):
        plan = compile_plan(self.manifest)
        self.assertEqual(plan['metrics'], {'source_texts': 20, 'body_uses': 7, 'unique_assets': 7,
                                         'existing_assets': 2, 'generation_jobs': 5, 'expression_cues_deferred': 11})
        self.assertEqual([row['line'] for beat in plan['beats'] for row in beat['rows']],
                         [10, 12, 13, 15, 16, 17, 19, 21, 23, 24, 25, 26, 27, 29, 31, 33, 36, 39, 40, 42])
        self.assertEqual(plan['beats'][-1]['rows'][0]['channel'], 'choice')
        for a, b in zip(plan['beats'], plan['beats'][1:]):
            self.assertEqual(a['exit'], b['entry'])

    def test_reject_unknown_line_and_overlap(self):
        for change in ['line', 'overlap', 'transition', 'duplicate']:
            value = copy.deepcopy(self.manifest)
            if change == 'line':
                value['body_cues'][0]['line'] = 46
            elif change == 'overlap':
                value['body_cues'].append(dict(value['body_cues'][0]))
            elif change == 'transition':
                value['beats'][1]['entry'] = ['standing', 'standing']
            else:
                value['assets'].append(dict(value['assets'][0]))
            with self.subTest(change=change), self.assertRaises(ValueError):
                compile_plan(value)

    def test_utf16_pages_do_not_split_surrogates(self):
        text = '字' * 53 + chr(0x1F600) + '字' * 55
        chunks = pages(text)
        self.assertEqual(''.join(chunks), text)
        self.assertTrue(all(len(chunk.encode('utf-16-le')) // 2 <= 54 for chunk in chunks))

    def test_blend_endpoints_and_shortest_path(self):
        base = np.asarray([[0, 0, 0, 1]] * 3, dtype=float)
        motion = np.asarray([[0, 0, -1, -1]] * 3, dtype=float) / np.sqrt(2)
        result = blend_quaternions(base, motion, np.asarray([0, 1, 0]))
        np.testing.assert_array_equal(result[[0, 2]], base[[0, 2]])
        np.testing.assert_allclose(np.linalg.norm(result, axis=1), 1)
        self.assertGreater(result[1, 3], 0)

    def test_candidate_tools_refuse_game_output(self):
        with self.assertRaisesRegex(ValueError, 'game run directory'):
            candidate_path(ROOT / 'run/models/new.glb')
        self.assertEqual(candidate_path(ROOT / 'build/candidate'), (ROOT / 'build/candidate').resolve())

    def test_pose_cache_keeps_both_actors_with_same_clip_name(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for actor in ['soyo', 'anon']:
                (root / actor).mkdir()
                (root / actor / 'poses--cafe_explain.json').write_text(actor, encoding='utf-8')
            first = report_identity(root)
            self.assertEqual(set(first), {'soyo/poses--cafe_explain.json', 'anon/poses--cafe_explain.json'})
            (root / 'soyo/poses--cafe_explain.json').write_text('changed', encoding='utf-8')
            self.assertNotEqual(first, report_identity(root))

    def test_cache_identity_changes_for_inputs(self):
        self.assertEqual(key_for({'seed': 1, 'prompt': 'a'}), key_for({'prompt': 'a', 'seed': 1}))
        self.assertNotEqual(key_for({'seed': 1}), key_for({'seed': 2}))


if __name__ == '__main__':
    unittest.main()
