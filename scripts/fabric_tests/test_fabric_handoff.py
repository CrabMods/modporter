"""Fixture trust envelopes test generic wiring, not a true migrated mod or native build."""
import base64
import io
import json
import struct
from zipfile import ZipFile

import test_fabric_port as base


class FabricHandoffTests(base.unittest.TestCase):
    # Reuse fixture constructors without inheriting and rediscovering all existing tests.
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def h1(self):
        mid = self.root / "stage-one"
        run = self.cli("port", self.src, mid, "1.21.1")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertNotIn("expected_first_build_source_binding", json.loads(run.stdout))
        proof = self.cli("handoff-binding", mid, original=self.src,
                         handoff=("--lock", str(self.lock)))
        self.assertEqual(proof.returncode, 0, proof.stderr)
        return mid, json.loads(proof.stdout)["expected_first_build_source_binding"]

    def make_inputs(self, mid, binding, *, name="example-main.jar", variant="ok", dishonest=None):
        from fabric.artifact import CONTRACT, H1_TASK
        from fabric.route import MOD_FILE, digest, render_json
        # Isolated Java 21 class compiled from the actual fixture initializer
        # against a fixture API interface. This is never a supported build/producer.
        # Precompiled constant keeps the standard Python regression SDK-independent.
        self.assertEqual(
            b"".join((mid / self.initializer).read_bytes().split()),
            b"packagedemo;importnet.fabricmc.api.ModInitializer;"
            b"publicfinalclassExampleimplementsModInitializer{@OverridepublicvoidonInitialize(){}}",
        )
        compiled = base64.b64decode("yv66vgAAAEEADQoAAgADBwAEDAAFAAYBABBqYXZhL2xhbmcvT2JqZWN0AQAGPGluaXQ+AQADKClWBwAIAQAMZGVtby9FeGFtcGxlBwAKAQAfbmV0L2ZhYnJpY21jL2FwaS9Nb2RJbml0aWFsaXplcgEABENvZGUBAAxvbkluaXRpYWxpemUAMQAHAAIAAQAJAAAAAgABAAUABgABAAsAAAARAAEAAQAAAAUqtwABsQAAAAAAAQAMAAYAAQALAAAADQAAAAEAAAABsQAAAAAAAA==", validate=True)
        self.assertEqual(digest(compiled), "8714167d4c2d64742703beefb024d9a0568cac84e237d75265264e5b7e88e6b9")
        body = io.BytesIO()
        with ZipFile(body, "w") as archive:
            if variant != "source":
                archive.writestr("fabric.mod.json", (mid / MOD_FILE).read_bytes())
                archive.writestr("demo/Example.class", compiled)
            else:
                archive.writestr(self.initializer, (mid / self.initializer).read_bytes())
            if variant == "mixed":
                archive.writestr("META-INF/neoforge.mods.toml", "test-only fixture")
        raw = body.getvalue()
        jar = self.root / name
        jar.write_bytes(raw)
        receipt = {"schema": 1, "kind": CONTRACT, "from": "fabric@1.20.1",
                   "to": "fabric@1.21.1", "mod": "fixturemod", **binding,
                   "archive": {"name": name, "sha256": digest(raw), "bytes": len(raw)},
                   "build": {"exit_code": 0, "archive_task": H1_TASK, "log_sha256": "4" * 64}}
        if dishonest is not None:
            receipt.update(dishonest)
        rc = self.root / ("claim-for-" + name + ".json")
        rc.write_bytes(render_json(receipt))
        return jar, rc, digest(rc.read_bytes())

    def admission(self, j, r, sha):
        return ("--require-h1-build", "--first-jar", str(j), "--first-build-receipt", str(r), "--trusted-first-build-receipt-sha256", sha)

    def test_handoff_binds_bytes_and_h2_receipt_without_implying_a_build(self):
        from fabric.route import RECEIPT, digest
        mid, binding = self.h1()
        j, r, pin = self.make_inputs(mid, binding)
        a = self.admission(j, r, pin)
        out = self.root / "stage-two"
        plan = self.cli("plan", mid, target="26.1.2", original=self.src, handoff=a)
        self.assertEqual(plan.returncode, 0, plan.stderr)
        self.assertFalse(out.exists())
        run = self.cli("port", mid, out, "26.1.2", self.src, handoff=a)
        self.assertEqual(run.returncode, 0, run.stderr)
        receipt = json.loads((out / RECEIPT).read_bytes())
        proof = receipt["first_hop_build_handoff"]
        self.assertEqual(proof["jar_sha256"], digest(j.read_bytes()))
        self.assertEqual(proof["receipt_sha256"], pin)
        self.assertEqual(proof["route_fingerprint"], binding["route_fingerprint"])
        self.assertEqual(proof["archive_check"], "STRUCTURE_ONLY")
        self.assertEqual(json.loads(plan.stdout)["first_hop_build_handoff"], proof)
        self.assertEqual(receipt["build"], "NOT_RUN")
        self.assertEqual(receipt["strict"], "NOT_VERIFIED")

    def test_bare_h1_h2_chain_receipts_are_source_only_and_match(self):
        from fabric.route import RECEIPT, scan
        mid, _ = self.h1()
        out = self.root / "ordinary-port"
        chain = self.root / "ordinary-chain"
        first = self.cli("port", mid, out, "26.1.2", self.src)
        whole = self.cli("chain", self.src, chain)
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertEqual(whole.returncode, 0, whole.stderr)
        self.assertEqual(scan(out), scan(chain / "fabric-26.1.2"))
        self.assertEqual(scan(mid), scan(chain / "fabric-1.21.1"))
        receipt = json.loads((out / RECEIPT).read_bytes())
        self.assertEqual(receipt, json.loads(first.stdout))
        self.assertEqual(receipt["build"], "NOT_RUN")
        self.assertEqual(receipt["strict"], "NOT_VERIFIED")
        self.assertNotIn("artifact_handoff", receipt)
        self.assertNotIn("first_hop_build_handoff", receipt)

    def test_flag_and_complete_evidence_have_to_be_explicit_and_on_h2(self):
        mid, binding = self.h1()
        j, r, pin = self.make_inputs(mid, binding)
        out = self.root / "stage-two"
        for args, err in [(("--require-h1-build",), "and independently trusted"),
                          (self.admission(j, r, pin)[1:], "requires explicit")]:
            failure = self.cli("port", mid, out, "26.1.2", self.src, handoff=args)
            self.assertEqual(failure.returncode, 2, failure.stderr)
            self.assertIn(err, failure.stderr)
            self.assertFalse(out.exists())
        failure = self.cli("port", self.src, out, "1.21.1",
                           handoff=self.admission(j, r, pin))
        self.assertEqual(failure.returncode, 2, failure.stderr)
        self.assertIn("only supported on the second hop", failure.stderr)
        self.assertFalse(out.exists())

    def test_binding_refuses_a_modified_h1_source_even_with_same_metadata(self):
        mid, _ = self.h1()
        source = mid / self.initializer
        source.write_bytes(source.read_bytes() + b"\n")
        result = self.cli("handoff-binding", mid, original=self.src,
                          handoff=("--lock", str(self.lock)))
        self.assertEqual(result.returncode, 2)
        self.assertIn("does not match replay", result.stderr)

    def test_hash_or_fingerprint_mismatch_never_writes_h2(self):
        mid, binding = self.h1()
        j, r, pin = self.make_inputs(mid, binding)
        out = self.root / "stage-two"
        for error, digest, alter_jar in [
            ("supplied trusted pin", "0" * 64, False),
            ("archive bytes do not match", pin, True),
        ]:
            with self.subTest(error=error):
                if alter_jar:
                    j.write_bytes(j.read_bytes() + b"changed")
                rc = self.cli("port", mid, out, "26.1.2", self.src,
                              handoff=self.admission(j, r, digest))
                self.assertEqual(rc.returncode, 2)
                self.assertIn(error, rc.stderr)
                self.assertFalse(out.exists())
        j, r, pin = self.make_inputs(mid, binding, dishonest={"route_fingerprint": "0" * 64})
        failure = self.cli("port", mid, out, "26.1.2", self.src,
                           handoff=self.admission(j, r, pin))
        self.assertEqual(failure.returncode, 2)
        self.assertIn("disagrees on route_fingerprint", failure.stderr)
        self.assertFalse(out.exists())

    def test_refuses_source_zip_classifier_and_mixed_loader_despite_valid_fixture_signoff(self):
        mid, binding = self.h1()
        out = self.root / "stage-two"
        for name, variant, error in [
            ("main.jar", "source", "missing Fabric runtime metadata"),
            ("main-api.jar", "ok", "not the primary JAR"),
            ("both.jar", "mixed", "mixed loader metadata"),
        ]:
            with self.subTest(variant=variant, name=name):
                j, r, pin = self.make_inputs(mid, binding, name=name, variant=variant)
                result = self.cli("port", mid, out, "26.1.2", self.src,
                                  handoff=self.admission(j, r, pin))
                self.assertEqual(result.returncode, 2)
                self.assertIn(error, result.stderr)
                self.assertFalse(out.exists())

    def test_real_reader_bounds_directory_before_opening(self):
        from fabric.route import digest, render_json
        mid, binding = self.h1()
        j, r, _ = self.make_inputs(mid, binding)
        raw = bytearray(j.read_bytes())
        eocd = raw.rindex(b"PK\x05\x06")
        struct.pack_into("<HH", raw, eocd + 8, 8193, 8193)
        j.write_bytes(raw)
        claim = json.loads(r.read_bytes())
        claim["archive"]["sha256"] = digest(raw)
        r.write_bytes(render_json(claim))
        out = self.root / "stage-two"
        run = self.cli("port", mid, out, "26.1.2", self.src,
                       handoff=self.admission(j, r, digest(r.read_bytes())))
        self.assertEqual(run.returncode, 2, run.stderr)
        self.assertIn("outside supported ordinary ZIP size or directory shape", run.stderr)
        self.assertFalse(out.exists())



if __name__ == "__main__":
    base.unittest.main()
