#!/usr/bin/env python3
"""Exercise a single reviewed role family across a whole Java source cohort."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

jdk, cp, modern, legacy, directory, *selected_cases = sys.argv[1:]
dest = Path(directory).resolve()
dest.mkdir()
java = Path(jdk).resolve() / "java"
javac = java.with_name("javac")
modern, legacy = Path(modern).resolve(), Path(legacy).resolve()
envelope = {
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
header = "PUBLISHER_1201_TO_FORGE_435_NOISE_RESOURCE_KEYS"
rule_id = "forge1192-reviewed-noise-resource-keys"
roles = {
    "AlphaNoise": ("synth.NormalNoise.NoiseParameters", "NOISE", "NOISE_REGISTRY"),
    "MidSettings": ("NoiseGeneratorSettings", "NOISE_SETTINGS", "NOISE_GENERATOR_SETTINGS_REGISTRY"),
    "ZuluDensity": ("DensityFunction", "DENSITY_FUNCTION", "DENSITY_FUNCTION_REGISTRY"),
}
prefix = "src/main/java/witness/"
modern_owner = "net.minecraft.core.registries.Registries"
target_owner = "net.minecraft.core.Registry"
common = "package witness;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\n"

def file(name, element, qualifier, member, extra=""):
    return common + extra + f"""final class {name} {{
    static ResourceKey<net.minecraft.world.level.levelgen.{element}> create(ResourceLocation id) {{
        return ResourceKey.create({qualifier}.{member}, id);
    }}
}}
"""

def digest(data):
    return hashlib.sha256(data).hexdigest()

def graph(root):
    return {p.relative_to(root).as_posix(): digest(p.read_bytes())
            for p in sorted(root.rglob("*")) if p.is_file()}

def create(root, files):
    for path, src in files.items():
        output = root / path
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(src, encoding="utf-8")

def run(argv, name):
    p = subprocess.run(argv, check=False, capture_output=True, timeout=120)
    raw = p.stdout + p.stderr
    (dest / (name + ".raw")).write_bytes(raw)
    print(name, p.returncode, digest(raw), flush=True)
    return p.returncode, raw

cases = selected_cases or ["port", "reverse-qualified", "analyze", "default", "mixed-stage", "wrong-role", "wrong-factory", "too-many-edits"]
for case in cases:
    (source, staged, output) = [dest / (case + suffix) for suffix in ("-source", "-staged", "-output")]
    src, projected = dict(envelope), dict(envelope)
    order = list(roles)
    if case == "reverse-qualified":
        order.reverse()
    for name in order:
        element, new, old = roles[name]
        if name == "ZuluDensity" and case == "wrong-role":
            new, old = roles["AlphaNoise"][1:]
        imported = case != "reverse-qualified"
        arg = "Registries" if imported else modern_owner
        extra = "import " + modern_owner + ";\n" if imported else ""
        key = prefix + name + ".java"
        src[key] = file(name, element, arg, new, extra)
        projected[key] = file(name, element, target_owner, old)
        if name == "ZuluDensity" and case == "mixed-stage":
            projected[key] = file(name, element, target_owner, old).replace("id);", "id.withSuffix(\"_changed\"));")
        if name == "ZuluDensity" and case == "wrong-factory":
            src[key] = src[key].replace("ResourceKey.create(", "Other.create(")
            projected[key] = projected[key].replace("ResourceKey.create(", "Other.create(")
    src[prefix + "ReadAll.java"] = projected[prefix + "ReadAll.java"] = (
        common + "final class ReadAll {\n"
        "    static ResourceKey<?>[] all(ResourceLocation id) {\n"
        "        return new ResourceKey<?>[]{AlphaNoise.create(id), MidSettings.create(id), ZuluDensity.create(id)};\n"
        "    }\n}\n")
    if case == "too-many-edits":
        for i in range(6):
            name = f"Extra{i}"
            path = prefix + name + ".java"
            element, new, old = roles["AlphaNoise"]
            src[path] = file(name, element, modern_owner, new)
            projected[path] = file(name, element, target_owner, old)
    create(source, src)
    create(staged, projected)
    before, target = graph(source), graph(staged)
    reviewed = dest / (case + ".tsv")
    reviewed.write_text("profile\t" + header + "\n" +
        "".join(f"file\t{sha}\t{path}\n" for path, sha in before.items()) +
        f"staged\t{staged}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n", encoding="utf-8")
    report = dest / (case + ".json")
    analyze = case in ("analyze", "default")
    args = [java, "-XX:+PerfDisableSharedMem", "-Djava.io.tmpdir=" + str(dest), "-Xmx290m",
            "-cp", cp, "com.modporter.cli.MainKt", "analyze" if analyze else "port",
            "--src", source, "--from", "forge@1.20.1", "--to", "forge@1.19.2",
            "--experimental", "--rule-report", report]
    if not analyze:
        args.extend(["--out", output, "--offline", "--no-resolve-deps"])
    if case != "default":
        args.extend(["--route-rule-inputs", reviewed])
    ret, raw = run(args, case)
    assert graph(source) == before and graph(staged) == target
    failures = {"mixed-stage": b"scope bytes differ", "wrong-role": b"unresolved reviewed original",
                "wrong-factory": b"ResourceKey.create site",
                "too-many-edits": b"Expected one to eight"}
    if case in failures:
        assert ret == 1 and failures[case] in raw and not output.exists(), raw.decode()
        continue
    assert ret == 0, raw.decode()
    rules = [r for row in json.loads(report.read_text(encoding="utf-8"))["passes"]
             for r in row["rules"] if r["ruleId"] == rule_id]
    if case == "default":
        assert not rules
    else:
        assert len(rules) == 1
        assert [rules[0][k] for k in ("changes", "accepted", "refused", "fallbacks")] == [3, 3, 0, 0]
    if analyze:
        assert not output.exists()
    else:
        all_java = sorted((output / prefix).glob("*.java"))
        assert len(all_java) == 4
        assert all((output / path).read_text(encoding="utf-8") == projected[path]
                   for path in projected if path.endswith(".java"))
        classes = dest / (case + "-classes")
        classes.mkdir()
        target_cp = ":".join(line.split("\t")[1] for line in legacy.read_text().splitlines())
        status, output_raw = run([javac, "-J-XX:+PerfDisableSharedMem", "-J-Djava.io.tmpdir=" + str(dest),
                                  "-Xlint:all", "-Werror", "-proc:none", "-cp", target_cp, "-d", classes, *all_java],
                                 case + "-javac")
        assert status == 0, output_raw.decode()
