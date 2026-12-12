"""Independent Fabric packaging contracts. No Gradle, downloads or game in these tests."""
from io import BytesIO
import json
from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_independent_h1 as recipe
from fabric.route import Entry, RECEIPT, Refused, digest, render_json


def entry(value):
    return Entry(value if isinstance(value, bytes) else render_json(value), 0o644)


def fixture():
    common = "Shared/src/main/resources"
    child = "Loader/src/main/resources"
    descriptor = {"id":"example", "version":"\x24{version}", "depends":{"minecraft":"1.21.1"},
                  "mixins":["shared.mixin.json", "client.mixin.json"], "icon":"logo.png",
                  "custom":{"vendor:setting":{"active":False}}, "breaks":{"other":"<=9.2"}}
    tree = {child+"/fabric.mod.json":entry(descriptor), "LICENSE":entry(b"license contents\n"),
            child+"/client.mixin.json":entry({"client":["Hook"], "required":True}),
            common+"/shared.mixin.json":entry(
                {"mixins":["Shared"], "refmap":"\x24{refmap_target}refmap.json"}),
            common+"/logo.png":entry(b"\x89PNG\r\n\x1a\nbytes-for-copy")}
    info = {"owner":"example", "stem":"example-1.3-loader", "version":"1.3", "child":"Loader",
            "props":{"mod_author":"Tester", "mod_name":"Example"}, "manual":"bridge",
            "roots":[child,common], "mixins":{"client/Hook":(), "common/Shared":()},
            "resources":{p.split("/")[-1]:p for p in tree if p!="LICENSE"}}
    return tree, info


