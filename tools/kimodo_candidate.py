import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys


def fingerprint(path):
    path = Path(path).resolve(strict=True)
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return {"path": str(path), "sha256": digest.hexdigest()}


def parse_specs(values):
    result = []
    names = set()
    for value in values:
        name, separator, source = value.partition("=")
        if not separator or not name.strip() or name != name.strip():
            raise ValueError("Expected --clip name=source.npz[@travel]")
        if name in names:
            raise ValueError(f"Duplicate clip: {name}")
        names.add(name)
        source, marker, travel = source.rpartition("@") if "@" in source else (source, "", "1")
        factor = float(travel)
        if not 0 <= factor < float("inf"):
            raise ValueError(f"Invalid travel scale: {travel}")
        result.append({"name": name, "source": fingerprint(source), "travel": factor})
    return result


def run_candidate(base, values, directory, strict_contacts=False):
    from kimodo_retarget import read_glb

    base = fingerprint(base)
    specs = parse_specs(values)
    gltf, _ = read_glb(base["path"])
    names = {a.get("name") for a in gltf.get("animations", [])}
    overlap = names.intersection(s["name"] for s in specs)
    if overlap:
        raise ValueError(f"Baseline already contains clips {sorted(overlap)}; use a clean baseline")
    directory = Path(directory).resolve()
    if not directory.parent.is_dir():
        raise ValueError(f"Candidate parent directory does not exist: {directory.parent}")
    directory.mkdir()
    tools = Path(__file__).resolve().parent
    output = directory / "candidate.glb"
    manifest = {
        "status": "running", "baseline": base, "clips": specs,
        "tools": [fingerprint(tools / name) for name in ("kimodo_candidate.py", "kimodo_retarget.py", "kimodo_audit.py")],
        "python": sys.version, "published": False,
    }
    manifest_path = directory / "manifest.json"

    def save():
        manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False, allow_nan=False) + "\n", encoding="utf-8")

    save()
    try:
        command = [sys.executable, "-B", str(tools / "kimodo_retarget.py"), "--glb", base["path"], "--out", str(output)]
        for spec in specs:
            command += ["--clip", f"{spec['name']}={spec['source']['path']}@{spec['travel']}"]
        with (directory / "bake.log").open("wb") as log:
            baked = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=False)
        manifest["bake_exit_code"] = baked.returncode
        if baked.returncode or not output.is_file():
            manifest["status"] = "bake_failed"
            return 1
        manifest["output"] = fingerprint(output)
        command = [sys.executable, "-B", str(tools / "kimodo_audit.py"), "--glb", str(output)]
        for spec in specs:
            command += ["--clip", f"{spec['name']}={spec['source']['path']}"]
        if strict_contacts:
            command.append("--strict-contacts")
        with (directory / "audit.json").open("wb") as log, (directory / "audit.stderr.log").open("wb") as err:
            audited = subprocess.run(command, stdout=log, stderr=err, check=False)
        manifest["audit_exit_code"] = audited.returncode
        report = json.loads((directory / "audit.json").read_text(encoding="utf-8"))
        manifest['audit_report'] = fingerprint(directory / 'audit.json')
        manifest["error_count"] = len(report["errors"])
        manifest["warning_count"] = len(report["warnings"])
        unchanged = fingerprint(base["path"]) == base and all(fingerprint(s["source"]["path"]) == s["source"] for s in specs)
        if not unchanged:
            raise ValueError("An input changed during baking; candidate is not reproducible")
        manifest["status"] = "rejected" if audited.returncode or report["errors"] else "warning" if report["warnings"] else "passed"
        return 1 if manifest["status"] == "rejected" else 0
    except Exception as exc:
        manifest["status"] = "failed"
        manifest["failure"] = str(exc)
        raise
    finally:
        save()
        print(f"[{manifest['status']}] {manifest_path}")
        print("Candidate only; published library was not changed.")


