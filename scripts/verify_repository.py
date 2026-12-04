# SPDX-License-Identifier: MIT
"""Validate the reviewed dependency graph and publish build/license provenance."""

import argparse
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
from xml.etree import ElementTree

from verify_delivery import ROOT, require, sha256


INVENTORY = ROOT / "docs/dependencies.json"
WRAPPER_JAR = "gradle/wrapper/gradle-wrapper.jar"
VERIFICATION = ROOT / "gradle/verification-metadata.xml"
GRADLE_URL = "https\\://services.gradle.org/distributions/gradle-8.13-bin.zip"
GRADLE_SHA = "20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78"
WRAPPER_SHA = "81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f"
ALLOWED_LICENSES = {"Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "ISC", "MIT"}
SOURCE_DIR = "compliance/runtime-sources"
TOOLS = {
    "temurin": "21.0.10+7",
    "androidGradlePlugin": "8.13.2",
    "kotlin": "2.2.21",
    "gradle": "8.13",
    "gradleDistributionSha256": GRADLE_SHA,
    "compileAndTargetSdk": 36,
    "androidBuildTools": "36.0.0",
    "androidCommandLineTools": "19.0",
    "androidCommandLineToolsSha256": "7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee",
    "ndk": "29.0.14206865",
    "cmake": "3.22.1",
    "androidEmulatorBuild": 14214601,
}


def inventory():
    items = json.loads(INVENTORY.read_text(encoding="utf-8"))
    require(items["schema_version"] == 1, "Unknown dependency inventory schema")
    coordinates = set()
    for entry in items["jvm"]:
        coordinate = entry["coordinate"]
        require(re.fullmatch(r"[\w.-]+:[\w.-]+:[\w.-]+", coordinate), f"Unpinned coordinate {coordinate}")
        require(coordinate not in coordinates, f"Duplicate reviewed coordinate {coordinate}")
        coordinates.add(coordinate)
        require(entry["spdx"] in ALLOWED_LICENSES, f"Disallowed license for {coordinate}")
        require(entry["packaging"] in {"aar", "jar", "metadata"}, f"Unknown packaging for {coordinate}")
        require(entry["source"].startswith("https://") and entry["distribution"].startswith("https://"),
                f"Missing public source/distribution for {coordinate}")
        require(re.fullmatch(r"[a-f0-9]{64}", entry["distribution_sha256"]),
                f"Unpinned distribution artifact for {coordinate}")
        require(entry["source_archive"].startswith("https://"), f"Missing exact-version source for {coordinate}")
        require(re.fullmatch(r"[a-f0-9]{64}", entry["source_sha256"]), f"Unpinned source archive for {coordinate}")
        require((ROOT / entry["license_text"]).is_file(), f"Missing license text for {coordinate}")
        for path in entry["notices"]:
            require((ROOT / path).is_file(), f"Missing notice file {path}")
    for entry in items["native_libraries"]:
        require(entry["spdx"] in ALLOWED_LICENSES, f"Disallowed license for {entry['name']}")
        require(entry["abis"] and (ROOT / entry["license_text"]).is_file(),
                f"Missing native dependency data for {entry['name']}")
        if "coordinate" in entry:
            require(entry["coordinate"] in coordinates, f"Unreviewed native distribution for {entry['name']}")
        else:
            require((ROOT / entry["source"]).is_dir(), f"Missing native source for {entry['name']}")
    return items


def release_commit(root):
    require((root / ".git").exists(), "Release packaging requires a Git checkout")
    changes = subprocess.check_output(
        ["git", "status", "--porcelain", "-z", "--untracked-files=all"], cwd=root,
    )
    require(not changes, "Release packaging requires a clean checkout, including staged and untracked files")
    return subprocess.check_output(["git", "rev-parse", "--verify", "HEAD^{commit}"], cwd=root, text=True).strip()


def project_archive(root, commit):
    return subprocess.check_output(["git", "archive", "--format=tar", commit], cwd=root)


def published_source_path(entry):
    return f"{SOURCE_DIR}/{entry['coordinate'].replace(':', '/')}/{entry['source_archive'].rsplit('/', 1)[1]}"


def project_files(root):
    if (root / ".git").exists():
        names = subprocess.check_output(
            ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"], cwd=root,
        )
        return [name for name in names.decode("utf-8").split("\x00") if name and (root / name).is_file()]
    # A release source archive has no Git index. Exclude local build products and check
    # its bundled Maven sources against the inventory separately.
    names = []
    for directory, subdirs, files in os.walk(root):
        relative = Path(directory).relative_to(root)
        subdirs[:] = [name for name in subdirs if name not in {
            ".gradle", ".cxx", ".idea", ".kotlin", "__pycache__", "build",
        } and (relative / name).as_posix() not in {SOURCE_DIR, "out", "unsigned", "aligned", "signed", "delivery"}]
        names.extend((relative / name).as_posix() for name in files if relative != Path(".") or name != "local.properties")
    return names


def verify_static():
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text(encoding="ascii")
    require(f"distributionUrl={GRADLE_URL}\n" in wrapper, "Gradle distribution has changed")
    require(f"distributionSha256Sum={GRADLE_SHA}\n" in wrapper, "Invalid Gradle distribution checksum")
    require(sha256(ROOT / WRAPPER_JAR) == WRAPPER_SHA, "Invalid Gradle wrapper SHA-256")
    require((ROOT / "app/gradle.lockfile").is_file(), "Missing app dependency lock")
    require((ROOT / "THIRD_PARTY_NOTICES.md").is_file(), "Missing third-party notices")
    require("MIT License" in (ROOT / "LICENSE").read_text(encoding="utf-8"), "Missing root MIT license")
    metadata = ElementTree.parse(VERIFICATION)
    require(metadata.findtext("./{*}configuration/{*}verify-metadata") == "true",
            "Verify Gradle metadata and artifacts")
    require(not metadata.findall(".//{*}trusted-artifacts/{*}trust"), "Wildcard Gradle artifact trust")
    for path in project_files(ROOT):
        lower = path.lower()
        if path != WRAPPER_JAR:
            require(not lower.endswith((".jks", ".keystore", ".p12", ".pfx", ".apk", ".aab",
                                        ".aar", ".so", ".jar", ".dll", ".dex", ".class")),
                    f"Unchecked tracked executable or secret: {path}")
        require(not lower.endswith(("local.properties", "store-password.txt", "key-password.txt")),
                f"Local configuration or credential in the source bundle: {path}")
        if lower.startswith("app/src/main/") and lower.endswith((".kt", ".java", ".cpp", ".c", ".h")):
            source = (ROOT / path).read_text(encoding="utf-8")
            require(not re.search(r"SPDX-License-Identifier:\s*(?:A?GPL|LGPL)", source),
                    f"Unapproved license in {path}")
    entries = inventory()["jvm"]
    if not (ROOT / ".git").exists():
        verify_extracted_sources(ROOT, entries)


def verify_extracted_sources(root, entries):
    directory = root / SOURCE_DIR
    require(directory.is_dir(), f"Missing bundled runtime sources: {SOURCE_DIR}")
    expected = {published_source_path(entry): entry["source_sha256"] for entry in entries}
    actual = {p.relative_to(root).as_posix(): sha256(p) for p in directory.rglob("*") if p.is_file()}
    require(actual == expected, "Bundled runtime sources differ from the dependency inventory")


def verified_artifact_hashes():
    hashes = {}
    for component in ElementTree.parse(VERIFICATION).findall("./{*}components/{*}component"):
        coordinate = ":".join(component.attrib[name] for name in ("group", "name", "version"))
        hashes[coordinate] = {
            artifact.attrib["name"]: [digest.attrib["value"] for digest in artifact.findall("./{*}sha256")]
            for artifact in component.findall("./{*}artifact")
        }
    return hashes


def component_package(entry, hashes):
    coordinate = entry["coordinate"]
    group, name, version = coordinate.split(":")
    package_type = entry["packaging"]
    recorded = hashes.get(coordinate, {})
    terms = (".pom", ".module") if package_type == "metadata" else ("." + package_type,)
    artifacts = {artifact: checksums for artifact, checksums in recorded.items()
                 if artifact.endswith(terms) and not artifact.endswith(("-sources.jar", "-javadoc.jar"))}
    require(artifacts and all(len(checksums) == 1 and re.fullmatch(r"[a-f0-9]{64}", checksums[0])
                              for checksums in artifacts.values()),
            f"Missing canonical Gradle binary/metadata SHA-256 for {coordinate}")
    require([entry["distribution_sha256"]] in artifacts.values(),
            f"Canonical distribution differs from Gradle verification data for {coordinate}")
    return {
        "type": "library",
        "bom-ref": f"pkg:maven/{group}/{name}@{version}",
        "group": group,
        "name": name,
        "version": version,
        "purl": f"pkg:maven/{group}/{name}@{version}",
        "licenses": [{"license": {"id": entry["spdx"]}}],
        "externalReferences": [
            {"type": "distribution", "url": entry["distribution"],
             "hashes": [{"alg": "SHA-256", "content": entry["distribution_sha256"]}]},
            {"type": "website", "url": entry["source"]},
            {"type": "source-distribution", "url": entry["source_archive"],
             "hashes": [{"alg": "SHA-256", "content": entry["source_sha256"]}]},
        ],
        "properties": [
            {"name": "screendock-xr:gradle-artifact-sha256", "value": f"{artifact} {checksums[0]}"}
            for artifact, checksums in sorted(artifacts.items())
        ],
    }


def runtime_report(graph):
    items = inventory()
    approved = {item["coordinate"]: item for item in items["jvm"]}
    actual = set(graph.read_text(encoding="utf-8").splitlines()) - {""}
    require(actual == approved.keys(),
            f"Runtime inventory changed. New: {sorted(actual - approved.keys())}"
            f"\nStale: {sorted(approved.keys() - actual)}")
    hashes = verified_artifact_hashes()
    jvm = [component_package(approved[coordinate], hashes) for coordinate in sorted(actual)]
    # Attribute native payloads from a Maven distribution to its exact released component.
    for component in jvm:
        coordinate = f"{component['group']}:{component['name']}:{component['version']}"
        for payload in items["native_libraries"]:
            if payload.get("coordinate") == coordinate:
                component["properties"].extend(
                    {"name": "screendock-xr:native-library", "value": f"lib/{abi}/{payload['name']}"}
                    for abi in payload["abis"]
                )
    version = project_version()
    native = [{
        "type": "library", "name": entry["name"], "version": version,
        "licenses": [{"license": {"id": entry["spdx"]}}],
        "properties": [
            {"name": "screendock-xr:source-path", "value": entry["source"]},
            {"name": "screendock-xr:abis", "value": ", ".join(entry["abis"])},
        ],
    } for entry in items["native_libraries"] if "coordinate" not in entry]
    return {
        "bomFormat": "CycloneDX", "specVersion": "1.6", "version": 1,
        "metadata": {"component": {
            "type": "application", "name": "ScreenDock XR", "version": version,
            "licenses": [{"license": {"id": "MIT"}}],
        }},
        "components": native + jvm,
    }


def project_version():
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    versions = re.findall(r'^\s*versionName = "(\d+\.\d+\.\d+)"\s*$', gradle, re.M)
    require(len(versions) == 1, "Expected one release version in app/build.gradle.kts")
    version = versions[0]
    require(os.getenv("SCREENDOCK_XR_VERSION_NAME", version) == version,
            "Release version differs from app/build.gradle.kts")
    return version


def member_identity(archive, member):
    if member.isdir():
        return ("directory",)
    require(member.isfile(), f"Unexpected source bundle member type: {member.name}")
    with archive.extractfile(member) as contents:
        return (bool(member.mode & 0o111), hashlib.file_digest(contents, "sha256").hexdigest())


def verify_source_bundle(path, commit, git_tar, sources):
    with tarfile.open(fileobj=BytesIO(git_tar), mode="r:") as project:
        expected = {member.name: member_identity(project, member) for member in project}
    for entry in sources:
        name = published_source_path(entry)
        require(name not in expected, f"Overlapping source archive member: {name}")
        expected[name] = (False, entry["source_sha256"])
    with tarfile.open(path, mode="r|gz") as bundle:
        for member in bundle:
            require(member.name in expected and member_identity(bundle, member) == expected.pop(member.name),
                    f"Bundle contents differ from {commit}: {member.name}")
        require(bundle.pax_headers.get("comment") == commit, "Source bundle records a different Git commit")
    require(not expected, f"Source bundle is missing files from {commit}")


def build_provenance(apk_report, source, source_bundle):
    require(re.fullmatch(r"[a-f0-9]{40}", source), "Expected a full Git commit SHA")
    require(release_commit(ROOT) == source, "Provenance commit differs from the checkout")
    items = inventory()
    verify_source_bundle(source_bundle, source, project_archive(ROOT, source), items["jvm"])
    return {
        "sourceCommit": source,
        "reviewedDroidDeckReference": items["droiddeck_reference_commit"],
        "repository": f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}",
        "actionsRun": f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}",
        "actionsRunAttempt": int(os.environ["GITHUB_RUN_ATTEMPT"]),
        "toolchain": TOOLS,
        "sourceAndCompliance": {"file": source_bundle.name, "sha256": sha256(source_bundle)},
        "dependencyInventorySha256": sha256(INVENTORY),
        "viewers": json.loads(apk_report.read_text(encoding="utf-8")),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--static", action="store_true")
    mode.add_argument("--runtime", type=Path)
    mode.add_argument("--provenance", type=Path)
    parser.add_argument("--source")
    parser.add_argument("--source-bundle", type=Path)
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    if args.static:
        verify_static()
        return
    require(args.report is not None, "Pass --report to write the output")
    if args.runtime:
        value = runtime_report(args.runtime)
    else:
        require(args.source and args.source_bundle, "Build provenance requires --source and --source-bundle")
        value = build_provenance(args.provenance, args.source, args.source_bundle)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except ValueError as failure:
        raise SystemExit(str(failure)) from failure
