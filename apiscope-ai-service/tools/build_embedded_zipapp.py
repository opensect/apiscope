#!/usr/bin/env python3
"""Build the deterministic embedded AI-service zipapp for the starter JAR.

The zipapp contains only APIScope's Python source plus the pinned
requirements manifest. Native dependencies (sqlite-vec) make vendoring
every wheel impractical, so Java pip-installs the pinned set once into
a cached venv on first embedded start and reuses it afterwards.

Usage:
  build_embedded_zipapp.py           # write starter resource
  build_embedded_zipapp.py --check   # fail if starter resource is stale
"""

from __future__ import annotations

import argparse
import hashlib
import io
import sys
import tomllib
import zipfile
from pathlib import Path

SERVICE_ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = SERVICE_ROOT.parent
OUTPUT = (REPO_ROOT / "apiscope-spring-boot-starter" / "src" / "main"
          / "resources" / "apiscope" / "embedded"
          / "apiscope-ai-service.pyz")
FIXED_DATE = (1980, 1, 1, 0, 0, 0)


def dependency_names() -> set[str]:
    data = tomllib.loads((SERVICE_ROOT / "pyproject.toml").read_text())
    names = set()
    for requirement in data["project"]["dependencies"]:
        name = requirement.split("[")[0]
        for separator in ("<", ">", "=", "!", "~", ";", " "):
            name = name.split(separator)[0]
        names.add(name.strip().lower().replace("_", "-"))
    return names


def pinned_names(requirements: str) -> set[str]:
    names = set()
    for line in requirements.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if "==" not in line:
            raise SystemExit(
                f"requirements-embedded.txt must pin exact versions: {line}")
        names.add(line.split("==")[0].strip().lower().replace("_", "-"))
    return names


def bundle_files() -> dict[str, bytes]:
    requirements = (SERVICE_ROOT / "requirements-embedded.txt").read_text()
    missing = dependency_names() - pinned_names(requirements)
    if missing:
        raise SystemExit(
            "requirements-embedded.txt is missing pinned dependencies: "
            + ", ".join(sorted(missing)))
    files: dict[str, bytes] = {
        "__main__.py": b"from apiscope_ai.__main__ import main\n\nmain()\n",
        "pyproject.toml": (SERVICE_ROOT / "pyproject.toml").read_bytes(),
        "requirements-embedded.txt": requirements.encode(),
    }
    package = SERVICE_ROOT / "apiscope_ai"
    for path in sorted(package.rglob("*.py")):
        if "__pycache__" in path.parts:
            continue
        files[path.relative_to(SERVICE_ROOT).as_posix()] = path.read_bytes()
    return files


def build_bytes() -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED,
                         compresslevel=9) as archive:
        for name, content in sorted(bundle_files().items()):
            info = zipfile.ZipInfo(name, FIXED_DATE)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, content)
    return buffer.getvalue()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true",
                        help="fail if the committed bundle is stale")
    args = parser.parse_args()
    bundle = build_bytes()
    digest = hashlib.sha256(bundle).hexdigest()
    if args.check:
        if not OUTPUT.exists() or OUTPUT.read_bytes() != bundle:
            print(f"Embedded AI bundle is stale: {OUTPUT}\n"
                  "Run: python3 apiscope-ai-service/tools/"
                  "build_embedded_zipapp.py", file=sys.stderr)
            return 1
        print(f"Embedded AI bundle up to date ({len(bundle)} bytes, "
              f"sha256 {digest})")
        return 0
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_bytes(bundle)
    print(f"Wrote {OUTPUT} ({len(bundle)} bytes, sha256 {digest})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