class IndependentFabric(unittest.TestCase):
    def test_copy_only_declared_project_resources(self):
        tree, info = fixture()
        result = recipe.resources(tree, info)
        self.assertEqual(set(result), set(info["resources"]) | {"LICENSE"})
        metadata = json.loads(result["fabric.mod.json"])
        source = json.loads(tree[info["resources"]["fabric.mod.json"]].contents)
        self.assertEqual(metadata, source | {"version":"1.3"})
        for path in metadata["mixins"]:
            doc = json.loads(tree[info["resources"][path]].contents)
            self.assertEqual(json.loads(result[path]), doc | {"refmap":info["stem"]+"-refmap.json"})
        self.assertEqual(result["LICENSE"], tree["LICENSE"].contents)
        self.assertEqual(result["logo.png"], tree[info["resources"]["logo.png"]].contents)

    def test_unknown_or_ambiguous_resource_not_ignored(self):
        tree, info = fixture()
        new = info["roots"][0]+"/extra.txt"
        overlap = info["roots"][0]+"/logo.png"
        for path in (new, overlap):
            with self.subTest(path=path), self.assertRaises(Refused):
                recipe.resources(tree | {path:entry(b"content")}, info)
        with self.assertRaises(Refused):
            recipe.resources(tree | {new:entry(b"x")},
                             info | {"resources":info["resources"] | {"extra.txt":new}})
        with self.assertRaises(Refused):
            recipe.resources({p:v for p,v in tree.items() if p!="LICENSE"},info)

    def test_foreign_or_dynamic_mixin_and_metadata_rejected(self):
        tree, info = fixture()
        for name, changes in (
                ("fabric.mod.json", {"version":"1.2.0"}),
                ("fabric.mod.json", {"description":"\x24{other}"}),
                ("fabric.mod.json", {"depends":{"minecraft":"1.20.1"}}),
                ("fabric.mod.json", {"mixins":["shared.mixin.json"]*2}),
                ("shared.mixin.json", {"refmap":"foreign.json"}),
                ("client.mixin.json", {"plugin":"\x24{dynamic}"})):
            path = info["resources"][name]
            doc = json.loads(tree[path].contents) | changes
            with self.subTest(name=name, change=changes), self.assertRaises(Refused):
                recipe.resources(tree | {path:entry(doc)},info)

    def test_jar_is_stable_and_never_claims_loom(self):
        tree, info = fixture()
        assets = recipe.resources(tree,info)
        epoch = 1704275688
        manifest = recipe.java_manifest(info,epoch,"21.0.8 (Test JVM)")
        self.assertIn(b"ModPorter-Loom-Primary: false\r\n", manifest)
        self.assertIn(b"Fabric-Mapping-Namespace: intermediary\r\n", manifest)
        self.assertNotIn(b"Fabric-Loom-Version:",manifest)
        data = {"META-INF/MANIFEST.MF":manifest, **assets}
        jar = recipe.jar_bytes(data, epoch)
        self.assertEqual(jar,recipe.jar_bytes(dict(reversed(list(data.items()))),epoch))
        with ZipFile(BytesIO(jar)) as z:
            self.assertEqual(z.namelist()[0],"META-INF/MANIFEST.MF")
            self.assertEqual({n:z.read(n) for n in z.namelist()},data)
            self.assertNotIn(RECEIPT, z.namelist())
        with self.assertRaises(Refused):
            recipe.java_manifest(info,epoch,"21\r\nOther: hidden")

    def test_archive_aliases_rejected(self):
        for path in ("Logo.png", "a/../x", "/asset", "sub//z", "C:/file", "file.", "a\\file", "logo.png"):
            with self.subTest(path=path), self.assertRaises(Refused):
                recipe.put({"logo.png":b"kept"}, path, b"new")

    def test_manual_classes_not_accidentally_loadable(self):
        _, info = fixture()
        outputs = {"access":{"internal/Access.class":b"a"}, "implementation":{"impl/Impl.class":b"i"},
                   "fabric":{"client/Hook.class":b"c", "common/Shared.class":b"s"},
                   "common":{"common/Shared.class":b"common compile"}}
        result = recipe.combine(info,{},outputs,b"refmap",b"manifest")
        self.assertIn("bridge/internal/Access.class_manual", result)
        self.assertNotIn("internal/Access.class", result)
        self.assertEqual(result["common/Shared.class"],b"s")
        self.assertEqual(result["impl/Impl.class"],b"i")
        for role, other in (("access", outputs["fabric"]), ("implementation",outputs["access"]),
                            ("fabric",{"client/Hook.class":b"c"})):
            with self.subTest(role=role), self.assertRaises(Refused):
                recipe.combine(info,{},outputs | {role:other},b"refmap",b"manifest")

    def test_ap_member_namespace_and_owners(self):
        _,info = fixture()
        entries = {"common/Shared":{"myMethod()V":"method_1()V"}}
        raw = render_json({"mappings":entries, "data":{"named:intermediary":entries}})
        member = b"METHOD\tcommon/Shared\t()V\tmyMethod\tmethod_1\n"
        header = b"v1\tnamed\tintermediary\n"
        self.assertEqual(recipe.refmap_check(info,raw,header+member)["refmap_owners"],1)
        for bad in (header,header+member+member,header+member.replace(b"common",b"alien"),
                    header.replace(b"intermediary",b"official")+member):
            with self.subTest(tiny=bad), self.assertRaises(Refused):
                recipe.refmap_check(info,raw,bad)
        for bad in (b"{}",raw.replace(b"common",b"foreign"),raw.replace(b"method_1()V",b""),
                    raw.replace(b"named:intermediary",b"named:official")):
            with self.subTest(data=bad), self.assertRaises(Refused):
                recipe.refmap_check(info,bad,header+member)

    def test_projection_and_authorized_replacement_are_exact(self):
        path = "Body/src/main/java/demo/Client.java"
        review = {"schema":1, "rule":"fabric.normalized-record-pool.v1",
                  "selected_behavior":"pool-normalized-variant-in-shared-canonical-constructor",
                  "site":"demo/Client.inject", "affected_sources":{path:digest(b"before")},
                  "replacement_sha256":digest(b"after")}
        source, target = {path:entry(b"before")},{path:entry(b"after")}
        owners = {"demo/Client":()}
        recipe.reviewed_intent(source,target,review,owners)
        for args in ((source,source,review,owners), (source,target,review,{}),
                     (target,target,review,owners), (source,target,review | {"schema":True},owners),
                     (source,target,review | {"selected_behavior":"other"},owners)):
            with self.assertRaises(Refused):
                recipe.reviewed_intent(*args)
        names = [["client/Hook.class"],["internal/Bridge.class"],["internal/Impl.class"]]
        info = {"projected_names":digest(render_json(names)),
                "projected_counts":{"main":1,"access":1,"implementation":1}}
        outputs = dict(zip(("fabric","access","implementation"),names))
        recipe.confirm_projection_classes(info,outputs)
        with self.assertRaises(Refused):
            recipe.confirm_projection_classes(info,outputs | {"fabric":["unrelated/Hook.class"]})

    def test_additional_gradle_dependency_or_mutation_is_not_ignored(self):
        common = """dependencies {
    compileOnly group: 'org.spongepowered', name: 'mixin', version: '0.8.5'
    implementation group: 'org.ow2.asm', name: 'asm-tree', version: '9.3'
    bridgeCompileOnly group: 'com.google.guava', name: 'guava', version: '31.0.1-jre'
}
processResources {
    filesMatching(['pack.mcmeta']) {
        expand buildProps
    }
    into('bridge') {
        from sourceSets.bridge.output
        rename { String filename ->
            filename + "_manual"
        }
    }
}
"""
        child = """dependencies {
    minecraft group: 'com.mojang', name: 'minecraft', version: minecraft_version
    mappings loom.layered() {
        officialMojangMappings()
    }
    modImplementation group: 'net.fabricmc', name: 'fabric-loader', version: fabric_loader_version
}
processResources {
    filesMatching("fabric.mod.json") {
        expand versionReplacements
    }
}
jar {
    filesMatching("*.mixin.json") {
        expand "refmap_target": "\x24{archivesBaseName}-"
    }
}
"""
        rule = """dependencies {
    implementation project(":Body")
    runtimeOnly files(project(":Body").sourceSets.impl.java.outputDir)
}
processResources {
    from project(":Body").sourceSets.main.output.resourcesDir
    dependsOn project(":Body").processResources
}
jar {
    from project(":Body").sourceSets.impl.java.outputDir
}
"""
        def check(a,b,c):
            recipe.reviewed_classpaths(a,b,c,"Body","bridge","impl")
        check(common,child,rule)
        for extra in ("\n    implementation 'example:extra:1'", "\n    compileOnly 'example:hidden:1'"):
            for i in range(3):
                scripts = [common,child,rule]
                scripts[i] = scripts[i].replace("dependencies {","dependencies {"+extra)
                with self.subTest(role=i, extra=extra), self.assertRaises(Refused):
                    check(*scripts)
        for extra in ("jar.from('extra')", "processResources.filter(Extra)",
                      "jar.archiveClassifier.set('other')", "jar.exclude('critical')"):
            with self.subTest(extra=extra), self.assertRaises(Refused):
                check(common,child+extra,rule)

    def test_cached_artifact_needs_external_pin_and_full_evidence(self):
        with tempfile.TemporaryDirectory() as t:
            dest = Path(t)/"independent"
            (dest/"logs").mkdir(parents=True)
            inputs = {"profile":"selected"}
            key = digest(render_json(inputs))
            name = "example-independent-intermediary.jar"
            logbytes, archive = b"log\n", b"archive"
            outputs = {name:archive}
            logs = {}
            for role in ("common","access","implementation","fabric"):
                log = "logs/"+role+".log"
                outputs[log] = logbytes
                logs[log] = digest(logbytes)
            data = {"kind":recipe.RECIPE, "status":recipe.LABEL, **recipe.PROTECTED, "inputs":inputs,
                    "inputs_sha256":key, "archive":{"name":name, "sha256":digest(archive), "bytes":len(archive)},
                    "logs_sha256":logs}
            outputs[recipe.RECORD] = render_json(data)
            for path, raw in outputs.items():
                (dest/path).write_bytes(raw)
            def cached(pin=digest(outputs[recipe.RECORD]), fingerprint=key):
                return recipe.check_cache(dest,pin,fingerprint,name,Path(t)/"original")
            self.assertEqual(cached(), data)
            with self.assertRaises(Refused):
                cached("f"*64)
            with self.assertRaises(Refused):
                cached(fingerprint="e"*64)
            for path, raw in outputs.items():
                (dest/path).write_bytes(raw+b"changed")
                with self.subTest(path=path), self.assertRaises(Refused):
                    cached()
                (dest/path).write_bytes(raw)
            wrong = render_json(data | {"loom_primary":"PASSED"})
            (dest/recipe.RECORD).write_bytes(wrong)
            with self.assertRaises(Refused):
                cached(digest(wrong))
            (dest/recipe.RECORD).write_bytes(outputs[recipe.RECORD])
            (dest/"extra.jar").write_bytes(b"unreviewed")
            with self.assertRaises(Refused):
                cached()


if __name__ == "__main__":
    unittest.main()
