"""Opt-in archive language parity; locally generated structural witnesses only."""
import json
import warnings
import unittest
from io import BytesIO
from zipfile import ZipFile

from fabric.route import BUILD, RECEIPT, digest, render_json, scan
import test_fabric_handoff as existing

P = "assets/fixturemod/lang/"
EN = P + "en_us.json"
ZH = P + "zh_cn.json"
RAW_EN = b'{\r\n "gui.fixturemod.info" : "%1$s left"\r\n}\r\n'
RAW_ZH = '{"gui.fixturemod.info":"剩下%1$s"}\n'.encode()


class FabricLocaleArchiveTests(unittest.TestCase):
    setUp = existing.FabricHandoffTests.setUp
    put = staticmethod(existing.FabricHandoffTests.put)
    cli = existing.FabricHandoffTests.cli
    h1 = existing.FabricHandoffTests.h1
    make_inputs = existing.FabricHandoffTests.make_inputs
    admission = existing.FabricHandoffTests.admission

    def artifacts(self, locale_members, with_locales=True, with_directory=False):
        source_build = self.src / BUILD
        if with_locales:
            source_build.write_bytes(source_build.read_bytes() +
                                     b"sourceSets.main.resources.srcDirs += 'packaged'\n")
            self.put(self.src, "src/main/resources/" + EN, RAW_EN)
            self.put(self.src, "packaged/" + ZH, RAW_ZH)
        mid, binding = self.h1()
        jar, rec, _ = self.make_inputs(mid, binding)
        raw = BytesIO()
        with ZipFile(jar) as source, ZipFile(raw, "w") as packaged:
            for name in source.namelist():
                packaged.writestr(name, source.read(name))
            if with_directory:
                packaged.writestr(P, b"")
            for name, body in locale_members:
                with warnings.catch_warnings():
                    warnings.filterwarnings("ignore", message="Duplicate name.*", category=UserWarning)
                    packaged.writestr(name, body)
        new_bytes = raw.getvalue()
        jar.write_bytes(new_bytes)
        receipt = json.loads(rec.read_bytes())
        receipt["archive"].update(sha256=digest(new_bytes), bytes=len(new_bytes))
        rec.write_bytes(render_json(receipt))
        return mid, self.admission(jar, rec, digest(rec.read_bytes()))

    # Each case independently recomputes both the whole archive hash and the
    # fixture's external receipt pin, to reach the nested resource validation.
    def assert_h2_refuses(self, mid, proof, error):
        out = self.root / "must-not-write"
        before = (scan(self.src), scan(mid))
        refused = self.cli("port", mid, out, "26.1.2", self.src, handoff=proof)
        self.assertEqual(refused.returncode, 2, refused.stderr)
        self.assertIn(error, refused.stderr)
        self.assertFalse(out.exists())
        self.assertEqual(before, (scan(self.src), scan(mid)))

    def test_exact_locale_bytes_from_two_roots_plus_unrelated_resources(self):
        members = ((EN, RAW_EN), (ZH, RAW_ZH),
                   ("assets/unrelated/lang/en_us.json", b"not in this compliance scope"),
                   ("assets/fixturemod/models/generated.json", b"version-dependent metadata"))
        mid, proof = self.artifacts(members, with_directory=True)
        before = scan(mid)
        dest = self.root / "pass"
        plan = self.cli("plan", mid, target="26.1.2", original=self.src, handoff=proof)
        self.assertEqual(plan.returncode, 0, plan.stderr)
        self.assertFalse(dest.exists())
        actual = self.cli("port", mid, dest, "26.1.2", self.src, handoff=proof)
        self.assertEqual(actual.returncode, 0, actual.stderr)
        first = json.loads(actual.stdout)["first_hop_build_handoff"]
        self.assertEqual(first["archive_check"], "STRUCTURE_ONLY")
        self.assertEqual(first, json.loads(plan.stdout)["first_hop_build_handoff"])
        output = scan(dest)
        self.assertEqual(output["src/main/resources/" + EN], before["src/main/resources/" + EN])
        self.assertEqual(output["packaged/" + ZH], before["packaged/" + ZH])
        self.assertEqual(json.loads(output[RECEIPT].contents)["native_runtime"], "NOT_RUN")
        self.assertEqual(scan(mid), before)

    def test_missing_h1_locale_rejected_with_fully_matching_envelope(self):
        mid, proof = self.artifacts(((EN, RAW_EN),))
        self.assert_h2_refuses(mid, proof, "missing " + ZH)

    def test_semantically_same_json_with_changed_bytes_rejected(self):
        mid, proof = self.artifacts(((EN, b'{"gui.fixturemod.info":"%1$s left"}\n'), (ZH, RAW_ZH)))
        self.assert_h2_refuses(mid, proof, "owned language bytes do not match")

    def test_exact_duplicate_rejected(self):
        mid, proof = self.artifacts(((EN, RAW_EN), (ZH, RAW_ZH), (ZH, RAW_ZH)))
        self.assert_h2_refuses(mid, proof, "duplicate or nonregular ZIP entry")

    def test_case_alias_rejected_even_with_exact_path_present(self):
        mid, proof = self.artifacts(((EN, RAW_EN), (ZH, RAW_ZH), (P + "ZH_CN.json", RAW_ZH)))
        self.assert_h2_refuses(mid, proof, "unexpected or nonportable owned language path")

    def test_unexpected_language_when_no_source_languages_rejected(self):
        mid, proof = self.artifacts(((EN, RAW_EN),), with_locales=False)
        self.assert_h2_refuses(mid, proof, "unexpected or nonportable owned language path")

    def test_directory_disguised_as_admitted_language_rejected(self):
        mid, proof = self.artifacts(((EN, RAW_EN), (ZH + "/", b"")))
        self.assert_h2_refuses(mid, proof, "unexpected or nonportable owned language path")
