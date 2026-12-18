# SPDX-License-Identifier: MIT
import struct
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from verify_delivery import ANDROID, BASE_ID, Element, archive_policy, child, elf_policy, viewer_access_policy, xmltree


def manifest_element(tag, children=(), **attrs):
    return Element(tag, {ANDROID + name: value for name, value in attrs.items()}, list(children))


class SuiteManifestTest(unittest.TestCase):
    def manifest(self, viewer, peers):
        filter_ = manifest_element("intent-filter", [
            manifest_element("action", name="android.intent.action.MAIN"),
            manifest_element("category", name="android.intent.category.LAUNCHER"),
        ])
        app = manifest_element("application", [
            manifest_element("activity", [filter_], name=BASE_ID + ".ViewerActivity", exported="true"),
            manifest_element("service", name=BASE_ID + ".peer.ViewerPeerService", exported="true",
                             permission=viewer + ".PEER_ACCESS"),
            manifest_element("service", name=BASE_ID + ".audio.AudioRecoveryService", exported="false",
                             stopWithTask="true", foregroundServiceType="0xa0"),
        ])
        return manifest_element("manifest", [
            manifest_element("uses-permission", name="android.permission.CAMERA"),
            manifest_element("uses-permission", name="android.permission.ACCESS_NETWORK_STATE"),
            manifest_element("uses-permission", name="android.permission.INTERNET"),
            manifest_element("uses-permission", name="android.permission.HEAD_TRACKING"),
            manifest_element("uses-permission", name="android.permission.RECORD_AUDIO"),
            manifest_element("uses-permission", name="android.permission.FOREGROUND_SERVICE"),
            manifest_element("uses-permission", name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"),
            manifest_element("uses-permission", name="android.permission.FOREGROUND_SERVICE_MICROPHONE"),
            manifest_element("uses-permission", name="android.permission.POST_NOTIFICATIONS"),
            manifest_element("uses-permission", name="org.khronos.openxr.permission.OPENXR"),
            manifest_element("uses-permission", name="org.khronos.openxr.permission.OPENXR_SYSTEM"),
            *(manifest_element("uses-permission", name=peer + ".PEER_ACCESS") for peer in peers),
            manifest_element("permission", name=viewer + ".PEER_ACCESS", protectionLevel="0x2"),
            manifest_element("queries", [
                *(manifest_element("package", name=peer) for peer in peers),
                manifest_element("provider", authorities="org.khronos.openxr.runtime_broker;org.khronos.openxr.system_runtime_broker"),
                manifest_element("intent", [manifest_element("action", name="org.khronos.openxr.OpenXRRuntimeService")]),
            ]), app,
        ])

    def setUp(self):
        self.primary = BASE_ID
        self.companion = BASE_ID + ".companion"
        self.viewers = {self.primary, self.companion, BASE_ID + ".companion2"}
        self.tree = self.manifest(self.primary, self.viewers - {self.primary})
        self.app = child(self.tree, "application")

    def assertRejected(self):
        with self.assertRaises(ValueError):
            viewer_access_policy(self.tree, self.app, self.primary)

    def test_only_matching_release_peers_are_visible_and_requested(self):
        for viewer in self.viewers:
            with self.subTest(viewer=viewer):
                peers = self.viewers - {viewer}
                tree = self.manifest(viewer, peers)
                self.assertEqual(set(viewer_access_policy(tree, child(tree, "application"), viewer)),
                                 {"android.permission.CAMERA", "android.permission.ACCESS_NETWORK_STATE",
                                  "android.permission.INTERNET", "android.permission.HEAD_TRACKING",
                                  "android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE",
                                  "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                                  "android.permission.POST_NOTIFICATIONS",
                                  "org.khronos.openxr.permission.OPENXR", "org.khronos.openxr.permission.OPENXR_SYSTEM"}
                                 | {peer + ".PEER_ACCESS" for peer in peers})

    def test_ordinary_permission_or_additional_protection_flags_rejected(self):
        for level in ("0", "1", "0x12"):
            with self.subTest(protection=level):
                child(self.tree, "permission").attrs[ANDROID + "protectionLevel"] = level
                self.assertRejected()

    def test_additional_system_permission_rejected(self):
        self.tree.children.append(manifest_element("uses-permission", name="android.permission.READ_MEDIA_AUDIO"))
        self.assertRejected()

    def test_wildcard_and_debug_peer_queries_rejected(self):
        queries = child(self.tree, "queries")
        queries.children.append(manifest_element("intent"))
        self.assertRejected()
        queries.children.pop()
        queries.children[0].attrs[ANDROID + "name"] += ".debug"
        self.assertRejected()

    def test_missing_service_permission_rejected(self):
        del self.service(".peer.ViewerPeerService").attrs[ANDROID + "permission"]
        self.assertRejected()

    def service(self, suffix):
        return next(item for item in self.app.children if item.get("name") == BASE_ID + suffix)

    def test_exported_capture_service_rejected(self):
        self.service(".audio.AudioRecoveryService").attrs[ANDROID + "exported"] = "true"
        self.assertRejected()

    def test_other_broker_and_service_queries_rejected(self):
        queries = child(self.tree, "queries")
        broker = child(queries, "provider")
        original = broker.get("authorities")
        broker.attrs[ANDROID + "authorities"] += ";extra.provider"
        self.assertRejected()
        broker.attrs[ANDROID + "authorities"] = original
        child(child(queries, "intent"), "action").attrs[ANDROID + "name"] = "android.intent.action.MAIN"
        self.assertRejected()

    def test_peer_service_intent_filter_and_extra_component_rejected(self):
        service = self.service(".peer.ViewerPeerService")
        service.children.append(manifest_element("intent-filter"))
        self.assertRejected()
        service.children.clear()
        self.app.children.append(manifest_element("receiver", name="UnexpectedReceiver"))
        self.assertRejected()


class DeliveryPolicyTest(unittest.TestCase):
    def setUp(self):
        self.elf = bytearray(256)
        self.elf[:6] = b"\x7fELF\x02\x01"
        struct.pack_into("<H", self.elf, 18, 183)
        struct.pack_into("<Q", self.elf, 32, 64)
        struct.pack_into("<HH", self.elf, 54, 56, 1)
        struct.pack_into("<IIQQQQQQ", self.elf, 64, 1, 4, 0, 0, 0, 256, 256, 16384)

    def test_16_kib_elf_load_segment(self):
        elf_policy(self.elf, 183, "arm test segment")

    def test_4_kib_elf_load_segment_rejected(self):
        struct.pack_into("<Q", self.elf, 64 + 48, 4096)
        with self.assertRaisesRegex(ValueError, "16 KiB"):
            elf_policy(self.elf, 183, "misaligned test segment")

    def test_machine_and_load_bounds(self):
        with self.assertRaisesRegex(ValueError, "architecture"):
            elf_policy(self.elf, 62, "wrong machine")
        with self.assertRaisesRegex(ValueError, "Malformed ELF segment"):
            elf_policy(self.elf[:200], 183, "short segment")

    def test_instrumentation_fixture_in_a_secondary_dex_is_rejected(self):
        with TemporaryDirectory() as directory:
            apk = Path(directory) / "viewer.apk"
            with ZipFile(apk, "w") as archive:
                archive.writestr("classes.dex", b"production fixture")
                archive.writestr("classes2.dex", b"export_ui_fixture")
                for abi, machine in (("arm64-v8a", 183), ("x86_64", 62)):
                    struct.pack_into("<H", self.elf, 18, machine)
                    archive.writestr(f"lib/{abi}/libscreendock_xr_usb.so", self.elf)
                    archive.writestr(f"lib/{abi}/libscreendock_xr_head.so", self.elf)
                    archive.writestr(f"lib/{abi}/libopenxr_loader.so", self.elf)
            with self.assertRaisesRegex(ValueError, "Test code packaged in classes2.dex"):
                archive_policy(apk, signed=False)

    def test_aapt2_tracks_siblings_and_boolean_attributes(self):
        tree = """N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    A: package="test.example" (Raw: "test.example")
    E: application (line=3)
      A: http://schemas.android.com/apk/res/android:allowBackup(0x01010280)=false
      E: activity (line=4)
        A: http://schemas.android.com/apk/res/android:exported(0x01010010)=(type 0x12)0xffffffff
    E: uses-sdk (line=6)
      A: http://schemas.android.com/apk/res/android:targetSdkVersion(0x01010270)=36
"""
        with patch("verify_delivery.run", return_value=tree):
            result = xmltree("aapt2", "test.apk", "AndroidManifest.xml")
        self.assertEqual("test.example", result.attrs["package"])
        app, sdk = result.children
        self.assertEqual("false", app.get("allowBackup"))
        self.assertEqual("true", app.children[0].get("exported"))
        self.assertEqual("36", sdk.get("targetSdkVersion"))
