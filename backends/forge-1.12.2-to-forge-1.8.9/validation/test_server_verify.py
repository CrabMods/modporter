"""Unit tests for Forge 1.8.9 server_verify.py bytecode @Mod metadata audit & payload digest checks."""

from __future__ import annotations

from pathlib import Path
import struct
import sys
import tempfile
import unittest
import zipfile

_VALIDATION_DIR = Path(__file__).resolve().parent
_SCRIPTS_DIR = _VALIDATION_DIR.parents[2] / "scripts"
for p in (_VALIDATION_DIR, _SCRIPTS_DIR):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

import server_verify  # noqa: E402
from strict_artifacts import runtime_payload  # noqa: E402


def _utf8_cp(text: str) -> bytes:
    raw = text.encode("utf-8")
    return struct.pack(">BH", 1, len(raw)) + raw


def _build_minimal_mod_class(class_internal: str, modid: str, client_side_only: bool = False) -> bytes:
    """Build a valid minimal JVM 8 .class binary with a RuntimeVisibleAnnotations @Mod entry."""
    # Constant pool entries (1-indexed):
    # 1: Utf8 class_internal
    # 2: Class #1
    # 3: Utf8 java/lang/Object
    # 4: Class #3
    # 5: Utf8 RuntimeVisibleAnnotations
    # 6: Utf8 Lnet/minecraftforge/fml/common/Mod;
    # 7: Utf8 modid
    # 8: Utf8 <modid value>
    # 9: Utf8 clientSideOnly
    # 10: Integer 1 or 0
    cp = [
        _utf8_cp(class_internal),
        struct.pack(">BH", 7, 1),
        _utf8_cp("java/lang/Object"),
        struct.pack(">BH", 7, 3),
        _utf8_cp("RuntimeVisibleAnnotations"),
        _utf8_cp("Lnet/minecraftforge/fml/common/Mod;"),
        _utf8_cp("modid"),
        _utf8_cp(modid),
        _utf8_cp("clientSideOnly"),
        struct.pack(">Bi", 3, 1 if client_side_only else 0),
    ]
    # RuntimeVisibleAnnotations attribute payload:
    # u2 num_annotations = 1
    # annotation: u2 type_index=6, u2 num_element_value_pairs=2
    #   pair 1: u2 name=7, tag='s', u2 const_value_index=8
    #   pair 2: u2 name=9, tag='Z', u2 const_value_index=10
    ann_payload = struct.pack(">HHH", 1, 6, 2)
    ann_payload += struct.pack(">HBH", 7, ord("s"), 8)
    ann_payload += struct.pack(">HBH", 9, ord("Z"), 10)

    out = bytearray()
    out += struct.pack(">IHHH", 0xCAFEBABE, 0, 52, len(cp) + 1)
    for entry in cp:
        out += entry
    # access_flags=PUBLIC, this_class=2, super_class=4, interfaces=0, fields=0, methods=0
    out += struct.pack(">HHHHHH", 0x0021, 2, 4, 0, 0, 0)
    # class attributes_count=1 -> RuntimeVisibleAnnotations (#5)
    out += struct.pack(">HHI", 1, 5, len(ann_payload))
    out += ann_payload
    return bytes(out)


def _write_test_jar(path: Path, modid: str, mcmod_modid: str | None = None, client_side_only: bool = False) -> Path:
    cls = _build_minimal_mod_class("com/example/TestMod", modid, client_side_only=client_side_only)
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("com/example/TestMod.class", cls)
        if mcmod_modid is not None:
            zf.writestr("mcmod.info", f'[{{"modid":"{mcmod_modid}","version":"1.0","mcversion":"1.8.9"}}]')
    return path


