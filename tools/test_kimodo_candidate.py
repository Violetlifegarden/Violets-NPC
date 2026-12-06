import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import kimodo_candidate as candidate


class CandidateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.base = self.root / "base.glb"
        self.base.write_bytes(b"baseline")
        self.source = self.root / "cross.npz"
        self.source.write_bytes(b"source")
        self.output = self.root / "take"
        self.spec = f"cross={self.source}@0.4"

    def run_case(self, errors=None, warnings=None, exit_code=0):
        def run(command, **kwargs):
            if "--out" in command:
                Path(command[command.index("--out") + 1]).write_bytes(b"candidate")
            else:
                kwargs["stdout"].write(json.dumps({"errors": errors or [], "warnings": warnings or []}).encode())
            return type("Result", (), {"returncode": exit_code})()

        with patch("kimodo_retarget.read_glb", return_value=({"animations": []}, b"")), patch("subprocess.run", side_effect=run), contextlib.redirect_stdout(io.StringIO()):
            result = candidate.run_candidate(self.base, [self.spec], self.output)
        return result, json.loads((self.output / "manifest.json").read_text(encoding="utf-8"))

    def test_candidate_does_not_publish(self):
        before = candidate.fingerprint(self.base)
        result, manifest = self.run_case()
        self.assertEqual(result, 0)
        self.assertEqual(manifest["status"], "passed")
        self.assertFalse(manifest["published"])
        self.assertEqual(candidate.fingerprint(self.base), before)
        self.assertEqual(manifest["clips"][0]["travel"], 0.4)
        self.assertEqual(candidate.fingerprint(self.output / "candidate.glb"), manifest["output"])

    def test_warning_is_not_a_pass(self):
        result, manifest = self.run_case(warnings=[{"message": "contact mismatch"}])
        self.assertEqual(result, 0)
        self.assertEqual(manifest["status"], "warning")

    def test_errors_reject_candidate(self):
        result, manifest = self.run_case(errors=[{"message": "direction mismatch"}])
        self.assertEqual(result, 1)
        self.assertEqual(manifest["status"], "rejected")

    def test_existing_directory_refused(self):
        self.output.mkdir()
        with patch("kimodo_retarget.read_glb", return_value=({"animations": []}, b"")), self.assertRaises(FileExistsError):
            candidate.run_candidate(self.base, [self.spec], self.output)
        self.assertEqual(list(self.output.iterdir()), [])

    def test_name_already_in_baseline_refused(self):
        with patch("kimodo_retarget.read_glb", return_value=({"animations": [{"name": "cross"}]}, b"")), self.assertRaises(ValueError):
            candidate.run_candidate(self.base, [self.spec], self.output)
        self.assertFalse(self.output.exists())

    def test_duplicate_and_invalid_travel_refused(self):
        for specs in ([self.spec, self.spec], [f"cross={self.source}@nan"], [f"cross={self.source}@-1"]):
            with self.subTest(specs=specs), self.assertRaises(ValueError):
                candidate.parse_specs(specs)


if __name__ == "__main__":
    unittest.main()
