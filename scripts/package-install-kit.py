#!/usr/bin/env python3
"""Build a self-contained local ReDebug kit without including local recordings."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]


def build():
    version = next(line.split("=", 1)[1].strip() for line in
                   (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    subprocess.run(["./gradlew", ":idea-plugin:buildPlugin", ":webstorm-plugin:buildPlugin",
                    ":standalone:distZip", ":agent:fatAgentJar"], cwd=ROOT, check=True)
    name = f"ReDebug-{version}"
    parent = ROOT / "build/install-kit"
    parent.mkdir(parents=True, exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix="kit-", dir=parent))
    kit = output / name
    kit.mkdir()
    files = {}
    for module in ("idea-plugin", "webstorm-plugin", "standalone"):
        filename = f"{module}-{version}.zip"
        shutil.copyfile(ROOT / module / "build/distributions" / filename, kit / filename)
        files[module] = filename
        with ZipFile(kit / filename) as archive:
            if archive.testzip():
                raise ValueError(f"Invalid ZIP: {filename}")
            if module == "idea-plugin":
                # Match the exact Agent shipped inside the tested plugin.
                files["agent"] = "redebug-agent.jar"
                (kit / files["agent"]).write_bytes(archive.read("idea-plugin/lib/redebug-agent.jar"))

    chrome = ROOT / "chrome-extension"
    extension = json.loads((chrome / "manifest.json").read_text(encoding="utf-8"))
    files["chrome"] = f"chrome-extension-{extension['version']}.zip"
    with ZipFile(kit / files["chrome"], "w", ZIP_DEFLATED) as archive:
        for path in sorted(chrome.iterdir()):
            if path.name == "manifest.json" or path.suffix in (".html", ".js", ".css"):
                archive.write(path, f"chrome-extension/{path.name}")

    shutil.copyfile(ROOT / "LICENSE", kit / "LICENSE")
    guide = (ROOT / "docs/INSTALL-CODEX.md").read_text(encoding="utf-8")
    (kit / "AGENTS.md").write_text(guide, encoding="utf-8")
    manifest = {"version": version, "guide": "AGENTS.md", "components": files,
                "checksums": "SHA256SUMS", "chromeVersion": extension["version"]}
    (kit / "install.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    hashes = [f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n"
              for p in sorted(kit.iterdir())]
    (kit / "SHA256SUMS").write_text("".join(hashes), encoding="utf-8")
    target = shutil.make_archive(str(kit), "zip", output, name)
    print(kit)
    print(target)


if __name__ == "__main__":
    build()
