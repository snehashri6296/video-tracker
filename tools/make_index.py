#!/usr/bin/env python3
"""Regenerates plugins/index.json from the .rse-plugin files next to it. Run after editing a plugin."""
import hashlib, json, pathlib, sys
d = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent.parent / "plugins")
plugins = []
for f in sorted(d.glob("*.rse-plugin")):
    raw = f.read_bytes(); p = json.loads(raw)
    plugins.append({"id": p["id"], "name": p["name"], "version": p["version"], "file": f.name,
                    "hosts": p["hosts"], "sites": p.get("baseUrl", ""), "engine": p.get("engine", "html"),
                    "description": p.get("description", ""), "sha256": hashlib.sha256(raw).hexdigest()})
idx = {"schema": 1, "name": "Video Tracker plugins", "plugins": plugins}
(d / "index.json").write_text(json.dumps(idx, indent=2, ensure_ascii=False) + "\n")
print(f"{len(plugins)} plugins -> {d/'index.json'}")
