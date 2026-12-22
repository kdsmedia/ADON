#!/usr/bin/env python3
"""Release helper for the automatic OTA pipeline.

`bump` advances version.properties so every build the workflow publishes is newer than the last.
`manifest` writes ALTOMEDIA/update.json from that version plus the built APK and refreshes
SHA256SUMS.txt. Phones read the manifest on their own, so no panel action is needed.
"""
import hashlib
import json
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VERSION = ROOT / "version.properties"
ALTOMEDIA = ROOT / "ALTOMEDIA"
BASE_URL = "https://kdsmedia.github.io/ADON/ALTOMEDIA"
DEFAULT = (38, "1.9.0")


def read_version() -> tuple:
    code, name = DEFAULT
    if VERSION.is_file():
        for line in VERSION.read_text().splitlines():
            key, _, value = line.partition("=")
            if key.strip() == "versionCode" and value.strip().isdigit():
                code = int(value.strip())
            elif key.strip() == "versionName" and value.strip():
                name = value.strip()
    return code, name


def bump_name(name: str) -> str:
    parts = name.split(".")
    if parts and parts[-1].isdigit():
        parts[-1] = str(int(parts[-1]) + 1)
        return ".".join(parts)
    return f"{name}.1"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def bump() -> int:
    code, name = read_version()
    code += 1
    name = bump_name(name)
    VERSION.write_text(f"versionCode={code}\nversionName={name}\n")
    print(f"{name} ({code})")
    return 0


def manifest() -> int:
    code, name = read_version()
    apk = ALTOMEDIA / f"ADON-{name}-release.apk"
    if not apk.is_file():
        print(f"APK tidak ditemukan: {apk}")
        return 1
    update = {
        "versionCode": code,
        "versionName": name,
        "url": f"{BASE_URL}/{apk.name}",
        "sha256": sha256(apk),
        "size": apk.stat().st_size,
        "publishedAt": int(time.time() * 1000),
    }
    (ALTOMEDIA / "update.json").write_text(json.dumps(update, indent=2) + "\n")
    sums = [
        f"{sha256(item)}  {item.name}"
        for item in sorted(ALTOMEDIA.iterdir())
        if item.suffix in {".apk", ".aab"}
    ]
    (ALTOMEDIA / "SHA256SUMS.txt").write_text("\n".join(sums) + "\n")
    print(json.dumps(update, indent=2))
    return 0


def main() -> int:
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "bump":
        return bump()
    if command == "manifest":
        return manifest()
    print("pemakaian: tools/ota.py bump|manifest")
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