class ServerVerifyMetadataAuditTests(unittest.TestCase):
    def test_rejects_unexpanded_template_tokens_in_compiled_bytecode(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar_at = _write_test_jar(Path(td) / "eofitg-broken.jar", "@id@", mcmod_modid="eofitgtweaks", client_side_only=True)
            _, findings_at = server_verify.audit_mod_jar_metadata(jar_at, expected_modid="@id@", client_side_only=True)
            self.assertTrue(any("unexpanded template token" in f and "@id@" in f for f in findings_at), findings_at)

            jar_dollar = _write_test_jar(Path(td) / "dollar-broken.jar", "${modid}", mcmod_modid="realmod")
            _, findings_dollar = server_verify.audit_mod_jar_metadata(jar_dollar, expected_modid="realmod")
            self.assertTrue(any("unexpanded template token" in f and "${modid}" in f for f in findings_dollar), findings_dollar)

    def test_rejects_mod_annotation_vs_mcmod_info_conflict(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = _write_test_jar(Path(td) / "conflict.jar", "realmod", mcmod_modid="othermod")
            _, findings = server_verify.audit_mod_jar_metadata(jar, expected_modid="realmod")
            self.assertTrue(any("conflicts with mcmod.info" in f for f in findings), findings)

    def test_rejects_mismatched_expected_modid_from_another_case(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = _write_test_jar(Path(td) / "mod_a.jar", "mod_a", mcmod_modid="mod_a")
            _, findings = server_verify.audit_mod_jar_metadata(jar, expected_modid="mod_b")
            self.assertTrue(any("does not match compiled @Mod" in f for f in findings), findings)

    def test_rejects_client_side_only_flag_when_bytecode_is_not_client_only(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = _write_test_jar(Path(td) / "server_mod.jar", "srvmod", mcmod_modid="srvmod", client_side_only=False)
            _, findings = server_verify.audit_mod_jar_metadata(jar, expected_modid="srvmod", client_side_only=True)
            self.assertTrue(any("does not set clientSideOnly=true" in f for f in findings), findings)

    def test_accepts_clean_matching_bytecode_and_mcmod_and_computes_runtime_payload(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = _write_test_jar(Path(td) / "clean.jar", "cleanmod", mcmod_modid="cleanmod", client_side_only=True)
            meta, findings = server_verify.audit_mod_jar_metadata(jar, expected_modid="cleanmod", client_side_only=True)
            self.assertEqual([], findings)
            self.assertEqual("cleanmod", meta["compiledMods"][0]["modid"])
            self.assertTrue(meta["compiledMods"][0]["clientSideOnly"])
            digest = runtime_payload(jar)
            self.assertEqual(64, len(digest))


class ServerIdentityTests(unittest.TestCase):
    @staticmethod
    def boot(mid: str, number: int = 1, event_count: int = 3) -> dict:
        events = ["FMLPostInitializationEvent", "FMLServerStartedEvent", "FMLServerStoppedEvent"]
        text = "\n".join(f"Sent event {e} to mod {mid}" for e in events[:event_count])
        return {"boot": f"boot{number}", "loadedMods": server_verify._extract_loaded_mods(text)}

    def test_both_boots_require_compiled_identity_even_without_cli_id(self) -> None:
        jars = [{"compiledMods": [{"modid": "RealMod", "clientSideOnly": False}]}]
        ids, errors = server_verify.compiled_identities(jars, False)
        self.assertEqual([], errors)
        self.assertEqual({"realmod": False}, ids)
        self.assertFalse(server_verify.audit_boot_identities(self.boot("RealMod"), ids, ""))
        self.assertFalse(server_verify.audit_boot_identities(self.boot("RealMod", 2), ids, ""))
        for boot in (self.boot("other", 2), self.boot("RealMod", 2, 1), self.boot("RealMod", 2, 2)):
            findings = server_verify.audit_boot_identities(boot, ids, "")
            self.assertTrue(any("boot2" in f and "realmod" in f for f in findings), findings)

    def test_client_only_requires_unambiguous_fml_disable_marker_on_each_boot(self) -> None:
        jars = [{"compiledMods": [{"modid": "display", "clientSideOnly": True}]}]
        ids, errors = server_verify.compiled_identities(jars, True)
        self.assertEqual([], errors)
        marker = "Disabling mod display it is client side only."
        for number in (1, 2):
            boot = self.boot("Forge", number)
            self.assertFalse(server_verify.audit_boot_identities(boot, ids, marker))
            self.assertTrue(server_verify.audit_boot_identities(boot, ids, marker.replace("display", "other")))
            self.assertTrue(server_verify.audit_boot_identities(self.boot("display", number), ids, marker))
        self.assertTrue(server_verify.compiled_identities(jars, False)[1])

    def test_rejects_empty_ambiguous_or_builtin_identities(self) -> None:
        for names in ([], ["mcp"], ["Forge"], ["FML"], ["same", "Same"]):
            jars = [{"compiledMods": [{"modid": mid, "clientSideOnly": False} for mid in names]}]
            self.assertTrue(server_verify.compiled_identities(jars, False)[1])

    def test_mixed_jar_cannot_borrow_another_mods_client_only_flag(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = _write_test_jar(Path(td) / "mixed.jar", "server")
            with zipfile.ZipFile(jar, "a") as zf:
                zf.writestr("Other.class", _build_minimal_mod_class("Other", "client", client_side_only=True))
            meta, findings = server_verify.audit_mod_jar_metadata(jar, expected_modid="server", client_side_only=True)
            self.assertTrue(any("does not set clientSideOnly=true" in f for f in findings), findings)
            self.assertTrue(server_verify.compiled_identities([meta], True)[1])
            ids, errors = server_verify.compiled_identities([meta], False)
            self.assertEqual([], errors)
            self.assertTrue(server_verify.audit_boot_identities(self.boot("server"), ids, ""))
            self.assertFalse(server_verify.audit_boot_identities(
                self.boot("server"), ids, "Disabling mod client it is client side only."))


if __name__ == "__main__":
    unittest.main()
