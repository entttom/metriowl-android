#!/usr/bin/env python3
"""Offline privacy and contract checks. Optional arguments never enter the shipped app."""
from pathlib import Path
import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--mobile", type=Path, help="directory containing the server's mobile contracts")
parser.add_argument("--openapi", type=Path, help="downloaded OpenAPI description")
args = parser.parse_args()
ns = "{http://schemas.android.com/apk/res/android}"
manifest = ET.parse(root / "app/src/main/AndroidManifest.xml").find("application")
for key, value in {"allowBackup": "false", "usesCleartextTraffic": "false",
                   "dataExtractionRules": "@xml/no_backup", "localeConfig": "@xml/locales"}.items():
    assert manifest.get(ns + key) == value, key
for source in root.glob("*/src/*/kotlin/**/*.kt"):
    if source.relative_to(root).parts[2] not in ("main", "vendor", "local"):
        continue
    text = source.read_text()
    assert not re.search(r"\b(?:print(?:ln)?|printStackTrace)\s*\(|\b(?:Log|Timber|Logger)\.\w+\(", text), source
    assert not re.search(r"(?:mo_app_[ar]t_|-----BEGIN .*PRIVATE KEY-----)", text), source
vendor = (root / "app/src/vendor/kotlin/com/metriowl/app/Vendor.kt").read_text()
assert re.findall(r"trackEvent\((.+?)\)", vendor) == ['"app_opened"']
assert "if (client.shareUsage.value)" in vendor
assert not re.search(r"\.site\b|Session\.current|\.trackError\(", vendor)
ops = [line.partition("#")[0].strip() for line in (root / "contract/operations.txt").read_text().splitlines()]
whitelist = [name for name in ops if name]
generated = (root / "core/src/main/kotlin/com/metriowl/core/Op.kt").read_text()
assert whitelist == re.findall(r'^    ([a-z0-9_]+)\("[A-Z]+", "/api/', generated, re.M)
if args.mobile:
    for dest in ("contract/operations.txt", "core/src/test/resources/push-vectors.json"):
        assert (root / dest).read_bytes() == (args.mobile / Path(dest).name).read_bytes(), dest
if args.openapi:
    subprocess.run([sys.executable, root / "contract/generate.py", args.openapi, "--check"], check=True)
print(f"Privacy checks and {len(whitelist)} mobile API operations OK")
