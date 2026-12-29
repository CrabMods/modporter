"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import hashlib
import importlib.util
from io import BytesIO
import json
import os
from pathlib import Path
import shutil
import subprocess
import tomllib
import zipfile

ROUTE = "fabric-1.19.2-to-forge-1.19.2"
BACKEND = Path(__file__).resolve().parents[1]
MOD = b"Lnet/minecraftforge/fml/common/Mod;"
SUBSCRIBER = b"Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber;"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk(major):
    home = Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]).resolve(strict=True)
    if not any(line.startswith(f'JAVA_VERSION="{major}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def check_rules(path):
    evidence = json.loads(path.read_bytes())
    if evidence["route"] != ROUTE or evidence["dryRun"] is not False or evidence["schemaVersion"] != 1:
        raise ValueError("Wrong route or preview report")
    accepted = set()
    for step in evidence["passes"]:
        if step["status"] != "ran" or any(step[key] for key in ("errors", "skipped", "refusals", "fallbacks")):
            raise ValueError(f"Unclean or missing pass {step['pass']}")
        for rule in step["rules"]:
            if rule["refused"] or rule["fallbacks"] or rule["hiddenChanges"] or not rule["registered"]:
                raise ValueError(f"Unverified rule {rule['ruleId']}")
            if rule["changes"] > 0 and rule["accepted"] == rule["changes"]:
                accepted.add(rule["ruleId"])
    required = {"gradle", "properties", "wrapper", "metadata", "pack", "entrypoint", "client",
                "lifecycle", "tick", "registry", "item-group", "networking", "keybind", "tooltip"}
    if not {"f2f.1192." + rule for rule in required} <= accepted:
        raise ValueError("The fixture did not exercise every migration rule")


class ClassReader:
    """Read class-level annotation evidence, never infer it from constant pool strings."""

    def __init__(self, data):
        self.stream = BytesIO(data)
        self.utf = {}
        self.classes = {}
        self.numeric = {}

    def take(self, size):
        value = self.stream.read(size)
        if len(value) != size:
            raise ValueError("Truncated class file")
        return value

    def number(self, size=2):
        return int.from_bytes(self.take(size), "big")

    def string(self):
        index = self.number()
        if index not in self.utf:
            raise ValueError("Expected a UTF-8 constant")
        return self.utf[index]

    def attributes(self):
        for _ in range(self.number()):
            name = self.string()
            yield name, self.take(self.number(4))

    def annotations(self, owner):
        if self.take(4) != b"\xca\xfe\xba\xbe":
            raise ValueError("Invalid class file")
        self.take(4)  # minor and major version
        # JVMS 4.4. Long and double constants each occupy two slots.
        sizes = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
                 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
        count, index = self.number(), 1
        while index < count:
            tag = self.number(1)
            if tag == 1:
                self.utf[index] = self.take(self.number())
            elif tag == 7:
                self.classes[index] = self.number()
            elif tag in sizes:
                if tag in (3, 4, 5, 6):
                    self.numeric[index] = tag
                self.take(sizes[tag])
            else:
                raise ValueError("Unknown constant pool tag")
            index += 2 if tag in (5, 6) else 1
        self.take(2)  # access flags
        if self.utf.get(self.classes.get(self.number())) != owner.encode():
            raise ValueError(f"Incorrect class identity for {owner}")
        self.take(2)  # superclass
        self.take(2 * self.number())  # interfaces
        for _ in range(2):  # fields, then methods (including their own annotations)
            for _ in range(self.number()):
                self.take(6)
                for _ in self.attributes():
                    pass
        bodies = {}
        for name, body in self.attributes():
            if name in (b"RuntimeVisibleAnnotations", b"RuntimeInvisibleAnnotations"):
                if name in bodies:
                    raise ValueError("Duplicate annotation attribute")
                bodies[name] = body
        if self.stream.read(1):
            raise ValueError("Trailing class data")
        annotations = {}
        for name, body in bodies.items():
            self.stream = BytesIO(body)
            seen = set()
            for _ in range(self.number()):
                descriptor, values = self.annotation(0)
                if descriptor in seen:
                    raise ValueError("Duplicate class annotation")
                seen.add(descriptor)
                if descriptor in (MOD, SUBSCRIBER):
                    if name != b"RuntimeVisibleAnnotations":
                        raise ValueError("Forge annotations must be runtime-visible")
                    annotations[descriptor] = values
            if self.stream.read(1):
                raise ValueError("Trailing annotation data")
        return annotations

    def annotation(self, depth):
        descriptor = self.string()
        values = {}
        for _ in range(self.number()):
            name = self.string()
            if name in values:
                raise ValueError("Duplicate annotation element")
            values[name] = self.element(depth)
        return descriptor, values

    def element(self, depth):
        # JVMS 4.7.16.1. Consume every element, including nested unrelated
        # annotations, but only a top-level annotation can identify an owner.
        if depth > 64:
            raise ValueError("Excessive annotation nesting")
        tag = self.take(1)
        if tag == b"s":
            return self.string()
        if tag == b"e":
            return self.string(), self.string()
        if tag == b"[":
            return [self.element(depth + 1) for _ in range(self.number())]
        if tag == b"@":
            self.annotation(depth + 1)
        elif tag == b"c":
            self.string()
        elif tag in b"BCDFIJSZ":
            expected = {b"D": 6, b"F": 4, b"J": 5}.get(tag, 3)
            if self.numeric.get(self.number()) != expected:
                raise ValueError("Incorrect numeric annotation constant")
        else:
            raise ValueError("Unknown annotation element tag")
        return None


def check_entrypoints(built, fabric, mod_id):
    (main,) = fabric["entrypoints"]["main"]
    (client,) = fabric["entrypoints"]["client"]
    main, client = main.replace(".", "/"), client.replace(".", "/")
    bridge = main + "ForgeEntrypoint"
    if len({main, bridge, client}) != 3 or mod_id != fabric["id"]:
        raise ValueError("Ambiguous entrypoints or inconsistent descriptor id")
    expected = {
        main: {},
        bridge: {MOD: {b"value": mod_id.encode()}},
        client: {SUBSCRIBER: {
            b"modid": mod_id.encode(),
            b"value": [(b"Lnet/minecraftforge/api/distmarker/Dist;", b"CLIENT")],
            b"bus": (b"Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber$Bus;", b"MOD"),
        }},
    }
    seen = set()
    for entry in built.infolist():
        if not entry.filename.endswith(".class"):
            continue
        owner = entry.filename.removesuffix(".class")
        if owner in seen:
            raise ValueError(f"Duplicate class {owner}")
        seen.add(owner)
        annotations = ClassReader(built.read(entry)).annotations(owner)
        if MOD in annotations and owner != bridge:
            raise ValueError(f"Unexpected Forge @Mod owner {owner}")
        if owner in expected and annotations != expected[owner]:
            raise ValueError(f"Incorrect Forge annotations on {owner}")
    if not expected.keys() <= seen:
        raise ValueError("Missing entrypoint class")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FABRIC1192_FORGE1192_SDK_LOCK"))
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    result = args.result.resolve()
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    cli, target = jdk("21"), jdk("17")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    source, project, report = work / "source", work / "converted", work / "report.md"
    rules = work / "rules.json"
    if result.parent != work or any(path.exists() for path in (source, project, report, rules, result)):
        raise ValueError("Expected a fresh component work directory and receipt")
    if args.sdk_lock is not None:
        lock = args.sdk_lock.resolve(strict=True)
    else:
        spec = importlib.util.spec_from_file_location("route_sdk", BACKEND / "validation/prepare_sdk.py")
        recipe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(recipe)
        lock = Path(recipe.prepare_sdks(work / "sdk", BACKEND.parents[1], gradle_home=home,
                                        jdk17_home=target.parents[1], mappings="official")["sdkLock"])
    lock_hash = digest(lock)
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    subprocess.run([cli, "-jar", jar, "port", "--src", source, "--out", project,
                    "--from", "fabric@1.19.2", "--to", "forge@1.19.2", "--experimental",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules], check=True, cwd=work, timeout=900)
    check_rules(rules)
    summary = report.read_text(encoding="utf-8").splitlines()
    if any(f"**Total {field}**: 0" not in [s.removeprefix("- ").strip() for s in summary]
           for field in ("errors", "skipped")):
        raise ValueError("Expected zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "jar", "--no-daemon", "--max-workers=3", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if digest(lock) != lock_hash:
        raise ValueError("SDK lock changed during smoke")
    if len(artifacts) != 1 or digest(jar) != producer:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        names = built.namelist()
        if (len(names) != len(set(names)) or not {"META-INF/mods.toml", "pack.mcmeta"}.issubset(names)
                or "fabric.mod.json" in names or built.testzip()):
            raise ValueError("Incomplete or corrupt target mod")
        if json.loads(built.read("pack.mcmeta"))["pack"]["pack_format"] != 9:
            raise ValueError("Wrong resource pack format")
        mods = tomllib.loads(built.read("META-INF/mods.toml").decode())
        fabric = json.loads((source / "src/main/resources/fabric.mod.json").read_bytes())
        if (mods["modLoader"] != "javafml" or mods["loaderVersion"] != "[43,)" or
                [mod["modId"] for mod in mods["mods"]] != [fabric["id"]] or
                {d["modId"]: d["versionRange"] for d in mods["dependencies"][fabric["id"]]} !=
                {"minecraft": "[1.19.2]", "forge": "[43.5.0,44)"}):
            raise ValueError("Incorrect Forge descriptor or version bindings")
        check_entrypoints(built, fabric, mods["mods"][0]["modId"])
        for name in built.namelist():
            if name.endswith(".class") and b"net/fabricmc/" in built.read(name):
                raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, sdkLock=lock_hash, report=report.name, project=project.name,
                       built=[artifacts[0].relative_to(work).as_posix()]), stream, indent=2)


if __name__ == "__main__":
    main()
