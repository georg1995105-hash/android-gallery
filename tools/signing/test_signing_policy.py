import base64
import hashlib
from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from prepare_personal_key import TEST_CERT, REQUIRED, certificate_pin, prepare, validate_environment
from verify_personal_apk import verify


class SigningPolicyTest(unittest.TestCase):
    def env(self):
        # Synthetic invalid bytes, NOT a generated cryptographic key.
        return dict(GALLERY_KEYSTORE_B64=base64.b64encode(b"not-a-key" * 20).decode(),
                    GALLERY_STORE_PASSWORD="dummy", GALLERY_KEY_ALIAS="dummy", GALLERY_KEY_PASSWORD="dummy",
                    GALLERY_CERT_SHA256="a" * 64, GITHUB_REF="refs/heads/main")

    def test_missing_each_secret_fails_without_fallback(self):
        for key in REQUIRED:
            with self.subTest(key=key), self.assertRaises(ValueError):
                env = self.env()
                env.pop(key)
                validate_environment(env)

    def test_public_test_certificate_is_rejected_even_if_explicitly_pinned(self):
        with self.assertRaises(ValueError):
            certificate_pin(TEST_CERT)
        with self.assertRaises(ValueError):
            verify(Path("unused.apk"), {"GALLERY_CERT_SHA256": TEST_CERT})

    def test_certificate_pin_normalization_and_validation(self):
        self.assertEqual("a" * 64, certificate_pin(":".join(["AA"] * 32)))
        with self.assertRaises(ValueError):
            certificate_pin("not-a-certificate")

    def test_invalid_base64_is_rejected(self):
        env = self.env()
        env["GALLERY_KEYSTORE_B64"] = "!invalid!"
        with self.assertRaises(ValueError):
            validate_environment(env)

    def test_non_main_cannot_materialize_a_key(self):
        env = self.env()
        env["GITHUB_REF"] = "refs/pull/1/merge"
        with self.assertRaises(ValueError):
            prepare(env)

    def test_failed_certificate_read_removes_temporary_file(self):
        with tempfile.TemporaryDirectory() as directory:
            env = self.env() | {"RUNNER_TEMP": directory, "GITHUB_ENV": str(Path(directory) / "job.env")}
            with patch("prepare_personal_key.subprocess.run") as run:
                run.return_value.returncode = 1
                with self.assertRaises(ValueError):
                    prepare(env)
            self.assertFalse((Path(directory) / "gallery-personal.jks").exists())
            self.assertFalse((Path(directory) / "job.env").exists())

    def test_preexisting_file_is_not_overwritten_or_deleted(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "gallery-personal.jks"
            path.write_bytes(b"existing-file")
            env = self.env() | {"RUNNER_TEMP": directory, "GITHUB_ENV": str(Path(directory) / "job.env")}
            with self.assertRaises(FileExistsError):
                prepare(env)
            self.assertEqual(b"existing-file", path.read_bytes())

    def test_mismatching_certificate_is_rejected_and_key_removed(self):
        with tempfile.TemporaryDirectory() as directory:
            env = self.env() | {"RUNNER_TEMP": directory, "GITHUB_ENV": str(Path(directory) / "job.env")}
            with patch("prepare_personal_key.subprocess.run") as run:
                run.return_value.returncode = 0
                run.return_value.stdout = b"different-public-certificate"
                with self.assertRaises(ValueError):
                    prepare(env)
            self.assertFalse((Path(directory) / "gallery-personal.jks").exists())

    def test_materialization_is_private_and_only_path_is_exported(self):
        with tempfile.TemporaryDirectory() as directory:
            env = self.env() | {"RUNNER_TEMP": directory, "GITHUB_ENV": str(Path(directory) / "job.env")}
            certificate = b"mock-public-certificate"
            env["GALLERY_CERT_SHA256"] = hashlib.sha256(certificate).hexdigest()
            with patch("prepare_personal_key.subprocess.run") as run:
                run.return_value.returncode = 0
                run.return_value.stdout = certificate
                with redirect_stdout(io.StringIO()):
                    prepare(env)
            path = Path(directory) / "gallery-personal.jks"
            self.assertEqual(0o600, path.stat().st_mode & 0o777)
            exported = (Path(directory) / "job.env").read_text()
            self.assertEqual(f"GALLERY_KEYSTORE_PATH={path}\n", exported)
            self.assertNotIn(env["GALLERY_KEYSTORE_B64"], exported)


if __name__ == "__main__":
    unittest.main()
