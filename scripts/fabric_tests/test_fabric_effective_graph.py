"""Synthetic graph contract controls. No Gradle, binary fixtures, or historical logs."""
import copy
import json
import unittest

import test_fabric_port as base
from fabric.effective import PREFIX
from fabric.route import BUILD, MOD_FILE, SETTINGS, digest, render_json, scan, tree_digest


class FabricEffectiveGraphTests(unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def author(self):
        (self.src / BUILD).unlink()
        (self.src / MOD_FILE).unlink()
        self.put(self.src, SETTINGS, 'include("shared", "clientAdapter", "unused")\n')
        self.put(self.src, "shared/" + BUILD, "plugins { id 'java' }\n")
        self.put(self.src, "unused/" + BUILD, "// unrelated to selected graph\n")
        self.put(self.src, "clientAdapter/" + BUILD, """plugins {
    id 'fabric-loom'
    id 'example.local-convention'
}
""")
        self.put(self.src, "clientAdapter/" + MOD_FILE, render_json(self.metadata))
        self.put(self.src, "buildSrc/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n")
        self.put(self.src, "buildSrc/src/main/groovy/example.local-convention.gradle", """tasks.withType(JavaCompile) {
    source(project(":shared").sourceSets.main.allSource)
}
dependencies {
    implementation project(":shared")
}
processResources {
    from project(":shared").sourceSets.main.output.resourcesDir
    dependsOn project(":shared").processResources
}
""")
        def sources(module, name):
            java = module + "/src/" + name + "/java"
            res = module + "/src/" + name + "/resources"
            return {"name": name, "java_roots": [java], "resource_roots": [res], "all_source_roots": [java, res],
                    "resource_output": module + "/build/resources/" + name,
                    "classes_outputs": [module + "/build/classes/java/" + name]}
        def task(path, kind, *edges):
            return {"path": path, "runtime_type": kind, "dependencies": list(edges)}
        pin = "a" * 64
        data = {"evaluated_projects": [":", ":clientAdapter", ":shared"],
                "source_sets": {":clientAdapter": [sources("clientAdapter", "main")],
                                ":shared": [sources("shared", p) for p in ("main", "helpers", "carrier")]},
                "tasks": [
                    task(":shared:processResources", "org.gradle.language.jvm.tasks.ProcessResources"),
                    task(":shared:compileHelpersJava", "org.gradle.api.tasks.compile.JavaCompile"),
                    task(":clientAdapter:processResources", "org.gradle.language.jvm.tasks.ProcessResources",
                         ":shared:processResources"),
                    task(":clientAdapter:compileJava", "org.gradle.api.tasks.compile.JavaCompile",
                         ":shared:compileHelpersJava"),
                    task(":clientAdapter:jar", "org.gradle.api.tasks.bundling.Jar",
                         ":clientAdapter:compileJava", ":clientAdapter:processResources"),
                    task(":clientAdapter:remapJar", "net.fabricmc.loom.task.RemapJarTask", ":clientAdapter:jar")],
                "archive": {"task": ":clientAdapter:remapJar", "dev_task": ":clientAdapter:jar",
                            "dev_input": "clientAdapter/build/devlibs/sample-dev.jar",
                            "primary_output": "clientAdapter/build/libs/sample.jar",
                            "source_namespace": "named", "target_namespace": "intermediary", "materialized": False}}
        marker = {"schema": 1, "binding_sha256": pin, "mode": "GRAPH_ONLY"}
        self.events = [marker | {"event": "GRAPH", "data": data},
                       marker | {"event": "FINISH", "data": {"gradle_succeeded": True, "scope_complete": True,
                           "produced_tasks": [], "reviewed_empty_source": [], "acceptance": "NOT_ASSERTED"}}]
        self.bind = {"schema": 1, "kind": "fabric-historical-effective-graph-review",
                     "source_game": "1.20.1", "source_tree_sha256": tree_digest(scan(self.src)),
                     "native_run_binding_sha256": pin}

    def evidence(self, events=None, *, status=b"0\n", transform=lambda b: b, bind=None):
        log = transform(b"\n".join(PREFIX + json.dumps(r).encode() for r in (self.events if events is None else events)))
        envelope = render_json((self.bind if bind is None else bind) | {
            "gradle_log_sha256": digest(log), "exit_status_sha256": digest(status)})
        return ("--effective-binding", self.put(self.root, "envelope.json", envelope),
                "--effective-graph-log", self.put(self.root, "graph.log", log),
                "--effective-exit-status", self.put(self.root, "exit.txt", status),
                "--trusted-effective-binding-sha256", digest(envelope))

    def rejected(self, flags, reason):
        result = self.cli("inspect", handoff=flags)
        self.assertEqual(2, result.returncode)
        self.assertEqual("", result.stdout)
        self.assertIn(reason, result.stderr)
        self.assertNotIn("Traceback", result.stderr)

    def test_flat_inspect_and_plan_remain_available(self):
        flat, plan = self.cli("inspect"), self.cli("plan", target="1.21.1")
        self.assertEqual(0, flat.returncode, flat.stderr)
        self.assertEqual(0, plan.returncode, plan.stderr)
        self.assertNotIn("historical_effective_review", json.loads(flat.stdout))
        self.assertFalse(json.loads(plan.stdout)["output_written"])

    def test_actual_cli_projection_is_additive_and_never_admits_a_plan(self):
        self.author()
        before = scan(self.src)
        plain = json.loads(self.cli("inspect").stdout)
        result = self.cli("inspect", handoff=self.evidence())
        self.assertEqual(0, result.returncode, result.stderr)
        compared = json.loads(result.stdout)
        evidence = compared.pop("historical_effective_review")
        self.assertEqual(plain, compared)
        self.assertEqual(["main", "helpers", "carrier"], [r["name"] for r in evidence["source_sets"][":shared"]])
        self.assertEqual(":clientAdapter:remapJar", evidence["archive"]["task"])
        self.assertFalse(evidence["archive"]["materialized"])
        self.assertEqual("NOT_VERIFIED", evidence["target_qualification"])
        self.assertEqual("NOT_ADMITTED", evidence["source_migration"])
        plan = self.cli("plan", target="1.21.1")
        self.assertEqual(2, plan.returncode)
        self.assertIn("require an explicit migration profile", plan.stderr)
        rejected_flags = self.cli("plan", target="1.21.1", handoff=self.evidence())
        self.assertEqual(2, rejected_flags.returncode)
        self.assertIn("unrecognized arguments", rejected_flags.stderr)
        self.assertEqual(scan(self.src), before)

    def test_independent_binding_and_raw_event_limits(self):
        self.author()
        flags = self.evidence()
        self.rejected(flags[:-1] + ("0"*64,), "independently pinned")
        self.rejected(flags[:-2], "together")
        self.rejected(self.evidence(status=b"1\n"), "actual zero exit")
        self.rejected(self.evidence(bind=self.bind | {"schema": True}), "another source tree")
        self.rejected(self.evidence(bind=self.bind | {"source_tree_sha256": "b"*64}), "another source tree")
        self.rejected(self.evidence(transform=lambda s: s+b"\n"+b"n"*(1024*1024)), "size")
        self.rejected(self.evidence(transform=lambda s: s.replace(b'"schema": 1', b'"schema": 1, "schema": 1', 1)),
                      "duplicate JSON key")
        self.rejected(self.evidence(self.events + self.events[-1:]), "excess")
        self.rejected(self.evidence(self.events[::-1]), "misordered")
        flags=self.evidence()
        (self.root/"graph.log").write_bytes(b"changed")
        self.rejected(flags, "log or actual zero exit mismatch")
        before=self.evidence()
        self.put(self.src, "new.txt", "changed after binding")
        self.rejected(before, "another source tree")

    def test_graph_cannot_claim_a_different_artifact_owner_or_escape(self):
        self.author()
        bad = [
            (lambda g,f: g["data"]["source_sets"][":shared"][0].update(java_roots=["shared/../escape"]), "foreign"),
            (lambda g,f: g["data"]["source_sets"][":shared"][0].update(java_roots=["shared/CON/src"]), "foreign"),
            (lambda g,f: g["data"]["evaluated_projects"].append(":unused"), "foreign"),
            (lambda g,f: g["data"]["tasks"][0].update(dependencies=[":shared:processResources"]), "cyclic"),
            (lambda g,f: g["data"]["tasks"][2].update(dependencies=[":unused:processResources"]), "leaves"),
            (lambda g,f: g["data"]["tasks"][2]["dependencies"].clear(), "relation"),
            (lambda g,f: g["data"]["archive"].update(materialized=True), "archive role"),
            (lambda g,f: g["data"]["archive"].update(primary_output="shared/build/outs/sample.jar"), "foreign"),
            (lambda g,f: g["data"]["archive"].update(primary_output="clientAdapter/build/devlibs/sample-dev.jar"),
             "case-alias or duplicate"),
            (lambda g,f: g["data"]["archive"].update(target_namespace="named"), "archive role"),
            (lambda g,f: f["data"].update(produced_tasks=[":clientAdapter:remapJar"]), "claimed physical build"),
        ]
        for change, reason in bad:
            with self.subTest(reason=reason):
                rows = copy.deepcopy(self.events)
                change(*rows)
                self.rejected(self.evidence(rows), reason)