def run_calibrated_candidate(base, values, directory, source_profile, actor_profile, required_clips):
    from kimodo_audit import audit_calibrated
    from kimodo_retarget import append_channels, read_glb, write_glb
    from kimodo_rig import load, motion, solve, validate_profiles

    baseline, specs = fingerprint(base), parse_specs(values)
    profiles = {'source': fingerprint(source_profile), 'actor': fingerprint(actor_profile)}
    source, actor = load(source_profile), load(actor_profile)
    gltf, binary = read_glb(base)
    validate_profiles(source, actor, gltf)
    if actor['model']['sha256'] != baseline['sha256']:
        raise ValueError('Actor profile was not created from this baseline')
    if fingerprint(actor['config']['path']) != actor['config']:
        raise ValueError('Actor placement configuration changed; revalidate the profile')
    existing = [a.get('name', '') for a in gltf.get('animations', [])]
    all_names = existing + [s['name'] for s in specs]
    if len(set(n.casefold() for n in all_names)) != len(all_names):
        raise ValueError('Duplicate case-insensitive clip name')
    missing = set(required_clips) - set(all_names)
    if missing or not required_clips:
        raise ValueError(f'Explicit required clip set is empty or missing: {sorted(missing)}')
    directory = Path(directory).resolve()
    run = Path(__file__).resolve().parent.parent / 'run'
    if directory == run or run in directory.parents:
        raise ValueError('Candidates cannot be written inside the game directory')
    if not directory.parent.is_dir():
        raise ValueError('Candidate parent directory does not exist')
    directory.mkdir()
    tools = Path(__file__).resolve().parent
    manifest = {'schema_version': 1, 'status': 'running', 'published': False, 'certified': False,
                'baseline': baseline, 'profiles': profiles, 'clips': specs, 'required_clips': required_clips,
                'tools': [fingerprint(tools / name) for name in ('kimodo_candidate.py', 'kimodo_rig.py', 'kimodo_retarget.py', 'kimodo_audit.py')],
                'python': sys.version, 'playback': 'own_only', 'game_acceptance': 'not_tested',
                'contact_acceptance': 'not_certified'}
    try:
        for spec in specs:
            joints, rotations = motion(spec['source']['path'], source)
            channels = solve(gltf, source, actor, joints, rotations, spec['travel'])
            append_channels(gltf, binary, spec['name'], channels)
        write_glb(directory / 'candidate.glb', gltf, binary)
        manifest['output'] = fingerprint(directory / 'candidate.glb')
        report = audit_calibrated(directory / 'candidate.glb', {s['name']: s['source']['path'] for s in specs}, source, actor,
                                  travels={s['name']: s['travel'] for s in specs})
        (directory / 'audit.json').write_text(json.dumps(report, ensure_ascii=False, allow_nan=False, indent=2) + '\n', encoding='utf-8')
        manifest['audit_report'] = fingerprint(directory / 'audit.json')
        manifest['error_count'], manifest['warning_count'] = len(report['errors']), len(report['warnings'])
        for item in [baseline, *profiles.values(), *(s['source'] for s in specs), *manifest['tools']]:
            if fingerprint(item['path']) != item:
                raise ValueError('An input or tool changed during conversion')
        manifest['status'] = 'rejected' if report['errors'] else 'warning' if report['warnings'] else 'numeric_candidate'
        return int(bool(report['errors']))
    except Exception as exc:
        manifest['status'], manifest['failure'] = 'failed', str(exc)
        raise
    finally:
        (directory / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, allow_nan=False, indent=2) + '\n', encoding='utf-8')
        print(f'[{manifest["status"]}] {directory / "manifest.json"}')


def main():
    parser = argparse.ArgumentParser(description="Bake only selected saved NPZ clips to an isolated candidate and audit it; never publish or generate motion.")
    parser.add_argument("--base", required=True)
    parser.add_argument("--clip", action="append", required=True, help="name=source.npz[@travel]")
    parser.add_argument("--candidate-dir", required=True, help="A new directory under an existing parent; existing directories are refused")
    parser.add_argument("--strict-contacts", action="store_true")
    parser.add_argument("--source-profile")
    parser.add_argument("--actor-profile")
    parser.add_argument("--require-clip", action="append")
    args = parser.parse_args()
    if any((args.source_profile, args.actor_profile, args.require_clip)):
        if not all((args.source_profile, args.actor_profile, args.require_clip)):
            parser.error("Calibrated conversion requires --source-profile, --actor-profile and --require-clip")
        if args.strict_contacts:
            parser.error("Calibrated path does not certify contacts; --strict-contacts is not supported")
    try:
        if args.source_profile:
            return run_calibrated_candidate(args.base, args.clip, args.candidate_dir,
                                            args.source_profile, args.actor_profile, args.require_clip)
        return run_candidate(args.base, args.clip, args.candidate_dir, args.strict_contacts)
    except (ValueError, OSError, KeyError) as exc:
        print(str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
