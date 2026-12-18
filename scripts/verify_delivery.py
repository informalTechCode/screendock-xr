# SPDX-License-Identifier: MIT
"""Inspect assembled APKs and produce independently verifiable delivery metadata."""

import argparse
from dataclasses import dataclass, field
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
from zipfile import ZIP_STORED, ZipFile


ROOT = Path(__file__).resolve().parent.parent
ANDROID = "http://schemas.android.com/apk/res/android:"
BASE_ID = "io.github.informaltechcode.quietview"
VARIANTS = {
    "primary": (BASE_ID, "ScreenDock XR"),
    "companion": (BASE_ID + ".companion", "ScreenDock XR Companion"),
    "companion2": (BASE_ID + ".companion2", "ScreenDock XR Companion 2"),
}
ABI_MACHINES = {"arm64-v8a": 183, "x86_64": 62}
VIEWER_PERMISSIONS = ("android.permission.CAMERA", "android.permission.ACCESS_NETWORK_STATE",
                      "android.permission.INTERNET", "android.permission.HEAD_TRACKING",
                      "android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE",
                      "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                      "android.permission.POST_NOTIFICATIONS",
                      "org.khronos.openxr.permission.OPENXR", "org.khronos.openxr.permission.OPENXR_SYSTEM")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def run(executable, *args):
    return subprocess.run(
        [str(executable), *map(str, args)], check=True, capture_output=True,
        encoding="utf-8", errors="replace",
    ).stdout


