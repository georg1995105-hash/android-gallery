#!/usr/bin/env python3
"""Verify the actual APK signer, package, ABI, permissions and bundled model."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile
from prepare_personal_key import certificate_pin


def verify(apk, env):
    pin = certificate_pin(env.get("GALLERY_CERT_SHA256", ""))
    sdk = Path(env["ANDROID_HOME"]) / "build-tools"
    versions = sorted((p for p in sdk.iterdir() if (p / "apksigner").is_file()),
                      key=lambda p: tuple(int(n) for n in re.findall(r"\d+", p.name)))
    build_tools = versions[-1]
    certs = subprocess.run([str(build_tools / "apksigner"), "verify", "--verbose", "--print-certs", str(apk)],
                           capture_output=True, text=True, check=True).stdout
    actual = {s.lower() for s in re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", certs)}
    if actual != {pin}:
        raise ValueError("APK signer does not match the owner certificate (no test-key fallback)")
    permissions = subprocess.run([str(build_tools / "aapt2"), "dump", "permissions", str(apk)],
                                 capture_output=True, text=True, check=True).stdout
    # INTERNET is allowed only for the owner-approved cloud eraser (30.10.2026); nothing else network-related.
    if "android.permission.ACCESS_NETWORK_STATE" in permissions:
        raise ValueError("APK must not request ACCESS_NETWORK_STATE")
    badging = subprocess.run([str(build_tools / "aapt2"), "dump", "badging", str(apk)],
                            capture_output=True, text=True, check=True).stdout
    if "package: name='io.personal.gallery'" not in badging or "application-debuggable" in badging:
        raise ValueError("Expected the non-debuggable release package io.personal.gallery")
    with zipfile.ZipFile(apk) as archive:
        abis = {n.split("/")[1] for n in archive.namelist() if n.startswith("lib/") and n.endswith(".so")}
        if abis != {"arm64-v8a"}:
            raise ValueError("Expected only arm64-v8a native libraries")
        # Все модели — без сжатия (отображение в память) и с закреплённым SHA-256.
        expected = {"lama_fp16.onnx": Path("tools/models/lama_fp16.sha256").read_text().strip()}
        for line in Path("tools/models/sam2.sha256").read_text().splitlines():
            if line.strip():
                digest_hex, name = line.split()
                expected[name] = digest_hex
        expected["vittrack.onnx"] = Path("tools/models/vittrack/vittrack.sha256").read_text().strip()
        for name, want in expected.items():
            model = archive.getinfo(f"assets/models/{name}")
            if model.compress_type != zipfile.ZIP_STORED:
                raise ValueError(f"The model {name} must be stored without compression")
            digest = hashlib.sha256()
            with archive.open(model) as stream:
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(chunk)
            if digest.hexdigest() != want:
                raise ValueError(f"Bundled model {name} SHA-256 mismatch")
    print("Verified owner-signed release APK; certificate SHA-256:", pin)
    Path("certificate-sha256.txt").write_text(pin + "\n", encoding="ascii")


if __name__ == "__main__":
    try:
        verify(Path(sys.argv[1]), dict(os.environ))
    except (ValueError, KeyError, OSError, IndexError, subprocess.CalledProcessError, zipfile.BadZipFile) as exc:
        print(f"::error::Personal APK verification failed: {type(exc).__name__}: {exc}", file=sys.stderr)
        sys.exit(2)
