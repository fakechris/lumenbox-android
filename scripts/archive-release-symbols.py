#!/usr/bin/env python3
"""Retain release symbols beside private build outputs, never in a public CI artifact."""
import hashlib
import json
import os
from pathlib import Path
import sys
import zipfile

os.umask(0o077)
root = Path(__file__).resolve().parents[1]
outputs = root / "app/build/outputs"
variant = sys.argv[1]
channel = {"release": "standard", "gmsRelease": "gms"}[variant]
metadata = json.loads((outputs / f"apk/{variant}/output-metadata.json").read_text())
apk, = metadata["elements"]
bundle, = (outputs / f"bundle/{variant}").glob("*.aab")
digest = hashlib.sha256(bundle.read_bytes()).hexdigest()
archive = Path(os.environ["LUMENBOX_SYMBOLS_DIR"]).resolve()
if archive.is_relative_to(root):
    sys.exit("Choose a private directory outside the checkout")
folder = archive / channel / f'{apk["versionName"]}-{apk["versionCode"]}' / digest
mapping = (outputs / f"mapping/{variant}/mapping.txt").read_bytes()
with zipfile.ZipFile(bundle) as source:
    if not mapping or source.read("BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map") != mapping:
        sys.exit("Missing or mismatched R8 mapping")
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "mapping.txt").write_bytes(mapping)
    symbols = [name for name in source.namelist()
               if name.startswith("BUNDLE-METADATA/com.android.tools.build.debugsymbols/") and not name.endswith("/")]
    for name in symbols:
        target = folder / Path(name).parent.name
        target.mkdir(exist_ok=True)
        (target / Path(name).name).write_bytes(source.read(name))
    print(f"{channel} {digest}: R8 mapping and {len(symbols)} native symbol files")
