#!/usr/bin/env python3
"""Writes ALTOMEDIA/update.json so the admin panel can detect the newest release.

Run it after copying the built APK into ALTOMEDIA/, then commit both files. The panel fetches this
manifest, fills versionCode / version / URL / SHA-256 by itself, and one click publishes the update.
"""
import hashlib
import json
import re
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "app" / "build.gradle.kts"
BASE_URL = "https://kdsmedia.github.io/ADON/ALTOMEDIA"


def main() -> int:
    gradle = GRADLE.read_text()
    code = int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1))
    name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle).group(1)
    apk = ROOT / "ALTOMEDIA" / f"ADON-{name}-release.apk"
    if not apk.is_file():
        print(f"APK tidak ditemukan: {apk}")
        return 1
    data = apk.read_bytes()
    manifest = {
        "versionCode": code,
        "versionName": name,
        "url": f"{BASE_URL}/{apk.name}",
        "sha256": hashlib.sha256(data).hexdigest(),
        "size": len(data),
        "publishedAt": int(time.time() * 1000),
    }
    out = ROOT / "ALTOMEDIA" / "update.json"
    out.write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps(manifest, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
