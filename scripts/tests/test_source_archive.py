import hashlib
import sys
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_source_archive as archive


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        root = Path(work.name)
        self.source = root / "src"
        self.source.mkdir()
        self.zip = root / "pin.zip"
        self.pin = dict(repository="https://github.com/example/demo", commit="e" * 40)
        self.files = {"build.gradle": b"java\r\n", "common/F.java": b"class F {}\n", "logo.png": b"binary\r\n"}
        for path, data in self.files.items():
            target = self.source / path
            target.parent.mkdir(exist_ok=True)
            target.write_bytes(data)
        self.pin["tree"] = archive.tree_id({
            "build.gradle": (b"100644", archive.object_id(b"blob", b"java\n")),
            "common": {"F.java": (b"100644", archive.object_id(b"blob", self.files["common/F.java"]))},
            "logo.png": (b"100644", archive.object_id(b"blob", self.files["logo.png"]))
        }).hex()
        self.write_zip()

    def write_zip(self):
        with ZipFile(self.zip, "w") as z:
            z.comment = self.pin["commit"].encode()
            for path, data in self.files.items():
                z.writestr("demo-" + self.pin["commit"] + "/" + path, data)
        self.pin["archiveSha256"] = hashlib.sha256(self.zip.read_bytes()).hexdigest()

    def verify(self):
        return archive.verify(self.source, self.zip, self.pin)

    def test_agrees_with_pinned_blob_ids_and_keeps_binary_bytes(self):
        result = self.verify()
        self.assertEqual(["build.gradle"], result["normalized"])
        self.assertEqual(3, result["fileCount"])
        self.assertEqual(result["files"]["logo.png"]["sha256"], result["files"]["logo.png"]["exportedSha256"])
        self.assertEqual(self.pin["tree"], result["tree"])
        self.assertEqual(self.pin["commit"], result["commit"])

    def test_wrong_commit_hash_or_tree_refused(self):
        for key in ["tree", "commit", "archiveSha256"]:
            with self.subTest(key=key):
                original = self.pin[key]
                self.pin[key] = "0" * len(original)
                with self.assertRaises(ValueError):
                    self.verify()
                self.pin[key] = original

    def test_changed_worktree_or_untracked_file_refused(self):
        file = self.source / "common/F.java"
        file.write_bytes(b"class F { int changed; }")
        with self.assertRaisesRegex(ValueError, "differs"):
            self.verify()
        file.unlink()
        with self.assertRaisesRegex(ValueError, "Missing"):
            self.verify()
        file.write_bytes(self.files["common/F.java"])
        (self.source / "extra.java").write_bytes(b"class Extra {}")
        with self.assertRaisesRegex(ValueError, "Extra file"):
            self.verify()

    def test_case_collision_and_traversal_refused_before_tree_comparison(self):
        for name in ["common/f.java", "../elsewhere.java", ".git/config"]:
            with self.subTest(name=name):
                self.files[name] = b"x"
                self.write_zip()
                with self.assertRaisesRegex(ValueError, "Invalid source member|Duplicate path"):
                    self.verify()
                del self.files[name]

    def test_git_checkout_is_never_downgraded_to_zip(self):
        (self.source / ".git").write_text("gitdir: elsewhere")
        with self.assertRaisesRegex(ValueError, "checkout"):
            self.verify()
