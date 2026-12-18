# SPDX-License-Identifier: MIT
"""Publish the verified Android delivery from the current main push."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from verify_repository import INVENTORY, ROOT


BUY_ME_A_COFFEE = (
    "[![Buy me a coffee](https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png)]"
    "(https://www.buymeacoffee.com/informaltech)"
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def api(args):
    return json.loads(subprocess.check_output(["gh", "api", *args], encoding="utf-8"))


def checked_main_run(repo, sha):
    branch = api([f"{repo}/branches/main"])
    require(branch["commit"]["sha"] == sha, "main moved. Dispatch again from the new head.")
    result = api([
        "--method", "GET", f"{repo}/actions/workflows/android.yml/runs",
        "-f", "branch=main", "-f", "event=push", "-f", f"head_sha={sha}", "-F", "per_page=1",
    ])
    runs = result["workflow_runs"]
    require(runs, "No Android push run exists for the current main commit.")
    run = runs[0]
    require(
        (run["head_branch"], run["head_sha"], run["event"], run["status"], run["conclusion"])
        == ("main", sha, "push", "completed", "success"),
        f"Android run {run['id']} must pass for this main commit. "
        f"Current result: {run['conclusion'] or run['status']}.",
    )
    return run


def authorize(repo):
    require(os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch", "Run this workflow manually.")
    require(os.environ["GITHUB_REF"] == "refs/heads/main", "Dispatch from main.")
    for login in {os.environ["GITHUB_ACTOR"], os.environ["RELEASE_TRIGGERING_ACTOR"]}:
        require(
            api([f"{repo}/collaborators/{login}/permission"])["permission"] == "admin",
            "Release dispatch and reruns require repository administrator access.",
        )
    notes = os.environ["RELEASE_NOTES"].strip()
    require(notes, "Enter Markdown release notes.")
    return notes


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def load_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def signing_attempt(repo, run):
    if run["run_attempt"] == 1:
        return 1
    # A retry of just the install job reuses the successful sign job's output.
    pages = api([
        "--paginate", "--slurp", "--method", "GET", f"{repo}/actions/runs/{run['id']}/jobs",
        "-f", "filter=all", "-F", "per_page=100",
    ])
    jobs = [job for page in pages for job in page["jobs"] if job["name"] == "sign"
            and job["run_id"] == run["id"] and job["head_sha"] == run["head_sha"]
            and 1 <= job["run_attempt"] <= run["run_attempt"]]
    latest = max(jobs, key=lambda job: job["run_attempt"], default=None)
    require(latest is not None and latest["conclusion"] == "success",
            "Could not verify a successful signing job for this Android run.")
    return latest["run_attempt"]


def verify_assets(delivery, sha, run, signed_attempt):
    build_file = subprocess.check_output(["git", "show", f"{sha}:app/build.gradle.kts"], encoding="utf-8")
    versions = re.findall(r'^\s*versionName = "([0-9]+\.[0-9]+\.[0-9]+)"$', build_file, re.MULTILINE)
    require(len(versions) == 1, "Could not determine Android versionName from main.")
    version = versions[0]
    code = 31 + run["run_number"]
    short_sha = subprocess.check_output(["git", "rev-parse", "--short=12", sha], text=True).strip()
    apks = [
        f"ScreenDock-XR{suffix}-{version}-{short_sha}.apk"
        for suffix in ("", "-Companion", "-Companion-2")
    ]
    archive = f"ScreenDock-XR-Source-and-Compliance-{short_sha}.tar.gz"
    files = [*apks, archive, "signed-manifests.json", "build-provenance.json", "software-bill-of-materials.json"]
    assets = [*files, "SHA256SUMS.txt"]
    require(
        set(assets) == {path.name for path in delivery.iterdir()} and all(
            (delivery / name).is_file() and not (delivery / name).is_symlink() for name in assets
        ),
        "Delivery must contain exactly the three APKs, three reports, source archive and SHA256SUMS.txt.",
    )
    digests = {name: sha256(delivery / name) for name in files}
    lines = (delivery / "SHA256SUMS.txt").read_text(encoding="utf-8").splitlines()
    sums = [re.fullmatch(r"([0-9a-f]{64})  (?:\./)?([^/]+)", line) for line in lines]
    require(
        len(sums) == len(files) and all(sums) and
        {entry[2]: entry[1] for entry in sums} == digests,
        "Delivery checksums are missing, malformed or do not match the assets.",
    )

    provenance = load_json(delivery / "build-provenance.json")
    manifests = load_json(delivery / "signed-manifests.json")
    inventory_path = INVENTORY.relative_to(ROOT).as_posix()
    inventory = subprocess.check_output(["git", "show", f"{sha}:{inventory_path}"])
    require(
        provenance["sourceCommit"] == sha and provenance["actionsRun"] == run["html_url"]
        and provenance["actionsRunAttempt"] == signed_attempt and provenance["viewers"] == manifests
        and provenance["sourceAndCompliance"] == {"file": archive, "sha256": digests[archive]}
        and provenance["dependencyInventorySha256"] == hashlib.sha256(inventory).hexdigest(),
        "Build provenance does not match the selected main run or its delivery.",
    )
    report = delivery.parent / "verified-manifests.json"
    subprocess.run([
        sys.executable, "scripts/verify_delivery.py", "--signed", "--sdk", os.environ["ANDROID_SDK_ROOT"],
        "--version-code", str(code), "--version-name", version,
        "--primary", str(delivery / apks[0]), "--companion", str(delivery / apks[1]),
        "--companion2", str(delivery / apks[2]), "--report", str(report),
    ], check=True)
    require(load_json(report) == manifests, "APK verification disagrees with signed-manifests.json.")
    return version, code, assets


def verify_tag(repo, tag, sha, create=False):
    ref = f"refs/tags/{tag}"
    matches = api([f"{repo}/git/matching-refs/tags/{tag}"])
    target = next((item["object"] for item in matches if item["ref"] == ref), None)
    if target is None and create:
        target = api([
            "--method", "POST", f"{repo}/git/refs", "-f", f"ref={ref}", "-f", f"sha={sha}",
        ])["object"]
    require(target is not None, f"Missing release tag {tag}.")
    while target["type"] == "tag":
        target = api([f"{repo}/git/tags/{target['sha']}"])["object"]
    require(target["type"] == "commit" and target["sha"] == sha, f"{tag} does not point to checked main.")


def list_releases(repo):
    return [
        release for page in api(["--paginate", "--slurp", f"{repo}/releases"]) for release in page
    ]


def publish(repo, sha, run, notes, folder):
    delivery = folder / "delivery"
    artifact = f"ScreenDock-XR-signed-{run['run_number']}-{run['run_attempt']}"
    subprocess.run([
        "gh", "run", "download", str(run["id"]), "--repo", os.environ["GITHUB_REPOSITORY"],
        "--name", artifact, "--dir", str(delivery),
    ], check=True)
    version, code, assets = verify_assets(delivery, sha, run, signing_attempt(repo, run))
    tag = f"v{version}"
    releases = list_releases(repo)
    require(not any(item["tag_name"] == tag for item in releases), f"A release or draft already exists for {tag}.")
    if any(not item["draft"] and not item["prerelease"] for item in releases):
        latest = api([f"{repo}/releases/latest"])
        previous = subprocess.check_output([
            "gh", "release", "download", latest["tag_name"], "--repo", os.environ["GITHUB_REPOSITORY"],
            "--pattern", "build-provenance.json", "--output", "-",
        ], encoding="utf-8")
        prior_codes = [item["versionCode"] for item in json.loads(previous)["viewers"].values()]
        require(len(prior_codes) == 3 and all(
            type(previous_code) is int and previous_code < code for previous_code in prior_codes
        ), "The Android version code must exceed all three APK codes in the latest release.")

    notes_path = folder / "release-notes.md"
    notes_path.write_text(f"{notes}\n\n{BUY_ME_A_COFFEE}\n", encoding="utf-8")
    recheck_main(repo, sha, run)
    verify_tag(repo, tag, sha, create=True)
    subprocess.run([
        "gh", "release", "create", tag, *(str(delivery / name) for name in assets),
        "--repo", os.environ["GITHUB_REPOSITORY"], "--draft", "--verify-tag",
        "--title", f"ScreenDock XR {version}", "--notes-file", str(notes_path),
    ], check=True)
    drafts = [item for item in list_releases(repo) if item["tag_name"] == tag and item["draft"]]
    require(len(drafts) == 1, f"Could not identify one draft release for {tag}.")
    draft = drafts[0]
    uploaded = {asset["name"]: asset["digest"] for asset in draft["assets"] if asset["state"] == "uploaded"}
    require(
        uploaded == {name: f"sha256:{sha256(delivery / name)}" for name in assets},
        "Release draft asset digests do not match the verified delivery.",
    )
    authorize(repo)
    recheck_main(repo, sha, run)
    verify_tag(repo, tag, sha)
    published = api([
        "--method", "PATCH", f"{repo}/releases/{draft['id']}", "-F", "draft=false", "-f", "make_latest=true",
    ])
    require(not published["draft"], "GitHub did not publish the release.")
    print(published["html_url"])


def recheck_main(repo, sha, run):
    current = checked_main_run(repo, sha)
    require(
        (current["id"], current["run_attempt"]) == (run["id"], run["run_attempt"]),
        "The verified Android run changed. Start a new release run.",
    )


def main():
    mode, = sys.argv[1:]
    repo = f"repos/{os.environ['GITHUB_REPOSITORY']}"
    sha = os.environ["GITHUB_SHA"]
    notes = authorize(repo)
    run = checked_main_run(repo, sha)
    if mode == "check":
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print(f"android_run={run['id']}", file=output)
            print(f"android_attempt={run['run_attempt']}", file=output)
    elif mode == "publish":
        require(
            (str(run["id"]), str(run["run_attempt"]))
            == (os.environ["RELEASE_ANDROID_RUN"], os.environ["RELEASE_ANDROID_ATTEMPT"]),
            "The verified Android run changed after the eligibility check.",
        )
        with tempfile.TemporaryDirectory() as folder:
            publish(repo, sha, run, notes, Path(folder))
    else:
        raise ValueError("Expected check or publish.")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release stopped: {error}")
