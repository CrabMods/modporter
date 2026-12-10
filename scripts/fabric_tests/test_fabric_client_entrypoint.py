"""Public Fabric client-role migration and non-promotion tests."""
import json
import unittest

import test_fabric_port as base
from fabric.route import MOD_FILE, RECEIPT, scan


class FabricClientEntrypointTests(unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def install(self, environment, body="", extra=None, modifier=""):
        self.put(self.src, self.initializer, f"""package demo;
import net.fabricmc.api.ClientModInitializer;
public {modifier}class Example implements ClientModInitializer {{
    @Override
    public void onInitializeClient() {{
        {body}
    }}
}}
""")
        m=self.metadata | {"entrypoints": {"client": ["demo.Example"]}, "environment": environment}
        if extra:
            m |= extra
        self.put(self.src, MOD_FILE, json.dumps(m))
        return scan(self.src)

    def test_same_client_owner_and_environment_through_both_hops(self):
        for index, (env, modifier) in enumerate((("client", ""), ("*", "final "))):
            with self.subTest(environment=env):
                before = self.install(env, modifier=modifier)
                plan=self.cli("plan",self.src,target="1.21.1")
                self.assertEqual(plan.returncode,0,plan.stderr)
                out=self.root / f"out-{index}"
                self.assertFalse(out.exists())
                run=self.cli("chain",self.src,out)
                self.assertEqual(run.returncode,0,run.stderr)
                for version in ("1.21.1","26.1.2"):
                    stage=out / ("fabric-"+version)
                    tree=scan(stage)
                    m=json.loads(tree[MOD_FILE].contents)
                    self.assertEqual(m["entrypoints"], {"client":["demo.Example"]})
                    self.assertEqual(m["environment"],env)
                    self.assertEqual(tree[self.initializer],before[self.initializer])
                    self.assertEqual(json.loads(tree[RECEIPT].contents)["strict"],"NOT_VERIFIED")
                self.assertEqual(scan(self.src),before)

    def test_nonempty_callback_or_custom_adapter_refuses_without_replacing_body(self):
        for body, entries, why in [
                ("System.out.println(123);", {"client":["demo.Example"]}, "SDK-backed Java/API migration"),
                ("", {"client":[{"adapter":"custom","value":"demo.Example"}]}, "literal default-adapter"),
                ("", {"client":["demo.Example::setup"]}, "literal default-adapter")]:
            with self.subTest(body=body, entries=entries):
                before = self.install("client",body,{"entrypoints":entries})
                output=self.root/"refused"
                run=self.cli("port",self.src,output,"1.21.1")
                self.assertEqual(run.returncode,2)
                self.assertIn(why,run.stderr)
                self.assertFalse(output.exists())
                self.assertEqual(scan(self.src),before)

    def test_client_role_does_not_excuse_mixin_extra_or_opposite_environment(self):
        for environment, extra, why in [
                ("client", {"mixins":["fixture.mixins.json"]}, "Mixin targets/refmaps"),
                ("client", {"depends": self.metadata["depends"]|{"othermod":"*"}}, "additional dependencies"),
                ("client", {"entrypoints":{"client":["demo.Example"],"rei_client":["demo.Plugin"]}}, "unsupported entrypoint kinds"),
                ("server", {}, "compatible initializer environment"),
                ("client", {"entrypoints":{"client":["demo.Example"],"server":["demo.Other"]}}, "dedicated-server entrypoint")]:
            with self.subTest(extra=extra,environment=environment):
                before=self.install(environment,extra=extra)
                result=self.cli("port",self.src,self.root/"refused","1.21.1")
                self.assertEqual(result.returncode,2)
                self.assertIn(why,result.stderr)
                self.assertFalse((self.root/"refused").exists())
                self.assertEqual(scan(self.src),before)
