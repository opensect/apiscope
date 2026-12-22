#!/usr/bin/env python3
"""Build an offline wheelhouse for the embedded AI service.

Run this on a machine WITH network access (or an internal pip index),
copy the resulting directory to the restricted machine, and point
APIScope at it:

    apiscope.ai-service.embedded.wheelhouse-dir=/path/to/wheelhouse
    apiscope.ai-service.embedded.offline=true

First embedded start then installs the pinned dependencies from the
wheelhouse only (pip --no-index --find-links) and never touches the
network, so a corporate firewall/proxy cannot block it.

Wheels are platform-specific only for sqlite-vec (native code); every
other pinned dependency is pure Python. Build on the same OS/CPU and
Python minor version as the target, or pass --platform/--python-version
to fetch wheels for another target.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

HERE = Path(__file__).resolve().parent
REQUIREMENTS = HERE.parent / "requirements-embedded.txt"


def redact_url(url: str) -> str:
    """Index URL safe to print: credentials and query stripped."""
    try:
        parts = urlsplit(url)
    except ValueError:
        return "<redacted>"
    if not parts.scheme or not parts.hostname:
        return "<redacted>"
    host = parts.hostname
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    netloc = host + (f":{parts.port}" if parts.port else "")
    if parts.username or parts.password:
        netloc = "***@" + netloc
    return urlunsplit((parts.scheme, netloc, parts.path, "", ""))


def redacted_command(command: list[str]) -> str:
    """The pip command for display, index-url credentials hidden."""
    shown = []
    redact_next = False
    for part in command:
        if redact_next:
            shown.append(redact_url(part))
            redact_next = False
        elif part == "--index-url":
            shown.append(part)
            redact_next = True
        elif part.startswith("--index-url="):
            shown.append("--index-url="
                         + redact_url(part.split("=", 1)[1]))
        else:
            shown.append(part)
    return " ".join(shown)


def clean_stale_wheels(output: Path) -> int:
    """Remove wheels from a previous build so stale versions can
    never be shipped alongside (or instead of) the pinned set."""
    removed = 0
    for wheel in output.glob("*.whl"):
        wheel.unlink()
        removed += 1
    return removed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "output",
        nargs="?",
        default="wheelhouse",
        help="directory to write wheels into (default: ./wheelhouse)",
    )
    parser.add_argument(
        "--platform",
        help="target platform tag, e.g. win_amd64, macosx_11_0_arm64, "
        "manylinux2014_x86_64 (default: this machine)",
    )
    parser.add_argument(
        "--python-version",
        help="target Python version, e.g. 3.12 (default: this Python)",
    )
    parser.add_argument(
        "--index-url",
        help="pip index URL to download from (default: pip configuration)",
    )
    args = parser.parse_args()

    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    stale = clean_stale_wheels(output)
    if stale:
        print(f"Removed {stale} stale wheel(s) from {output}")
    command = [
        sys.executable, "-m", "pip", "download",
        "--disable-pip-version-check", "--no-input",
        "--only-binary=:all:",
        "-r", str(REQUIREMENTS),
        "-d", str(output),
    ]
    if args.index_url:
        command += ["--index-url", args.index_url]
    if args.platform:
        command += ["--platform", args.platform,
                    "--implementation", "cp", "--abi", "none"]
    if args.python_version:
        command += ["--python-version", args.python_version]
    print("Running:", redacted_command(command))
    result = subprocess.run(command, check=False)
    if result.returncode != 0:
        print("pip download failed; see output above.", file=sys.stderr)
        return result.returncode

    wheels = sorted(output.glob("*.whl"))
    total = sum(wheel.stat().st_size for wheel in wheels)
    print(f"\nWheelhouse ready: {output.resolve()}")
    for wheel in wheels:
        print(f"  {wheel.name}  ({wheel.stat().st_size:,} bytes)")
    print(f"  total {total:,} bytes in {len(wheels)} wheels")
    print("\nCopy this directory to the target machine and set:")
    print(f"  apiscope.ai-service.embedded.wheelhouse-dir={output.resolve()}")
    print("  apiscope.ai-service.embedded.offline=true")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
