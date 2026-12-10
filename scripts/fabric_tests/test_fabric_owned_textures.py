"""Exact author PNG source projection and optional archive parity; no game."""
from io import BytesIO, StringIO
import json
from struct import pack
import os
from pathlib import Path
import contextlib
from unittest.mock import patch
import unittest
import warnings
from zipfile import ZipFile
import zlib

import test_fabric_handoff as existing
from fabric.route import BUILD, RECEIPT, digest, render_json, scan
import fabric_port

ASSETS = "assets/fixturemod/textures/"
ATLAS = ASSETS + "gui/icons.png"
OVERLAY = ASSETS + "extra/food.png"


def png(red):
    def chunk(kind, data):
        return pack(">I", len(data)) + kind + data + pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0)) +
            chunk(b"IDAT", zlib.compress(bytes([0, red, 120, 13, 255]))) + chunk(b"IEND", b""))


class FabricTextureTests(unittest.TestCase):
    setUp = existing.FabricHandoffTests.setUp
    put = staticmethod(existing.FabricHandoffTests.put)
    cli = existing.FabricHandoffTests.cli
    h1 = existing.FabricHandoffTests.h1
    make_inputs = existing.FabricHandoffTests.make_inputs
    admission = existing.FabricHandoffTests.admission

    def source_assets(self):
        build = self.src / BUILD
        build.write_bytes(build.read_bytes() + b"sourceSets.main.resources.srcDirs += 'packaged'\n")
        files = {"src/main/resources/" + ATLAS: png(5), "packaged/" + OVERLAY: png(9)}
        for name, file in files.items():
            self.put(self.src, name, file)
        return files

    def archive(self, mid, binding, members):
        jar, rec, _ = self.make_inputs(mid, binding)
        out = BytesIO()
        with ZipFile(jar) as src, ZipFile(out, "w") as dest:
            for name in src.namelist():
                dest.writestr(name, src.read(name))
            for name, data in members:
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore", UserWarning)
                    dest.writestr(name, data)
        raw = out.getvalue()
        jar.write_bytes(raw)
        receipt = json.loads(rec.read_bytes())
        receipt["archive"].update(sha256=digest(raw), bytes=len(raw))
        rec.write_bytes(render_json(receipt))
        return self.admission(jar, rec, digest(rec.read_bytes()))

    def test_both_hops_keep_two_author_paths_bytes_and_modes(self):
        files = self.source_assets()
        before = scan(self.src)
        out = self.root / "chain"
        run = self.cli("chain", self.src, out)
        self.assertEqual(run.returncode, 0, run.stderr)
        for tag in ("1.21.1", "26.1.2"):
            tree = scan(out / ("fabric-" + tag))
            for path in files:
                self.assertEqual(tree[path], before[path])
                self.assertNotIn(path, json.loads(tree[RECEIPT].contents)["changes"])
        self.assertEqual(scan(self.src), before)

    def test_unrelated_packaged_assets_not_restricted_by_texture_boundary(self):
        self.source_assets()
        mid, binding = self.h1()
        members = ((ATLAS, png(5)), (OVERLAY, png(9)), (ASSETS + "gui/", b""),
                   (ASSETS + "build-generated/baked_atlas.png", png(255)),
                   (ASSETS + "gui/icons.png.mcmeta", b'{"animation": {}}'),
                   ("assets/unrelated/textures/foreign.png", png(100)))
        proof = self.archive(mid, binding, members)
        actual = self.cli("plan", mid, target="26.1.2", original=self.src, handoff=proof)
        self.assertEqual(actual.returncode, 0, actual.stderr)
        self.assertEqual(json.loads(actual.stdout)["first_hop_build_handoff"]["archive_check"], "STRUCTURE_ONLY")

    def test_rehashed_archive_must_preserve_exact_authored_texture_paths_bytes(self):
        self.source_assets()
        mid, binding = self.h1()
        expected = ((ATLAS, png(5)), (OVERLAY, png(9)))
        dest = self.root / "not-written"
        before = (scan(self.src), scan(mid))
        for members, error in (
            (expected[:1], "missing " + OVERLAY),
            ((expected[0], (OVERLAY, png(10))), "owned texture bytes do not match"),
            (expected + ((ASSETS + "GUI/ICONS.PNG", png(5)),), "nonportable alias"),
            ((expected[0], (OVERLAY + "/", b"")), "nonportable alias"),
            (expected + (expected[1],), "duplicate or nonregular ZIP entry"),
        ):
            with self.subTest(error=error):
                proof = self.archive(mid, binding, members)
                actual = self.cli("port", mid, dest, "26.1.2", self.src, handoff=proof)
                self.assertEqual(actual.returncode, 2, actual.stderr)
                self.assertIn(error, actual.stderr)
                self.assertFalse(dest.exists())
        self.assertEqual((scan(self.src), scan(mid)), before)

    def test_permission_failures_are_not_silent_source_omissions(self):
        self.source_assets()
        target = self.root / "not-written"
        hidden = self.src / "packaged" / ASSETS / "extra"
        incomplete = hidden / "food.png"
        old_read, old_iter = Path.read_bytes, os.scandir

        def denied_file(path):
            if path == incomplete:
                raise PermissionError(13, "permission sentinel for regular file", str(path))
            return old_read(path)

        def denied_listing(path):
            if isinstance(path, (str, os.PathLike)) and Path(path) == hidden:
                raise PermissionError(13, "permission sentinel for directory listing", str(path))
            return old_iter(path)

        args = ["port", "--src", str(self.src), "--to", "1.21.1",
                "--lock", str(self.lock), "--out", str(target)]
        for obj, method, failure, label in (
            (Path, "read_bytes", denied_file, "regular file"),
            (os, "scandir", denied_listing, "directory listing"),
        ):
            with self.subTest(label=label), patch.object(obj, method, failure):
                # Mock only the I/O denial, run the genuine CLI control path
                # and use real os.walk for directory exception propagation.
                stderr = StringIO()
                with contextlib.redirect_stderr(stderr):
                    self.assertEqual(fabric_port.main(args), 2)
                self.assertIn(label, stderr.getvalue())
                if label == "directory listing":
                    self.assertIn("cannot enumerate source directory", stderr.getvalue())
                self.assertFalse(target.exists())

    def test_source_refuses_duplicate_roots_case_alias_corrupt_png_or_unowned_path(self):
        self.source_assets()
        target = self.root / "not-written"
        damaged = bytearray(png(8))
        damaged[-1] ^= 1
        for path, data, expected in (
            ("packaged/" + ATLAS, png(5), "duplicate main resources output path"),
            ("packaged/" + ATLAS.upper(), png(5), "duplicate main resources output path"),
            ("packaged/" + ASSETS + "GUI/unknown.png", png(5), "nonportable texture path"),
            ("packaged/" + ASSETS + "gui/invalid.png", bytes(damaged), "invalid or unsupported authored PNG framing"),
            ("packaged/assets/minecraft/textures/icons.png", png(5), "unreviewed files"),
            ("packaged/" + ASSETS + "gui/unknown.png.mcmeta", b"{}", "unreviewed files"),
        ):
            with self.subTest(path=path):
                leaf = self.put(self.src, path, data)
                run = self.cli("port", self.src, target, "1.21.1")
                self.assertEqual(run.returncode, 2, run.stderr)
                self.assertIn(expected, run.stderr)
                self.assertFalse(target.exists())
                leaf.unlink()


if __name__ == "__main__":
    unittest.main()