def sha256(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


@dataclass
class Element:
    name: str
    attrs: dict = field(default_factory=dict)
    children: list = field(default_factory=list)

    def get(self, name, default=None):
        return self.attrs.get(ANDROID + name, default)


def xmltree(aapt2, apk, entry):
    output = run(aapt2, "dump", "xmltree", "--file", entry, apk)
    scopes = [(-1, Element("document"))]
    for line in output.splitlines():
        content = line.lstrip()
        indent = len(line) - len(content)
        if content.startswith("E: "):
            while scopes[-1][0] >= indent:
                scopes.pop()
            element = Element(content[3:].partition(" ")[0])
            scopes[-1][1].children.append(element)
            scopes.append((indent, element))
        elif content.startswith("A: "):
            attr, _, value = content[3:].partition("=")
            name = attr.partition("(")[0]
            if value.startswith('"'):
                value = value[1:].partition('"')[0]
            if value.startswith("(type 0x12)"):
                value = "false" if int(value.partition(")")[2].strip(), 0) == 0 else "true"
            scopes[-1][1].attrs[name] = value
    require(len(scopes[0][1].children) == 1, f"Invalid compiled XML in {entry}")
    return scopes[0][1].children[0]


def child(element, name):
    matches = [item for item in element.children if item.name == name]
    require(len(matches) == 1, f"Expected one {name} in {element.name}")
    return matches[0]


def backup_rules(aapt2, apk, resource_id):
    output = run(aapt2, "dump", "resources", apk)
    resource = re.search(
        rf"resource\s+(?:0x)?{re.escape(resource_id.removeprefix('@0x'))}\s+\S+[^\r\n]*"
        r"\r?\n[^\r\n]*\(file\)\s+(res/[^\s]+)", output,
    )
    require(resource is not None, "Missing data extraction rules XML")
    rules = xmltree(aapt2, apk, resource.group(1))
    require(rules.name == "data-extraction-rules", "Unexpected backup rule root")
    domains = {"root", "file", "database", "sharedpref", "external",
               "device_root", "device_file", "device_database", "device_sharedpref"}
    for scope in ("cloud-backup", "device-transfer"):
        exclusions = child(rules, scope).children
        found = {item.attrs.get("domain") for item in exclusions
                 if item.name == "exclude" and item.attrs.get("path") == "."}
        require(len(exclusions) == len(found) and domains <= found,
                f"Incomplete exclusions in {scope}")


def viewer_access_policy(manifest, app, expected_id):
    viewer_ids = {package for package, _ in VARIANTS.values()}
    require(expected_id in viewer_ids, "Unrecognized release viewer")
    peers = viewer_ids - {expected_id}
    own_permission = f"{expected_id}.PEER_ACCESS"
    peer_permissions = [f"{package}.PEER_ACCESS" for package in peers]
    requested = [item for item in manifest.children if item.name.startswith("uses-permission")]
    permissions = sorted(item.get("name", "") for item in requested)
    require(permissions == sorted((*VIEWER_PERMISSIONS, *peer_permissions)) and
            all(item.name == "uses-permission" and set(item.attrs) == {ANDROID + "name"} for item in requested),
            f"Unexpected viewer permissions: {permissions}")

    declaration = child(manifest, "permission")
    # aapt2 represents the compiled signature protection level as the integer 2.
    protection = declaration.get("protectionLevel", "").rsplit(")", 1)[-1].strip()
    require(declaration.get("name") == own_permission and int(protection or "-1", 0) == 2,
            "Peer permission must belong to the viewer and have signature-only protection")
    require(not any(item.name in {"permission-tree", "permission-group", "instrumentation"}
                    for item in manifest.children), "Unexpected manifest declaration")
    queries = child(manifest, "queries")
    require(len(queries.children) == len(peers) + 2 and
            {item.get("name") for item in queries.children if item.name == "package"} == peers,
            "Unexpected viewer package visibility")
    broker = child(queries, "provider")
    require(broker.attrs == {ANDROID + "authorities": "org.khronos.openxr.runtime_broker;org.khronos.openxr.system_runtime_broker"}
            and not broker.children, "Unexpected OpenXR broker visibility")
    intent = child(queries, "intent")
    action = child(intent, "action")
    require(not intent.attrs and len(intent.children) == 1 and not action.children and
            action.attrs == {ANDROID + "name": "org.khronos.openxr.OpenXRRuntimeService"},
            "Only the OpenXR runtime service may be queried by intent")

    components = {"activity", "activity-alias", "service", "receiver", "provider"}
    entries = [item for item in app.children if item.name in components]
    activity = child(app, "activity")
    services = {item.get("name"): item for item in entries if item.name == "service"}
    require(len(entries) == 3 and activity.get("exported") == "true" and
            activity.get("name") == f"{BASE_ID}.ViewerActivity", "Unexpected viewer components")
    filters = child(activity, "intent-filter")
    require(sorted((item.name, item.get("name", "")) for item in filters.children) == [
        ("action", "android.intent.action.MAIN"), ("category", "android.intent.category.LAUNCHER"),
    ], "Launcher intent filter must only expose the standard launcher")
    service = services.get(f"{BASE_ID}.peer.ViewerPeerService")
    require(service is not None and service.get("exported") == "true" and
            service.get("permission") == own_permission and not service.children, "Unexpected peer service exposure")
    recovery = services.get(f"{BASE_ID}.audio.AudioRecoveryService")
    # The compiled mediaProjection (0x20) and microphone (0x80) flags are additive.
    require(recovery is not None and recovery.get("exported") == "false" and recovery.get("stopWithTask") == "true"
            and int(recovery.get("foregroundServiceType", "0"), 0) == 0xa0 and not recovery.children,
            "Audio recovery must be a private, task-scoped screen and microphone service")
    return permissions


def manifest_policy(aapt2, apk, expected_id, expected_label, expected_code, expected_version):
    manifest = xmltree(aapt2, apk, "AndroidManifest.xml")
    require(manifest.name == "manifest", "Unexpected compiled manifest root")
    require(manifest.attrs.get("package") == expected_id, f"Wrong package for {apk.name}")
    require(int(manifest.get("versionCode"), 0) == expected_code, f"Wrong version code for {apk.name}")
    require(manifest.get("versionName") == expected_version, f"Wrong version name for {apk.name}")
    sdk = child(manifest, "uses-sdk")
    require(int(sdk.get("minSdkVersion"), 0) == 29 and int(sdk.get("targetSdkVersion"), 0) == 36,
            "Viewer min/target SDK policy changed")
    app = child(manifest, "application")
    permissions = viewer_access_policy(manifest, app, expected_id)
    require(app.get("allowBackup") == "false", "Backup is enabled")
    require(app.get("fullBackupContent") == "false", "Legacy backup is enabled")
    require(app.get("allowAudioPlaybackCapture") == "false", "Audio playback capture is enabled")
    require(app.get("extractNativeLibs") == "false", "Viewer must load aligned native libraries from the APK")
    require(app.get("debuggable", "false") == "false", "Viewer is debuggable")
    require(app.get("profileable", "false") == "false" and
            not any(item.name == "profileable" for item in app.children), "Viewer is profileable")
    require(not app.get("sharedUserId") and not manifest.get("sharedUserId"), "Shared application UID")
    backup_rules(aapt2, apk, app.get("dataExtractionRules", ""))
    libraries = [item for item in app.children if item.name == "uses-library"]
    require(len(libraries) == 1 and libraries[0].get("name") == "com.android.extensions.xr" and
            libraries[0].get("required") == "false", "Unexpected installed viewer library requirements")
    native_runtime = child(app, "uses-native-library")
    require(native_runtime.get("name") == "libopenxr.google.so" and native_runtime.get("required") == "false",
            "Only the optional installed Android XR native runtime may be used")
    badging = run(aapt2, "dump", "badging", apk)
    require(f"application-label:'{expected_label}'" in badging, f"Wrong launcher label for {apk.name}")
    return {"package": expected_id, "versionName": expected_version, "versionCode": expected_code,
            "permissions": permissions}


def elf_policy(blob, machine, name):
    require(len(blob) >= 64 and blob[:6] == b"\x7fELF\x02\x01", f"Invalid 64-bit ELF {name}")
    require(struct.unpack_from("<H", blob, 18)[0] == machine, f"Wrong ELF architecture {name}")
    program_offset = struct.unpack_from("<Q", blob, 32)[0]
    entry_size, count = struct.unpack_from("<HH", blob, 54)
    require(entry_size >= 56 and count > 0 and program_offset + count * entry_size <= len(blob),
            f"Invalid ELF program table {name}")
    loads = 0
    for index in range(count):
        offset = program_offset + index * entry_size
        kind, _, file_offset, addr, _, file_size, mem_size, align = struct.unpack_from("<IIQQQQQQ", blob, offset)
        if kind == 1:
            loads += 1
            require(align >= 16384 and align & (align - 1) == 0 and file_offset % align == addr % align,
                    f"ELF segment is not 16 KiB compatible in {name}")
            require(file_size <= mem_size and file_offset + file_size <= len(blob), f"Malformed ELF segment in {name}")
    require(loads > 0, f"No ELF load segments in {name}")


def archive_policy(apk, signed):
    inventory = json.loads((ROOT / "docs/dependencies.json").read_text(encoding="utf-8"))
    policies = {entry["name"]: entry for entry in inventory["native_libraries"]}
    expected = {f"lib/{abi}/{name}" for name, policy in policies.items() for abi in policy["abis"]}
    runtimes = {}
    with ZipFile(apk) as archive:
        names = archive.namelist()
        require(len(set(names)) == len(names), "APK contains duplicate entries")
        require("classes.dex" in names, "APK is missing its primary DEX file")
        if not signed:
            with apk.open("rb") as file:
                file.seek(archive.start_dir - 16)
                require(file.read(16) != b"APK Sig Block 42", "Unexpected signing block in an unsigned APK")
            require(not any(re.fullmatch(r"META-INF/[^/]+\.(?:SF|RSA|DSA|EC)", name, re.I) for name in names),
                    "Unexpected JAR signature in an unsigned APK")
        actual = {name for name in names if name.startswith("lib/") or name.endswith(".so")}
        require(actual == expected, f"Unexpected APK native payloads: {sorted(actual ^ expected)}")
        for name in sorted(actual):
            require(archive.getinfo(name).compress_type == ZIP_STORED, f"Native library is compressed: {name}")
            content = archive.read(name)
            abi = name.split("/")[1]
            elf_policy(content, ABI_MACHINES[abi], name)
            runtimes[name] = {"abi": abi, "sha256": hashlib.sha256(content).hexdigest()}
        for name in names:
            require(not name.endswith((".jks", ".keystore", ".p12", ".apk", ".aar")), f"Forbidden asset: {name}")
            if re.fullmatch(r"classes\d*\.dex", name):
                dex = archive.read(name)
                for marker in (b"export_ui_fixture", b"viewerLaunchAndFiveDisplayControls", b"Lorg/junit/Test;"):
                    require(marker not in dex, f"Test code packaged in {name}: {marker.decode()}")
                for code in (b"Landroid/webkit/WebView;", b"Landroid/media/MediaRecorder;",
                             b"Landroid/media/MediaMuxer;", b"Landroid/hardware/camera2/CameraManager;"):
                    require(code not in dex, f"Forbidden viewer API {code.decode()} in {name}")
    return runtimes


def verify_certificate(apksigner, apk):
    # Check the v2 block as well as the scheme selected on the supported API floor.
    result = run(apksigner, "verify", "--verbose", "--print-certs", "--min-sdk-version", "24", apk)
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$", result, re.M)
    pinned = (ROOT / ".github/release-certificate.sha256").read_text(encoding="ascii").strip()
    require(certificates == [pinned], f"Wrong signing certificate for {apk.name}")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in result,
            "APK Signature Scheme v2 is required")
    return pinned


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", required=True, type=Path)
    parser.add_argument("--version-code", required=True, type=int)
    parser.add_argument("--version-name", required=True)
    for variant in VARIANTS:
        parser.add_argument("--" + variant, required=True, type=Path)
    parser.add_argument("--signed", action="store_true")
    parser.add_argument("--report", required=True, type=Path)
    args = parser.parse_args()
    tools = args.sdk / "build-tools/36.0.0"
    windows = tools.joinpath("aapt2.exe").exists()
    aapt2 = tools / ("aapt2.exe" if windows else "aapt2")
    zipalign = tools / ("zipalign.exe" if windows else "zipalign")
    apksigner = tools / ("apksigner.bat" if windows else "apksigner")
    report = {}
    for variant, (expected_id, expected_label) in VARIANTS.items():
        apk = getattr(args, variant)
        info = manifest_policy(aapt2, apk, expected_id, expected_label, args.version_code, args.version_name)
        info["nativeLibraries"] = archive_policy(apk, args.signed)
        run(zipalign, "-c", "-P", 16, 4, apk)
        if args.signed:
            info["certificateSha256"] = verify_certificate(apksigner, apk)
        info["sha256"] = sha256(apk)
        report[apk.name] = info
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as failure:
        raise SystemExit(failure.stdout + failure.stderr) from failure
    except ValueError as failure:
        raise SystemExit(str(failure)) from failure
