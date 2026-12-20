#!/usr/bin/env python3
"""Fetch the latest ARM64 Android PRoot release into Android jniLibs.

Run on the desktop build machine before building the APK.
The resulting executable is packaged as a native library so Android extracts
it into nativeLibraryDir, where Android 10+ permits execution.
"""
import json
import pathlib
import sys
import urllib.request
import zipfile
import io
import hashlib

ROOT = pathlib.Path(__file__).resolve().parents[1]
DEST = ROOT / "app" / "src" / "main" / "jniLibs" / "arm64-v8a"
API = "https://api.github.com/repos/ahmed-alnassif/proot/releases/latest"

req = urllib.request.Request(API, headers={"Accept": "application/vnd.github+json", "User-Agent": "LinuxSandbox-build"})
with urllib.request.urlopen(req, timeout=30) as response:
    release = json.load(response)

assets = release.get("assets", [])
asset = next((a for a in assets if a["name"].lower() in ("proot-aarch64.zip", "proot-arm64.zip", "proot-arm64-v8a.zip")), None)
checks_asset = next((a for a in assets if a["name"].lower() == "checksums.txt"), None)
if asset is None or checks_asset is None:
    choices = [a["name"] for a in assets]
    raise SystemExit(f"Expected ARM64 ZIP and checksums.txt in release {release.get('tag_name')}. Assets: {choices}")

def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "LinuxSandbox-build"})
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.read()

payload = fetch(asset["browser_download_url"])
checks = fetch(checks_asset["browser_download_url"]).decode("utf-8", "replace")
expected = None
for line in checks.splitlines():
    fields = line.strip().split()
    if len(fields) >= 2 and fields[-1].lstrip("*") == asset["name"]:
        expected = fields[0].lower()
        break
actual = hashlib.sha256(payload).hexdigest()
if expected is None or actual != expected:
    raise SystemExit(f"SHA-256 verification failed for {asset['name']}")

DEST.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(io.BytesIO(payload)) as archive:
    files = [n for n in archive.namelist() if not n.endswith("/")]
    def choose(predicate, description):
        matches = [n for n in files if predicate(pathlib.PurePosixPath(n).name.lower())]
        if not matches:
            raise SystemExit(f"Release ZIP lacks {description}. Contents: {files}")
        return matches[0]
    proot = choose(lambda n: n == "proot", "proot executable")
    loader = choose(lambda n: n == "loader" or n == "proot-loader", "64-bit loader")
    loader32 = next((n for n in files if pathlib.PurePosixPath(n).name.lower() in ("loader32", "proot-loader32")), None)
    mapping = [(proot, "libproot.so"), (loader, "libproot-loader.so")]
    if loader32:
        mapping.append((loader32, "libproot-loader32.so"))
    for source, target in mapping:
        payload = archive.read(source)
        if len(payload) < 20 or payload[:4] != b"\\x7fELF":
            raise SystemExit(f"{source} is not an ELF executable")
        elf_class = payload[4]
        machine = int.from_bytes(payload[18:20], "little")
        expected_machine = 183 if target != "libproot-loader32.so" else 40
        if elf_class != (2 if expected_machine == 183 else 1) or machine != expected_machine:
            raise SystemExit(
                f"{source} has the wrong ELF ABI: class={elf_class}, machine={machine}; "
                f"expected ARM {'64' if expected_machine == 183 else '32'}"
            )
        out = DEST / target
        out.write_bytes(payload)
        out.chmod(0o755)
        print(f"Installed verified ARM ELF: {out}")
print(f"Fetched PRoot release {release.get('tag_name')} for arm64.")
