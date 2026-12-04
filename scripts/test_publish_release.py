# SPDX-License-Identifier: MIT
import hashlib
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import publish_release as release


REPO = "repos/example/screendock-xr"
SHA = "a" * 40
RUN = {
    "id": 123, "run_attempt": 2, "run_number": 18, "head_branch": "main", "head_sha": SHA,
    "event": "push", "status": "completed", "conclusion": "success",
}


class ReleaseGateTest(unittest.TestCase):
    def test_dispatch_and_rerun_require_admin(self):
        env = {
            "GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_REF": "refs/heads/main", "GITHUB_ACTOR": "owner",
            "RELEASE_TRIGGERING_ACTOR": "rerunner", "RELEASE_NOTES": "Some **Markdown**",
        }

        def permissions(args):
            return {"permission": "write" if "/rerunner/" in args[0] else "admin"}

        with patch.object(release, "os", SimpleNamespace(environ=env)), patch.object(release, "api", side_effect=permissions):
            with self.assertRaisesRegex(ValueError, "administrator"):
                release.authorize(REPO)
        with (
            patch.object(release, "os", SimpleNamespace(environ=env)),
            patch.object(release, "api", return_value={"permission": "admin"}),
        ):
            self.assertEqual(release.authorize(REPO), env["RELEASE_NOTES"])

    def test_current_main_must_have_a_passing_push_run(self):
        branch = {"commit": {"sha": SHA}}
        for runs in ([], [dict(RUN, conclusion="failure")], [dict(RUN, status="in_progress", conclusion=None)],
                     [dict(RUN, head_sha="b" * 40)], [dict(RUN, event="workflow_dispatch")]):
            with self.subTest(runs=runs), patch.object(release, "api", side_effect=[branch, {"workflow_runs": runs}]):
                with self.assertRaises(ValueError):
                    release.checked_main_run(REPO, SHA)
        with patch.object(release, "api", side_effect=[branch, {"workflow_runs": [RUN]}]):
            self.assertEqual(release.checked_main_run(REPO, SHA), RUN)
        with patch.object(release, "api", return_value={"commit": {"sha": "b" * 40}}):
            with self.assertRaisesRegex(ValueError, "main moved"):
                release.checked_main_run(REPO, SHA)

    def test_tag_cannot_point_at_a_different_commit(self):
        tag = [{"ref": "refs/tags/v0.3.0", "object": {"type": "commit", "sha": "b" * 40}}]
        with patch.object(release, "api", return_value=tag) as api:
            with self.assertRaisesRegex(ValueError, "does not point"):
                release.verify_tag(REPO, "v0.3.0", SHA, create=True)
        self.assertEqual(api.call_count, 1)

    def test_install_retry_uses_most_recent_signing_job_of_this_run_and_commit(self):
        signed = {"name": "sign", "run_id": RUN["id"], "head_sha": SHA, "run_attempt": 1, "conclusion": "success"}
        pages = [
            {"jobs": [signed, dict(signed, run_id=124, run_attempt=2)]},
            {"jobs": [dict(signed, head_sha="b" * 40, run_attempt=2), dict(signed, name="install", run_attempt=2)]},
        ]
        with patch.object(release, "api", return_value=pages):
            self.assertEqual(release.signing_attempt(REPO, RUN), 1)
            pages[1]["jobs"].append(dict(signed, run_attempt=2))
            self.assertEqual(release.signing_attempt(REPO, RUN), 2)
            pages[1]["jobs"][-1]["conclusion"] = "failure"
            with self.assertRaisesRegex(ValueError, "successful signing job"):
                release.signing_attempt(REPO, RUN)

    def test_release_stays_draft_until_uploaded_digests_match(self):
        for mismatch in (False, True):
            with self.subTest(mismatch=mismatch), tempfile.TemporaryDirectory() as temp:
                folder = Path(temp)
                delivery = folder / "delivery"
                delivery.mkdir()
                apk = delivery / "example.apk"
                apk.write_bytes(b"APK bytes")
                digest = "sha256:" + ("0" * 64 if mismatch else release.sha256(apk))
                draft = {
                    "id": 42, "draft": True, "tag_name": "v0.3.0",
                    "assets": [{"name": apk.name, "digest": digest, "state": "uploaded"}],
                }
                with (
                    patch.object(release, "os", SimpleNamespace(environ={"GITHUB_REPOSITORY": "example/screendock-xr"})),
                    patch.object(release.subprocess, "run") as run,
                    patch.object(release, "signing_attempt", return_value=1),
                    patch.object(release, "verify_assets", return_value=("0.3.0", 49, [apk.name])),
                    patch.object(release, "list_releases", side_effect=[[], [draft]]),
                    patch.object(release, "recheck_main"),
                    patch.object(release, "verify_tag"),
                    patch.object(release, "authorize"),
                    patch.object(release, "api", return_value={"draft": False, "html_url": "https://example.com"}) as api,
                    patch("builtins.print"),
                ):
                    if mismatch:
                        with self.assertRaisesRegex(ValueError, "asset digests"):
                            release.publish(REPO, SHA, RUN, "Line one\nLine two", folder)
                        api.assert_not_called()
                    else:
                        release.publish(REPO, SHA, RUN, "Line one\nLine two", folder)
                        api.assert_called_once_with([
                            "--method", "PATCH", f"{REPO}/releases/42", "-F", "draft=false", "-f", "make_latest=true",
                        ])
                    self.assertIn("--draft", run.call_args.args[0])
                    notes = (folder / "release-notes.md").read_text(encoding="utf-8")
                    self.assertEqual(notes, f"Line one\nLine two\n\n{release.BUY_ME_A_COFFEE}\n")


class ReleaseAssetsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.delivery = Path(temp.name) / "delivery"
        self.delivery.mkdir()
        self.run_info = dict(RUN, html_url="https://example.com/actions/runs/123")
        short_sha = SHA[:12]
        self.apks = [f"ScreenDock-XR{suffix}-0.3.0-{short_sha}.apk"
                     for suffix in ("", "-Companion", "-Companion-2")]
        archive = f"ScreenDock-XR-Source-and-Compliance-{short_sha}.tar.gz"
        for name in [*self.apks, archive]:
            (self.delivery / name).write_bytes(name.encode())
        inventory = b"fixture dependency inventory"
        self.manifests = {role: {"versionCode": 49} for role in ("primary", "companion", "companion2")}
        self.provenance = {
            "sourceCommit": SHA, "actionsRun": self.run_info["html_url"], "actionsRunAttempt": 2,
            "viewers": self.manifests,
            "dependencyInventorySha256": hashlib.sha256(inventory).hexdigest(),
            "sourceAndCompliance": {"file": archive, "sha256": hashlib.sha256(archive.encode()).hexdigest()},
        }
        self.write_json("signed-manifests.json", self.manifests)
        self.write_json("build-provenance.json", self.provenance)
        self.write_json("software-bill-of-materials.json", {})
        self.sums = self.delivery / "SHA256SUMS.txt"
        self.write_checksums()
        # Only Git and the external APK inspector are replaced. All delivery files are read from disk.
        self.enterContext(patch.object(release.subprocess, "check_output", side_effect=[
            'versionName = "0.3.0"\n', short_sha, inventory,
        ]))
        self.enterContext(patch.object(release, "os", SimpleNamespace(environ={"ANDROID_SDK_ROOT": "fixture-sdk"})))
        self.inspect_apks = self.enterContext(patch.object(release.subprocess, "run"))
        self.report = self.delivery.parent / "verified-manifests.json"

    def write_json(self, name, data):
        (self.delivery / name).write_text(json.dumps(data), encoding="utf-8")

    def write_checksums(self):
        self.sums.write_text("".join(
            f"{hashlib.sha256(path.read_bytes()).hexdigest()}  ./{path.name}\n"
            for path in sorted(self.delivery.iterdir()) if path != self.sums
        ), encoding="utf-8")

    def verify(self, signed_attempt=2):
        return release.verify_assets(self.delivery, SHA, self.run_info, signed_attempt)

    def test_verifies_all_three_signed_apks_with_the_run_version(self):
        self.report.write_text(json.dumps(self.manifests), encoding="utf-8")
        version, code, assets = self.verify()
        self.assertEqual((version, code), ("0.3.0", 49))
        self.assertCountEqual(assets, [path.name for path in self.delivery.iterdir()])
        self.inspect_apks.assert_called_once_with([
            release.sys.executable, "scripts/verify_delivery.py", "--signed", "--sdk", "fixture-sdk",
            "--version-code", "49", "--version-name", "0.3.0",
            "--primary", str(self.delivery / self.apks[0]), "--companion", str(self.delivery / self.apks[1]),
            "--companion2", str(self.delivery / self.apks[2]), "--report", str(self.report),
        ], check=True)

    def test_rejects_modified_companion_apk_before_inspection(self):
        (self.delivery / self.apks[2]).write_bytes(b"changed after packaging")
        with self.assertRaisesRegex(ValueError, "checksums"):
            self.verify()
        self.inspect_apks.assert_not_called()

    def test_rejects_checksummed_delivery_missing_companion_2(self):
        (self.delivery / self.apks[2]).unlink()
        self.write_checksums()
        with self.assertRaisesRegex(ValueError, "exactly the three APKs"):
            self.verify()
        self.inspect_apks.assert_not_called()

    def test_rejects_checksummed_delivery_from_another_attempt(self):
        self.write_json("build-provenance.json", dict(self.provenance, actionsRunAttempt=1))
        self.write_checksums()
        with self.assertRaisesRegex(ValueError, "provenance"):
            self.verify()
        self.inspect_apks.assert_not_called()

    def test_accepts_verified_signing_provenance_after_install_retry(self):
        self.write_json("build-provenance.json", dict(self.provenance, actionsRunAttempt=1))
        self.write_checksums()
        self.report.write_text(json.dumps(self.manifests), encoding="utf-8")
        self.assertEqual(self.verify(signed_attempt=1)[:2], ("0.3.0", 49))
        self.inspect_apks.assert_called_once()

    def test_rejects_disagreement_with_fresh_apk_inspection(self):
        self.report.write_text(json.dumps(dict(self.manifests, companion2={"versionCode": 48})), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "APK verification disagrees"):
            self.verify()
        self.inspect_apks.assert_called_once()


if __name__ == "__main__":
    unittest.main()
