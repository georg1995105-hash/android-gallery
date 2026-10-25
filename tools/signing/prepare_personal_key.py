#!/usr/bin/env python3
"""Import an OWNER-PROVIDED key into runner temp. Never generates signing keys."""
import base64
import binascii
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys

TEST_CERT = "3275baa54c6bdc5471021d43e2c48c4face639cc0bc2dc6cbbd18a392d4c13f3"
REQUIRED = ("GALLERY_KEYSTORE_B64", "GALLERY_STORE_PASSWORD", "GALLERY_KEY_ALIAS", "GALLERY_KEY_PASSWORD", "GALLERY_CERT_SHA256")


def certificate_pin(value):
    pin = re.sub(r"[\s:]", "", value).lower()
    if not re.fullmatch(r"[0-9a-f]{64}", pin):
        raise ValueError("GALLERY_CERT_SHA256 must be the SHA-256 certificate fingerprint")
    if pin == TEST_CERT:
        raise ValueError("The public test certificate cannot be used for personal signing")
    return pin


def validate_environment(env):
    missing = [key for key in REQUIRED if not env.get(key, "").strip()]
    if missing:
        raise ValueError("Owner signing is NOT configured; missing: " + ", ".join(missing))
    pin = certificate_pin(env["GALLERY_CERT_SHA256"])
    try:
        data = base64.b64decode(re.sub(r"\s", "", env["GALLERY_KEYSTORE_B64"]), validate=True)
    except (ValueError, binascii.Error) as exc:
        raise ValueError("Invalid base64 in GALLERY_KEYSTORE_B64") from exc
    if not 64 <= len(data) <= 1024 * 1024:
        raise ValueError("Invalid keystore size")
    return pin, data


def prepare(env):
    if env.get("GITHUB_REF") != "refs/heads/main":
        raise ValueError("Owner signing is allowed only from main")
    pin, data = validate_environment(env)
    path = Path(env["RUNNER_TEMP"]) / "gallery-personal.jks"
    created = False
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        created = True
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
        # Export only the public certificate; passwords are passed via environment, never argv/logs.
        result = subprocess.run([
            "keytool", "-exportcert", "-keystore", str(path), "-storetype", "JKS",
            "-storepass:env", "GALLERY_STORE_PASSWORD", "-alias", env["GALLERY_KEY_ALIAS"],
        ], env=env, capture_output=True, check=False)
        if result.returncode != 0:
            raise ValueError("Cannot read the owner certificate; check keystore, alias and store password")
        if hashlib.sha256(result.stdout).hexdigest() != pin:
            raise ValueError("Keystore certificate does not match GALLERY_CERT_SHA256")
        with open(env["GITHUB_ENV"], "a", encoding="utf-8") as stream:
            stream.write(f"GALLERY_KEYSTORE_PATH={path}\n")
        print("Owner certificate verified; temporary key is ready for this job only")
    except BaseException:
        if created:
            path.unlink(missing_ok=True)
        raise


if __name__ == "__main__":
    try:
        prepare(dict(os.environ))
    except (ValueError, KeyError, OSError) as exc:
        print(f"::error::{exc}", file=sys.stderr)
        sys.exit(2)
