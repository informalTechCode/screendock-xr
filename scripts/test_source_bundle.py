# SPDX-License-Identifier: MIT
import hashlib
from io import BytesIO
from pathlib import Path
import subprocess
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from source_bundle import write_bundle
from verify_repository import (
    project_archive, project_files, published_source_path, release_commit, verify_extracted_sources, verify_source_bundle,
)


class SourceBundleTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "checkout"
        self.root.mkdir()
        self.bundle = self.root.parent / "bundle.tar.gz"
        subprocess.run(["git", "init", "-q"], cwd=self.root, check=True)
        (self.root / "viewer.kt").write_bytes(b"source\n")
        subprocess.run(["git", "add", "viewer.kt"], cwd=self.root, check=True)
        subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                        "-c", "commit.gpgsign=false", "commit", "-qm", "fixture"], cwd=self.root, check=True)
        self.commit = release_commit(self.root)
        self.archive = project_archive(self.root, self.commit)

    def test_rejects_untracked_modified_and_staged_inputs(self):
        extra = self.root / "new.kt"
        extra.write_bytes(b"new\n")
        self.assertIn("new.kt", project_files(self.root))
        with self.assertRaisesRegex(ValueError, "clean checkout"):
            release_commit(self.root)
        extra.unlink()
        (self.root / "viewer.kt").write_bytes(b"changed\n")
        with self.assertRaisesRegex(ValueError, "clean checkout"):
            release_commit(self.root)
        subprocess.run(["git", "add", "viewer.kt"], cwd=self.root, check=True)
        with self.assertRaisesRegex(ValueError, "clean checkout"):
            release_commit(self.root)

    def test_verifies_git_and_published_sources_against_the_claimed_commit(self):
        data = b"published source"
        entry = {"coordinate": "group:artifact:1", "source_archive": "https://dl.google.com/test-sources.jar",
                 "source_sha256": hashlib.sha256(data).hexdigest()}
        with patch("source_bundle.published_source", return_value=(published_source_path(entry), data)):
            write_bundle(self.bundle, self.commit, self.archive, [entry])
        verify_source_bundle(self.bundle, self.commit, self.archive, [entry])
        with self.assertRaisesRegex(ValueError, "different Git commit"):
            verify_source_bundle(self.bundle, "1" * 40, self.archive, [entry])
        with self.assertRaisesRegex(ValueError, "contents differ"):
            verify_source_bundle(self.bundle, self.commit, self.archive, [dict(entry, source_sha256="0" * 64)])
        with tarfile.open(self.bundle, "w:gz", pax_headers={"comment": self.commit}) as tar:
            member = tarfile.TarInfo("viewer.kt")
            member.size = 3
            tar.addfile(member, BytesIO(b"old"))
        with self.assertRaisesRegex(ValueError, "contents differ"):
            verify_source_bundle(self.bundle, self.commit, self.archive, [entry])

    def test_extracted_project_can_be_checked_without_a_git_parent(self):
        extracted = self.root.parent / "extracted"
        extracted.mkdir()
        (extracted / "viewer.kt").touch()
        (extracted / "build").mkdir()
        (extracted / "build" / "output.apk").touch()
        self.assertEqual(["viewer.kt"], project_files(extracted))
        with self.assertRaisesRegex(ValueError, "Git checkout"):
            release_commit(extracted)

    def test_extracted_release_requires_its_published_sources(self):
        extracted = self.root.parent / "extracted"
        extracted.mkdir()
        data = b"published source"
        entry = {"coordinate": "group:artifact:1", "source_archive": "https://dl.google.com/test-sources.jar",
                 "source_sha256": hashlib.sha256(data).hexdigest()}
        with self.assertRaisesRegex(ValueError, "Missing bundled runtime sources"):
            verify_extracted_sources(extracted, [entry])
        source = extracted / published_source_path(entry)
        source.parent.mkdir(parents=True)
        with self.assertRaisesRegex(ValueError, "differ from the dependency inventory"):
            verify_extracted_sources(extracted, [entry])
        source.write_bytes(data)
        verify_extracted_sources(extracted, [entry])
