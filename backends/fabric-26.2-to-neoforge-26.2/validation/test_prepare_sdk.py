"""Offline SDK export controls using synthetic archives only."""
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import prepare_sdk as sdk


def archive(**entries):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as jar:
        for name, payload in entries.items():
            jar.writestr(name, payload)
    return out.getvalue()


class SdkClasspathTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def jar(self, name, entries):
        path = self.root / name
        path.write_bytes(archive(**entries))
        return path

    def test_lock_preserves_gradle_order_for_both_sides_and_primary_slot(self):
        markers = ("net/minecraft/resources/Identifier.class", "net/minecraft/world/item/Item.class")
        source = self.jar("source.jar", dict.fromkeys(markers, b"source"))
        target = self.jar("target.jar", dict.fromkeys(markers, b"target"))
        z = self.jar("z.jar", {"demo/Z.class": b"z"})
        a = self.jar("a.jar", {"net/neoforged/fml/ModList.class": b"a"})
        loader = self.jar("loader.jar", {"demo/Loader.class": b"L"})
        api = self.jar("api.jar", {"META-INF/jars/inside.jar": archive(**{"demo/Api.class": b"A"})})
        alias = self.root / "alias.jar"
        alias.write_bytes(z.read_bytes())
        src = [z, api, source, alias, loader, a]
        dst = [z, target, a, alias]

        def export(work, *_):
            files = dst if "neoforge" in work.name else src
            (work / "classpath-spec.json").write_text(json.dumps({"compileClasspath": list(map(str, files))}))

        with patch.object(sdk, "_download_verified", side_effect=[loader, api]), \
                patch.object(sdk, "_copy_wrapper"), patch.object(sdk, "_run_gradle", side_effect=export):
            result = sdk.prepare_sdks(self.root, self.root, self.root, self.root / "home")
        lock = json.loads(Path(result["sdkLock"]).read_bytes())
        for side, position, expected in (("source", 2, [z, api, source, loader, a]), ("target", 1, [z, target, a])):
            self.assertEqual(f"gradle-index-{position}", Path(lock[side]["path"]).parent.name)
            rows = lock[side + "Classpath"]
            rows.insert(position, lock[side])
            self.assertEqual([sdk._sha256(p) for p in expected], [r["sha256"] for r in rows])
            self.assertEqual([p.read_bytes() for p in expected], [(self.root / r["path"]).read_bytes() for r in rows])

    def test_class_ownership_includes_nested_jars_and_deduplicates_exact_archives(self):
        first = self.jar("first.jar", {"demo/Foo.class": b"one"})
        second = self.jar("second.jar", {"demo/Foo.class": b"one", "resource": b"different archive"})
        with self.assertRaisesRegex(ValueError, "Duplicate SDK class demo/Foo.class"):
            sdk._inspect_classpath([first, second])
        for folder in ("jars", "jarjar"):
            container = self.jar("container.jar", {f"META-INF/{folder}/dep.jar": first.read_bytes()})
            self.assertEqual(2, len(sdk._inspect_classpath([container, first, first])))
            with self.assertRaisesRegex(ValueError, "Duplicate SDK class demo/Foo.class"):
                sdk._inspect_classpath([container, second])

    def assert_rejected_direct_and_nested(self, data, reason, *, bad_crc=False):
        direct = self.root / "direct.jar"
        direct.write_bytes(data)
        nested = self.jar("umbrella.jar", {"META-INF/jars/lib.jar": data})
        for path in (direct, nested):
            with self.subTest(path=path.name):
                with self.assertRaises(ValueError) as failure:
                    sdk._inspect_classpath([path])
                if bad_crc:
                    self.assertIsInstance(failure.exception.__cause__, zipfile.BadZipFile)
                    self.assertIn(reason, str(failure.exception.__cause__))
                else:
                    self.assertIn(reason, str(failure.exception))

    def test_duplicate_jar_entries_are_rejected_before_deduplication(self):
        for name in ("demo/Foo.class", "data/config", "META-INF/MANIFEST.MF", "demo/"):
            for first, second in ((b"one", b"two"), (b"two", b"one")):
                with self.subTest(name=name, first=first):
                    out = io.BytesIO()
                    with zipfile.ZipFile(out, "w") as jar:
                        jar.writestr(name, b"" if name.endswith("/") else first)
                        with self.assertWarnsRegex(UserWarning, "Duplicate name"):
                            jar.writestr(name, b"" if name.endswith("/") else second)
                    self.assert_rejected_direct_and_nested(out.getvalue(), f"Duplicate JAR entry: {name}")

    def test_directory_crc_is_checked_before_rejecting_nonempty_payloads(self):
        data = archive(**{"demo/": b"abcdef"})
        self.assert_rejected_direct_and_nested(data, "Non-empty JAR directory: demo/")
        self.assert_rejected_direct_and_nested(data.replace(b"abcdef", b"abcdeX"),
                                               "Bad CRC-32 for file 'demo/'", bad_crc=True)

    def test_directory_payload_cannot_hide_behind_zero_size_and_crc(self):
        def library(method, payload):
            out = io.BytesIO()
            with zipfile.ZipFile(out, "w") as jar:
                jar.writestr("demo/", payload, compress_type=method)
                jar.writestr("demo/Foo.class", b"same")
            return out.getvalue()

        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            genuine = self.root / "genuine.jar"
            genuine.write_bytes(library(method, b""))
            self.assertEqual(1, len(sdk._inspect_classpath([genuine])))
            inconsistent = bytearray(genuine.read_bytes())
            central = struct.unpack_from("<I", inconsistent, len(inconsistent) - 6)[0]
            struct.pack_into("<I", inconsistent, central + 24, 6)
            self.assert_rejected_direct_and_nested(inconsistent, "Non-empty JAR directory: demo/")

            forged = bytearray(library(method, b"abcdef"))
            # The first local and central records both lie. Keep the actual compressed size.
            central = struct.unpack_from("<I", forged, len(forged) - 6)[0]
            for offset in (14, 22, central + 16, central + 24):
                struct.pack_into("<I", forged, offset, 0)
            direct = self.root / "forged.jar"
            direct.write_bytes(forged)
            jars = self.jar("jars.jar", {"META-INF/jars/lib.jar": forged})
            jarjar = self.jar("jarjar.jar", {"META-INF/jarjar/lib.jar": forged})
            double = self.jar("double.jar", {"META-INF/jars/middle.jar": jarjar.read_bytes()})
            for paths in ([direct], [jars], [jarjar], [double], [genuine, jars]):
                with self.subTest(method=method, paths=[p.name for p in paths]):
                    with self.assertRaisesRegex(ValueError, "Non-empty JAR directory: demo/"):
                        sdk._inspect_classpath(paths)

    def test_directory_local_header_and_deflate_boundaries(self):
        path = self.root / "directory.jar"
        stored = archive(**{"demo/": b""})
        for offset in (0, 6, 8, 14, 18, 22):
            with self.subTest(offset=offset), self.assertRaises(ValueError):
                changed = bytearray(stored)
                changed[offset] ^= 1 if offset != 6 else 8
                path.write_bytes(changed)
                sdk._inspect_classpath([path])

        out = io.BytesIO()
        with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as jar:
            jar.writestr("demo/", b"")
        raw = out.getvalue()
        central = struct.unpack_from("<I", raw, len(raw) - 6)[0]
        start = 30 + len("demo/")
        stream = raw[start:central]
        for invalid in (stream[:-1], stream + b"abcdef"):
            # Preserve record boundaries so only the raw DEFLATE stream reveals the error.
            changed = bytearray(raw[:start] + invalid + raw[central:])
            new_central = start + len(invalid)
            struct.pack_into("<I", changed, 18, len(invalid))
            struct.pack_into("<I", changed, new_central + 20, len(invalid))
            struct.pack_into("<I", changed, len(changed) - 6, new_central)
            path.write_bytes(changed)
            with self.subTest(stream=invalid), self.assertRaisesRegex(ValueError, "Incomplete|Trailing"):
                sdk._inspect_classpath([path])

    def zip64_directory(self, method, *, central=False, offset64=False, disk64=False,
                        surplus=b"", trailing=b""):
        out = io.BytesIO()
        with zipfile.ZipFile(out, "w", method) as jar:
            with jar.open("demo/", "w", force_zip64=True):
                pass
        data = bytearray(out.getvalue())
        self.assertEqual((0xFFFFFFFF, 0xFFFFFFFF), struct.unpack_from("<II", data, 18))
        extra = 30 + len("demo/")
        self.assertEqual((1, 16), struct.unpack_from("<HH", data, extra))
        offset = struct.unpack_from("<I", data, len(data) - 6)[0]
        # The sole local record starts at offset zero on disk zero. Keep the outer
        # lengths correct even when the selected extra field is malformed.
        body = data[extra + 4:extra + 20] + bytes(8 * offset64 + 4 * disk64) + surplus
        fields = struct.pack("<HH", 1, len(body)) + body + trailing
        if central:
            # force_zip64 writes small sizes normally in the central directory.
            struct.pack_into("<II", data, offset + 20, 0xFFFFFFFF, 0xFFFFFFFF)
            struct.pack_into("<H", data, offset + 30, len(fields))
            if offset64:
                struct.pack_into("<I", data, offset + 42, 0xFFFFFFFF)
            if disk64:
                struct.pack_into("<H", data, offset + 34, 0xFFFF)
            data[-22:-22] = fields
            struct.pack_into("<I", data, len(data) - 10, 46 + len("demo/") + len(fields))
        else:
            struct.pack_into("<H", data, 28, len(fields))
            data[extra:extra + 20] = fields
            struct.pack_into("<I", data, len(data) - 6, offset + len(fields) - 20)
        return data

    def test_force_zip64_empty_directories(self):
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            for central in (False, True):
                with self.subTest(method=method, central=central):
                    data = self.zip64_directory(method, central=central)
                    direct = self.root / "direct.jar"
                    direct.write_bytes(data)
                    nested = self.jar("umbrella.jar", {"META-INF/jars/lib.jar": data})
                    self.assertEqual(2, len(sdk._inspect_classpath([direct, nested])))
                    self.assertEqual(1, len(sdk._inspect_classpath([nested])))

    def test_zip64_directory_rejects_surplus_and_truncated_extra_headers(self):
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            for central in (False, True):
                with self.subTest(method=method, central=central):
                    data = self.zip64_directory(method, central=central, surplus=b"\x01")
                    self.assert_rejected_direct_and_nested(data, "Invalid JAR directory ZIP64 field length")
                    for length in (1, 2, 3):
                        with self.subTest(length=length):
                            data = self.zip64_directory(method, central=central, trailing=b"\xfe\xca\x00"[:length])
                            self.assert_rejected_direct_and_nested(data, "Truncated JAR directory extra field")

    def test_zip64_central_offset_and_disk_require_exact_lengths(self):
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            for disk64 in (False, True):
                with self.subTest(method=method, disk64=disk64):
                    data = self.zip64_directory(method, central=True, offset64=True, disk64=disk64)
                    direct = self.root / "direct.jar"
                    direct.write_bytes(data)
                    nested = self.jar("umbrella.jar", {"META-INF/jars/lib.jar": data})
                    for path in (direct, nested):
                        self.assertEqual(1, len(sdk._inspect_classpath([path])))
                    bad = self.zip64_directory(method, central=True, offset64=True, disk64=disk64, surplus=b"\x01")
                    self.assert_rejected_direct_and_nested(bad, "Invalid JAR directory ZIP64 field length")

    def test_zip64_directory_rejects_unrequested_sizes_and_missing_disk(self):
        data = self.zip64_directory(zipfile.ZIP_STORED)
        struct.pack_into("<II", data, 18, 0, 0)
        self.assert_rejected_direct_and_nested(data, "Invalid JAR directory ZIP64 field length")
        data = self.zip64_directory(zipfile.ZIP_STORED)
        offset = struct.unpack_from("<I", data, len(data) - 6)[0]
        struct.pack_into("<H", data, offset + 34, 0xFFFF)
        self.assert_rejected_direct_and_nested(data, "Missing JAR directory ZIP64")

    def test_inconsistent_zip64_directory_sizes(self):
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            for central in (False, True):
                for field in (0, 8):
                    with self.subTest(method=method, central=central, field=field):
                        data = self.zip64_directory(method, central=central)
                        data[30 + len("demo/") + 4 + field] ^= 1
                        self.assert_rejected_direct_and_nested(data, "Inconsistent JAR directory header")

    def test_zip64_directory_requires_one_complete_size_field(self):
        extra = 30 + len("demo/")
        for tag, length in ((0xCAFE, 16), (1, 8)):
            with self.subTest(tag=tag, length=length):
                data = self.zip64_directory(zipfile.ZIP_DEFLATED)
                struct.pack_into("<HH", data, extra, tag, length)
                self.assert_rejected_direct_and_nested(data, "Missing JAR directory ZIP64 sizes")

        data = self.zip64_directory(zipfile.ZIP_STORED, central=True)
        offset = struct.unpack_from("<I", data, len(data) - 6)[0]
        data[-22:-22] = data[extra:extra + 20]
        struct.pack_into("<H", data, offset + 30, 40)
        struct.pack_into("<I", data, len(data) - 10, 46 + len("demo/") + 40)
        self.assert_rejected_direct_and_nested(data, "Duplicate JAR directory ZIP64 field")

    def test_directory_data_descriptors(self):
        class StreamingOutput(io.BytesIO):
            def seek(self, *args):
                raise io.UnsupportedOperation("streaming")

        path = self.root / "streaming.jar"
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            out = StreamingOutput()
            with zipfile.ZipFile(out, "w", method) as jar:
                jar.writestr("demo/", b"")
            data = bytearray(out.getvalue())
            if method == zipfile.ZIP_DEFLATED:
                path.write_bytes(data)
                self.assertEqual(1, len(sdk._inspect_classpath([path])))
                data[data.index(b"PK\x07\x08") + 4] ^= 1
            path.write_bytes(data)
            with self.subTest(method=method), self.assertRaises(ValueError):
                sdk._inspect_classpath([path])

    def test_empty_directory_is_valid_and_part_of_jij_membership(self):
        entries = {"demo/Foo.class": b"same", "demo/": b""}
        direct = self.jar("direct.jar", entries)
        same = archive(**{"demo/": b"", "demo/Foo.class": b"same"})
        nested = self.jar("umbrella.jar", {"META-INF/jars/lib.jar": same})
        self.assertEqual(2, len(sdk._inspect_classpath([direct, nested])))
        changed = archive(**{"other/": b"", "demo/Foo.class": b"same"})
        nested = self.jar("umbrella.jar", {"META-INF/jars/lib.jar": changed})
        with self.assertRaisesRegex(ValueError, "Duplicate SDK class demo/Foo.class"):
            sdk._inspect_classpath([direct, nested])

    def test_nested_jij_deduplicates_reordered_loom_manifest_but_rejects_changes(self):
        mf_a = (
            "Manifest-Version: 1.0\r\n"
            "Fabric-Loom-Client-Only-Entries: a/ClientA.class;b/ClientB.class\r\n"
            "Fabric-Loom-Split-Environment: true\r\n\r\n"
        ).encode("utf-8")
        mf_b = (
            "Manifest-Version: 1.0\r\n"
            "Fabric-Loom-Client-Only-Entries: b/ClientB.class;\r\n a/ClientA.class\r\n"
            "Fabric-Loom-Split-Environment: true\r\n\r\n"
        ).encode("utf-8")
        mf_diff = (
            "Manifest-Version: 1.0\r\n"
            "Fabric-Loom-Client-Only-Entries: a/ClientA.class\r\n"
            "Fabric-Loom-Split-Environment: true\r\n\r\n"
        ).encode("utf-8")
        direct = self.jar("mod-direct.jar", {"demo/Bar.class": b"same", "META-INF/MANIFEST.MF": mf_a})
        nested_same = archive(**{"demo/Bar.class": b"same", "META-INF/MANIFEST.MF": mf_b})
        nested_diff = archive(**{"demo/Bar.class": b"same", "META-INF/MANIFEST.MF": mf_diff})
        umbrella_ok = self.jar("fabric-api.jar", {"META-INF/jars/mod-direct.jar": nested_same})
        umbrella_bad = self.jar("fabric-api-bad.jar", {"META-INF/jars/mod-direct.jar": nested_diff})
        self.assertEqual(2, len(sdk._inspect_classpath([umbrella_ok, direct])))
        with self.assertRaisesRegex(ValueError, "Duplicate SDK class demo/Bar.class"):
            sdk._inspect_classpath([umbrella_bad, direct])

    def test_resource_only_jars_are_valid_but_invalid_entries_are_fatal(self):
        valid = self.jar("resource.jar", {"metadata": b"test"})
        self.assertEqual(1, len(sdk._inspect_classpath([valid])))
        bad = self.root / "broken.jar"
        bad.write_bytes(b"not a zip")
        truncated = self.jar("crc.jar", {"demo/A.class": b"original"})
        truncated.write_bytes(truncated.read_bytes().replace(b"original", b"modified"))
        nested = self.jar("nested.jar", {"META-INF/jarjar/bad.jar": bad.read_bytes()})
        for path in (bad, self.root / "missing.jar", self.root, self.jar("empty.jar", {}), truncated, nested):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, path.name):
                sdk._inspect_classpath([valid, path])
        with patch.object(zipfile, "ZipFile", side_effect=PermissionError("denied")):
            with self.assertRaisesRegex(ValueError, "resource.jar"):
                sdk._inspect_classpath([valid])

    def test_missing_pin_is_not_prepended_to_the_export(self):
        primary = self.jar("main.jar", {"demo/Main.class": b"m"})
        pin = self.jar("pin.jar", {"demo/Pin.class": b"p"})
        with self.assertRaisesRegex(ValueError, "pin.jar"):
            sdk._collect_classpath_libs([primary], self.root / "libs", self.root / "out.jar",
                                        ("demo/Main.class",), (pin,))

    def test_predicate_versions_match_the_sdk_recipe_and_profile(self):
        component = Path(__file__).resolve().parents[1]
        values = next((component / "src/main").rglob("FabricToNeo262Values.kt")).read_text(encoding="utf-8")
        version = json.loads((component / "component.json").read_bytes())["profiles"][0]["loaderVersion"]
        self.assertIn(f'const val LOADER = "{version}"', values)
        for key, (name, url, _) in zip(("LOADER", "API"), sdk.PINNED_SOURCE_MAVEN, strict=True):
            pin = url.split("/")[-2]
            self.assertIn(f'const val {key} = "{pin}"', values)
            self.assertTrue(name.endswith(f"-{pin}.jar"))
            self.assertIn(f':{pin}"', Path(sdk.__file__).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
