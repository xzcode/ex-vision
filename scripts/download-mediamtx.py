#!/usr/bin/env python3
"""Download the pinned MediaMTX release and verify its committed SHA-256 digest."""
import argparse
import hashlib
import os
from pathlib import Path
import platform
import shutil
import tarfile
import tempfile
import urllib.request
import zipfile

VERSION = "1.22.0"
DIGESTS = {
    "linux_amd64": "48a22c9e14fce39f7f4fe8082c4a6a02b3e323e245335e30d14bda0a96ed8174",
    "linux_arm64": "3de0883559baaaecbe7054eda57821c5ebb4ed2e55eb938645a82d2b91c8f6ae",
    "darwin_amd64": "fa183e2e5312d67c98710623c95e151fadcacafed6d6d3062c7a346549ffb04d",
    "darwin_arm64": "cdd8bcb12f2d7a6183dc961b1afdc4d8f5f85374e4a6f10407298372203353c4",
    "windows_amd64": "31442c7b06f99a5c1804b3f06d1627583981b0489ed752bc29935635c80ed479",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path(".tools/mediamtx"))
    args = parser.parse_args()
    system = platform.system().lower()
    arch = {"x86_64": "amd64", "amd64": "amd64", "aarch64": "arm64", "arm64": "arm64"}.get(platform.machine().lower())
    target = f"{system}_{arch}"
    if target not in DIGESTS:
        parser.error(f"No pinned binary for {target}")
    extension = "zip" if system == "windows" else "tar.gz"
    filename = f"mediamtx_v{VERSION}_{target}.{extension}"
    url = f"https://github.com/bluenviron/mediamtx/releases/download/v{VERSION}/{filename}"
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ex-vision-download-") as work:
        archive = Path(work) / filename
        with urllib.request.urlopen(url, timeout=60) as response, archive.open("wb") as output:
            shutil.copyfileobj(response, output)
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        if digest != DIGESTS[target]:
            raise SystemExit("MediaMTX checksum mismatch; refusing to extract")
        wanted = {"mediamtx.exe" if system == "windows" else "mediamtx", "LICENSE", "mediamtx.yml"}
        if system == "windows":
            with zipfile.ZipFile(archive) as source:
                for name in wanted:
                    with source.open(name) as incoming, (args.output / name).open("wb") as output:
                        shutil.copyfileobj(incoming, output)
        else:
            with tarfile.open(archive) as source:
                for name in wanted:
                    member = source.getmember(name)
                    if not member.isfile():
                        raise SystemExit(f"Unexpected archive member: {name}")
                    with source.extractfile(member) as incoming, (args.output / name).open("wb") as output:
                        shutil.copyfileobj(incoming, output)
            os.chmod(args.output / "mediamtx", 0o755)
    print(f"Verified MediaMTX {VERSION}: {args.output.resolve()}")


if __name__ == "__main__":
    main()
