"""Package the distributable Python relay; never include credentials or build Android APKs."""

import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

SOURCE = Path(__file__).resolve().parent
PROJECT = SOURCE.parents[1] if SOURCE.parent.name == "integrations" else SOURCE
OUTPUT = PROJECT / "dist" / "onebot-relay"
VERSION = "0.9.0-alpha.1"
FILES = (
    "relay.py",
    "media.py",
    "test_media.py",
    "admin.py",
    "web/index.html",
    "web/admin.js",
    "web/admin.css",
    "test_admin.py",
    "requirements.txt",
    "README.md",
    "nginx.example.conf",
    "dsha-onebot.service",
    ".env.example",
    ".gitignore",
    "test_relay.py",
    "package.py",
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    target = args.output / f"DSHA-OneBot-{VERSION}.zip"
    temporary = target.with_suffix(".zip.part")
    with ZipFile(temporary, "w", compression=ZIP_DEFLATED) as archive:
        for name in FILES:
            path = SOURCE / name
            if path.is_symlink() or not path.resolve().is_relative_to(SOURCE):
                raise ValueError("Package source must remain in the relay directory")
            entry = ZipInfo(f"DSHA-OneBot-{VERSION}/" + name, (2026, 11, 29, 0, 0, 0))
            entry.compress_type = ZIP_DEFLATED
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, path.read_bytes())
    temporary.replace(target)
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    (args.output / "SHA256SUMS-OneBot.txt").write_text(digest + "  " + target.name + "\n", encoding="utf8")
    print(target)
    print(digest)


if __name__ == "__main__":
    main()
