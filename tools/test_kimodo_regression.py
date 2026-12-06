import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


TOOLS = Path(__file__).resolve().parent
FIXTURES = TOOLS / "fixtures"


class HistoricalRegressionTests(unittest.TestCase):
    def audit(self, filename):
        result = subprocess.run([
            sys.executable, "-B", str(TOOLS / "kimodo_audit.py"),
            "--glb", str(FIXTURES / filename),
            "--clip", f"cross={FIXTURES / 'cross-source.npz'}",
        ], capture_output=True, text=True, encoding="utf-8")
        self.assertTrue(result.stdout.strip(), result.stderr)
        return result, json.loads(result.stdout)

    def test_truncated_glb_returns_machine_readable_error(self):
        sys.path.insert(0, str(TOOLS))
        from kimodo_audit import audit
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'broken.glb'
            path.write_bytes(b'glTF')
            report = audit(path, {'cross': FIXTURES / 'cross-source.npz'})
            self.assertTrue(report['errors'])
            json.dumps(report, allow_nan=False)

    def test_corrected_motion_has_no_hard_errors(self):
        result, report = self.audit("cross-corrected.glb")
        self.assertEqual(result.returncode, 0, report)
        self.assertEqual(report["errors"], [])

    def test_world_rotation_in_parent_frame_is_rejected(self):
        result, report = self.audit("cross-parentframe-bug.glb")
        self.assertNotEqual(result.returncode, 0, report)
        self.assertTrue(report["errors"], report)
        self.assertIn("direction", json.dumps(report["errors"]).lower())

    def test_runtime_report_contact_bridge(self):
        sys.path.insert(0, str(TOOLS))
        from kimodo_audit import audit_runtime
        import numpy as np
        with np.load(FIXTURES / 'cross-source.npz') as data:
            count = len(data['posed_joints'])
        frames = [{'sampledTimeSeconds': f / 30, 'positions': {side: {'world': [0, 0.3 if f == 9 else 0, 0]} for side in ('leftToes', 'rightToes')}} for f in range(count)]
        payload = {'clip': 'cross', 'errors': [], 'warnings': [], 'frames': frames,
                   'bindPositions': {side: {'world': [0, 0, 0]} for side in ('leftToes', 'rightToes')}}
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'runtime.json'
            path.write_text(json.dumps(payload), encoding='utf-8')
            report = audit_runtime(path, {'cross': FIXTURES / 'cross-source.npz'})
            self.assertFalse(report['errors'], report)
            self.assertTrue(any(w['code'] == 'contact_deviation' and w['frame'] == 9 for w in report['warnings']), report)
            payload['frames'][-1]['sampledTimeSeconds'] += 1
            path.write_text(json.dumps(payload), encoding='utf-8')
            self.assertTrue(audit_runtime(path, {'cross': FIXTURES / 'cross-source.npz'})['errors'])

    def test_candidate_uses_saved_npz_without_changing_baseline(self):
        sys.path.insert(0, str(TOOLS))
        from kimodo_candidate import fingerprint
        from kimodo_retarget import read_glb, write_glb

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            base = root / "base.glb"
            gltf, binary = read_glb(FIXTURES / "cross-corrected.glb")
            gltf["animations"] = []
            write_glb(base, gltf, binary)
            before = fingerprint(base)
            candidate = root / "cross-take"
            result = subprocess.run([
                sys.executable, "-B", str(TOOLS / "kimodo_candidate.py"),
                "--base", str(base), "--clip", f"cross={FIXTURES / 'cross-source.npz'}",
                "--candidate-dir", str(candidate),
            ], capture_output=True, text=True, encoding="utf-8")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            report = json.loads((candidate / "manifest.json").read_text(encoding="utf-8"))
            self.assertIn(report["status"], ("passed", "warning"))
            self.assertFalse(report["published"])
            self.assertEqual(fingerprint(base), before)
            g, _ = read_glb(candidate / "candidate.glb")
            self.assertEqual([a["name"] for a in g["animations"]], ["cross"])


if __name__ == "__main__":
    unittest.main()
