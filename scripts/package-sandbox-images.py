"""Package verified Sandbox inputs and atomically publish the images and catalog."""

import argparse
import hashlib
import json
import os
import tempfile
from pathlib import Path
import zipfile

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--lite-only", action="store_true")
parser.add_argument("--source", type=Path, help="verified bundle directory")
parser.add_argument(
    "--catalog", type=Path, help="write catalog to this path instead of the app assets"
)
args = parser.parse_args()
source = args.source or root / (
    ".tmp/sandbox-lite-bundle/runtime-bundle"
    if args.lite_only
    else ".tmp/sandbox-bundle/runtime-bundle"
)
built = json.loads((source / "manifest.json").read_text(encoding="utf-8"))
version = json.loads((root / "package.json").read_text(encoding="utf-8"))["version"]
base = ("kernel.bin", "seabios.bin", "vgabios.bin", "alpine-3.24.3.tar.gz")
base_packages = sorted(name for name in built["files"] if name.startswith("base/"))
if not all(f"base/{repo}/x86/APKINDEX.tar.gz" in base_packages for repo in ("main", "community")):
    raise ValueError("Bundle is missing Lite signed package indexes; rebuild it")


def names(prefix):
    return {
        name.replace(prefix + "/", prefix + "-", 1).replace("/x86/", "-"): name
        for name in sorted(built["files"])
        if name.startswith(prefix + "/")
    }


entries = [
    ("alpine", "DSHA-Lite-2", base[-1], {**{name: name for name in base}, **names("base")})
]
app_catalog = root / "app/src/main/assets/runtime-images.json"
app_catalog_before = app_catalog.read_bytes()
if args.lite_only:
    packages = json.loads(app_catalog_before)["packages"]
else:
    tools = names("tools")
    if "tools-main-APKINDEX.tar.gz" not in tools or "tools-community-APKINDEX.tar.gz" not in tools:
        raise ValueError("Bundle is missing Tool signed package indexes; rebuild it")
    packages = {}
    entries.append(("tools", "DSHA-Tool", "tools-main-APKINDEX.tar.gz", tools))

# Both imported repositories must use exactly the same signed index bytes.
for repo in ("main", "community"):
    base_spec = built["files"][f"base/{repo}/x86/APKINDEX.tar.gz"]
    tool_spec = (
        packages["tools"]["files"][f"tools-{repo}-APKINDEX.tar.gz"]
        if args.lite_only
        else built["files"][f"tools/{repo}/x86/APKINDEX.tar.gz"]
    )
    if any(base_spec[k] != tool_spec[k] for k in ("bytes", "sha256")):
        raise ValueError(f"Lite and Tool {repo} indexes do not match")

catalog = args.catalog or app_catalog
destinations = [args.output / f"{title}-{version}.zip" for _, title, _, _ in entries]
if catalog.resolve() in {destination.resolve() for destination in destinations}:
    raise ValueError("Catalog and image destinations must be distinct")

# Verify every input before creating any output.
for _, _, _, files in entries:
    for name in files.values():
        path = source / name
        spec = built["files"][name]
        with path.open("rb") as data:
            digest = hashlib.file_digest(data, "sha256").hexdigest()
        if path.stat().st_size != spec["bytes"] or digest != spec["sha256"]:
            raise ValueError(f"Bundle input failed verification: {name}")

args.output.mkdir(parents=True, exist_ok=True)
catalog.parent.mkdir(parents=True, exist_ok=True)
staged = []


def stage(destination):
    fd, name = tempfile.mkstemp(
        prefix="." + destination.name + ".", suffix=".part", dir=destination.parent
    )
    staged.append((Path(name), destination))
    return os.fdopen(fd, "wb")


try:
    for (kind, title, image, files), destination in zip(entries, destinations):
        specs = {
            archive_name: {key: built["files"][name][key] for key in ("bytes", "sha256")}
            for archive_name, name in files.items()
        }
        manifest = {
            "format": "dsha-sandbox-image",
            "schema": 1,
            "kind": kind,
            "release": "3.24.3",
            "image": image,
            "files": specs,
        }
        packages[kind] = manifest
        with stage(destination) as output:
            with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("manifest.json", json.dumps(manifest, indent=2) + "\n")
                for archive_name, name in files.items():
                    compression = (
                        zipfile.ZIP_STORED
                        if name.endswith((".tar.gz", ".apk"))
                        else zipfile.ZIP_DEFLATED
                    )
                    archive.write(source / name, archive_name, compress_type=compression)
    with stage(catalog) as output:
        output.write((json.dumps({"schema": 1, "packages": packages}, indent=2) + "\n").encode())
    if app_catalog.read_bytes() != app_catalog_before:
        raise RuntimeError("App catalog changed during packaging; no outputs were committed")
    for temporary, destination in staged:
        os.replace(temporary, destination)
        print(f"Published {destination}")
finally:
    for temporary, _ in staged:
        temporary.unlink(missing_ok=True)
