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

    def pin_module(self, name, commit, files, children=()):
        tree = {k: (b"100644", archive.object_id(b"blob", v)) for k, v in files.items()}
        tree.update({item["path"]: (b"160000", bytes.fromhex(item["commit"])) for item in children})
        path = self.zip.parent / (name + ".zip")
        with ZipFile(path, "w") as z:
            z.comment = commit.encode()
            for key, value in files.items():
                z.writestr(name + "-" + commit + "/" + key, value)
        return dict(path=name, commit=commit, tree=archive.tree_id(tree).hex(), archiveFile=path.name,
                    archiveSha256=hashlib.sha256(path.read_bytes()).hexdigest(), submodules=list(children))

    def with_submodules(self):
        leaf = self.pin_module("text", "b" * 40, {"data.txt": b"data"})
        module = self.pin_module("lib", "a" * 40, {"Lib.java": b"class Lib {}"}, [leaf])
        self.pin["submodules"] = [module]
        self.pin["tree"] = archive.tree_id({
            "build.gradle": (b"100644", archive.object_id(b"blob", b"java\n")),
            "common": {"F.java": (b"100644", archive.object_id(b"blob", self.files["common/F.java"]))},
            "logo.png": (b"100644", archive.object_id(b"blob", self.files["logo.png"])),
            "lib": (b"160000", bytes.fromhex(module["commit"])),
        }).hex()
        (self.source / "lib/text").mkdir(parents=True)
        (self.source / "lib/Lib.java").write_bytes(b"class Lib {}")
        (self.source / "lib/text/data.txt").write_bytes(b"data")
        return module, leaf

    def test_gitlink_in_parent_and_nested_blobs_are_both_required(self):
        module, leaf = self.with_submodules()
        proof = self.verify()
        self.assertEqual(5, proof["fileCount"])
        self.assertEqual(leaf["tree"], proof["submodules"]["lib"]["submodules"]["text"]["tree"])
        self.assertEqual(archive.object_id(b"blob", b"data").hex(), proof["files"]["lib/text/data.txt"]["blob"])
        # Even a completely valid replacement archive cannot change the commit pinned in its parent.
        module["submodules"][0] = self.pin_module("text", "c" * 40, {"data.txt": b"data"})
        with self.assertRaisesRegex(ValueError, "Git tree differs"):
            self.verify()

    def test_submodule_requires_the_pinned_zip_and_unchanged_checkout(self):
        _, leaf = self.with_submodules()
        path = self.source / "lib/text/data.txt"
        path.write_text("dirty", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Source differs"):
            self.verify()
        path.write_bytes(b"data")
        (self.zip.parent / leaf["archiveFile"]).write_bytes(b"different")
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.verify()

    def test_submodule_rejects_aliases_and_out_of_scope_paths(self):
        module, _ = self.with_submodules()
        for key, value in [("path", "../lib"), ("path", "common"), ("path", ".Git"),
                           ("archiveFile", "../text.zip"), ("archiveFile", "C:/archives/lib.zip")]:
            old = module[key]
            module[key] = value
            with self.subTest(key=key, value=value), self.assertRaisesRegex(ValueError, "submodule|Submodule"):
                self.verify()
            module[key] = old

    def test_missing_submodule_pin_is_not_an_empty_directory(self):
        self.with_submodules()
        del self.pin["submodules"]
        with self.assertRaisesRegex(ValueError, "Git tree differs"):
            self.verify()
