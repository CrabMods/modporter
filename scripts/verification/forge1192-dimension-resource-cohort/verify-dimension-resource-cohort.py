#!/usr/bin/env python3
"""Exercise the ordinary explicit Forge 1.20.1 to 1.19.2 dimension role cohort."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

jdk, cp, modern, legacy, directory, *cases = sys.argv[1:]
out = Path(directory).resolve()
out.mkdir()
java = Path(jdk).resolve() / "java"
javac = java.with_name("javac")
modern, legacy = Path(modern).resolve(), Path(legacy).resolve()
paths = {
    "gradle.properties": "minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
    "build.gradle": """plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}
minecraft {
    mappings channel: mapping_channel, version: mapping_version
}
dependencies {
    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"
}
""",
    "gradle/wrapper/gradle-wrapper.properties":
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n",
}
java_path = "src/main/java/witness/DimensionKeys.java"
base = """package witness;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
final class DimensionKeys {
    private static final ResourceLocation ID = new ResourceLocation("independent", "same_dimension");
    static final ResourceKey<DimensionType> TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ID);
    static final ResourceKey<Level> LEVEL = ResourceKey.create(Registries.DIMENSION, ID);
    static ResourceKey<LevelStem> stem() {
        return ResourceKey.create(Registries.LEVEL_STEM, ID);
    }
}
"""

def put(root, path, content):
    p = root / path
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(content, encoding="utf-8")

def digest(b):
    return hashlib.sha256(b).hexdigest()

def snapshot(root):
    return {p.relative_to(root).as_posix(): digest(p.read_bytes()) for p in sorted(root.rglob("*")) if p.is_file()}

def run(cmd, label):
    proc = subprocess.run(cmd, check=False, capture_output=True, timeout=100)
    raw = proc.stdout + proc.stderr
    (out / (label + ".raw")).write_bytes(raw)
    print(label, proc.returncode, digest(raw), flush=True)
    return proc.returncode, raw

for case in cases or ["pair", "qualified", "cross-role", "wrong-stage", "wrong-factory", "cross-cast", "untouched", "analyze"]:
    src, staged, dst = [out / (case + suffix) for suffix in ["-src", "-stage", "-out"]]
    original = base
    if case == "qualified":
        original = original.replace("import net.minecraft.core.registries.Registries;\n", "").replace(
            "Registries.", "net.minecraft.core.registries.Registries.")
    if case == "cross-role":
        original = original.replace("Registries.DIMENSION,", "Registries.LEVEL_STEM,", 1)
    if case == "wrong-factory":
        original = original.replace("ResourceKey.create(", "Foreign.create(")
    if case == "cross-cast":
        # Dimension and LevelStem use the same runtime registry ID, but their
        # nominal role must not be accepted through unchecked conversion.
        original = original.replace("ResourceKey.create(Registries.DIMENSION, ID)",
            "(ResourceKey<Level>)(ResourceKey<?>)ResourceKey.create(Registries.LEVEL_STEM, ID)")
    expected = (original.replace("import net.minecraft.core.registries.Registries;\n", "")
                .replace("net.minecraft.core.registries.Registries.", "Registries."))
    for role in ("DIMENSION_TYPE", "DIMENSION", "LEVEL_STEM"):
        expected = expected.replace("Registries." + role + ",", "net.minecraft.core.Registry." + role + "_REGISTRY,")
    if case == "wrong-stage":
        expected = expected.replace("Registry.DIMENSION_REGISTRY,", "Registry.LEVEL_STEM_REGISTRY,", 1)
    for root, source in [(src, original), (staged, expected)]:
        for path, content in paths.items():
            put(root, path, content)
        put(root, java_path, source)
    before, checked = snapshot(src), snapshot(staged)
    profile = out / (case + ".tsv")
    profile.write_text(
        "profile\tPUBLISHER_1201_TO_FORGE_435_DIMENSION_RESOURCE_COHORT\n"
        + "".join(f"file\t{sha}\t{path}\n" for path, sha in before.items())
        + f"staged\t{staged}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n",
        encoding="utf-8")
    analyze = case in {"untouched", "analyze"}
    args = [java, "-XX:+PerfDisableSharedMem", "-Djava.io.tmpdir=" + str(out), "-Xmx310m",
            "-cp", cp, "com.modporter.cli.MainKt", "analyze" if analyze else "port",
            "--src", src, "--from", "forge@1.20.1", "--to", "forge@1.19.2",
            "--experimental", "--rule-report", out / (case + ".json")]
    if not analyze:
        args += ["--out", dst, "--offline", "--no-resolve-deps"]
    if case != "untouched":
        args += ["--route-rule-inputs", profile]
    status, raw = run(args, case)
    assert snapshot(src) == before and snapshot(staged) == checked
    expected_refusals = {"cross-role": b"unresolved reviewed original",
                         "wrong-stage": b"scope bytes differ",
                         "wrong-factory": b"ResourceKey.create site",
                         "cross-cast": b"ResourceKey.create site"}
    if case in expected_refusals:
        assert status == 1 and expected_refusals[case] in raw and not dst.exists(), raw.decode()
    elif analyze:
        assert status == 0 and not dst.exists(), raw.decode()
        report = json.loads((out / (case + ".json")).read_text(encoding="utf-8"))
        has_feature_rule = '"forge1192-reviewed-dimension-resource-cohort"' in json.dumps(report)
        assert has_feature_rule == (case == "analyze")
    else:
        assert status == 0 and (dst / java_path).read_text(encoding="utf-8") == expected, raw.decode()
        classes = out / (case + "-classes")
        classes.mkdir()
        target_cp = ":".join(line.split("\t")[1] for line in legacy.read_text().splitlines())
        rc, raw = run([javac, "-J-XX:+PerfDisableSharedMem", "-J-Djava.io.tmpdir=" + str(out),
                       "-Xlint:all", "-proc:none", "-cp", target_cp, "-d", classes, dst / java_path],
                      case + "-target-javac")
        assert rc == 0, raw.decode()
        assert raw.count(b"warning:") == 1 and b"[removal] ResourceLocation(String,String)" in raw, raw.decode()
