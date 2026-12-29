"""Standalone component gate. Uses the public recipe or an explicit verified lock."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "forge-1.18.2-to-fabric-1.18.2"
BACKEND = Path(__file__).resolve().parents[1]

# Exact (visible edits, accepted matches) for the checked-in project. Scope edits are
# 27 removed imports plus the three retained Item/KeyMapping type references.
EXPECTED = {
    "layout": (0, 0), "sdk": (0, 0), "gradle": (4, 0), "metadata": (2, 0),
    "scope": (30, 0), "entrypoint": (12, 4), "registry": (4, 2),
    "lifecycle": (1, 1), "tick": (2, 2), "interaction": (2, 2), "command": (1, 1),
    "keybinding": (1, 1), "render": (1, 1), "tooltip": (1, 1),
}

# Schema v1 only gives totals in JSON. Match moved code to its original declaration
# in the Markdown report, where the full before/after text is available.
EDIT = re.compile(r"^- \*\*([^*\n]+):([1-9][0-9]*)\*\* - Convert ([a-z]+)\n"
                  r"  - Before: `([^`]*)`\n  - After: `([^`]*)`$", re.MULTILINE)
HANDLERS = {
    ("Display", 16, "render"): "HudRenderCallback.EVENT.register(",
    ("Display", 23, "tooltip"): "ItemTooltipCallback.EVENT.register(",
    ("Display", 28, "tick"): "ClientTickEvents.START_CLIENT_TICK.register((_mpClient) -> { frames++; });",
    ("Hooks", 17, "lifecycle"): "ServerLifecycleEvents.SERVER_STARTED.register(",
    ("Hooks", 22, "tick"): "ServerTickEvents.END_SERVER_TICK.register((_mpServer) -> { ticks++; });",
    ("Hooks", 27, "interaction"): "UseBlockCallback.EVENT.register(",
    ("Hooks", 32, "interaction"): "UseItemCallback.EVENT.register(",
    ("Hooks", 37, "command"): "CommandRegistrationCallback.EVENT.register(",
    ("Keys", 14, "keybinding"): "KeyBindingHelper.registerKeyBinding(KEY);",
}


def verify_attribution(markdown):
    text = markdown.read_text(encoding="utf-8")
    total = sum(changes for changes, _ in EXPECTED.values())
    if not {"**Mode**: APPLIED", f"- Route: `{ROUTE}`", f"**Total changes**: {total}"} <= set(text.splitlines()):
        raise ValueError("Markdown does not describe the applied fixture")
    edits = {}
    for file, line, rule, before, after in EDIT.findall(text):
        if rule == "scope":
            continue
        key = (file, int(line), rule)
        if key in edits:
            raise ValueError("Duplicate Java edit")
        edits[key] = before, " ".join(after.split())

    def take(owner, line, rule):
        key = (f"src/main/java/org/example/{owner}.java", line, rule)
        if key not in edits:
            raise ValueError(f"Missing fixture edit at {owner}:{line} for {rule}")
        return edits.pop(key)

    for location, binding in HANDLERS.items():
        before, after = take(*location)
        if (not before.startswith("@SubscribeEvent") or binding not in after
                or after.count("TickEvents.") != int(location[2] == "tick")):
            raise ValueError("Missing or misplaced subscriber binding")
    for line, name in ((15, "LAMP"), (16, "SHADE")):
        before, after = take("Lamp", line, "registry")
        if (f"RegistryObject<Item> {name} =" not in before or f"Supplier<net.minecraft.item.Item> {name} =" not in after
                or f"_mpStored_{name} = net.minecraft.util.registry.Registry.register(" not in after
                or f'", "{name.lower()}"), new net.minecraft.item.Item(' not in after
                or after.count("Registry.register(") != 1):
            raise ValueError("Registration is not owned by its source handle")
    for line in (14, 18):
        if take("Lamp", line, "registry")[1]:
            raise ValueError("Unexpected code on registry or bus removal")
    for owner, annotation, close in (("Display", 11, 32), ("Hooks", 11, 41), ("Keys", 10, 18), ("Lamp", 11, 26)):
        client = "Client" if owner in ("Display", "Keys") else ""
        binder = "" if owner == "Lamp" else "_mpBind(); } private static void _mpBind() { "
        shell = f"@Override public void onInitialize{client}() {{ {binder}}}"
        if (take(owner, annotation, "entrypoint")[1]
                or take(owner, annotation + 1, "entrypoint")[1] != f"implements net.fabricmc.api.{client}ModInitializer"
                or take(owner, close, "entrypoint")[1] != shell):
            raise ValueError("Unexpected initializer shell or misattributed code")
    if edits:
        raise ValueError("Unexpected Java edits")


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Ambiguous rule report")
    return fields


def verify_report(path, markdown):
    report = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    if (type(report.get("schemaVersion")) is not int or report["schemaVersion"] != 1
            or report.get("route") != ROUTE or report.get("dryRun") is not False
            or not isinstance(report.get("passes"), list) or len(report["passes"]) != 1):
        raise ValueError("Expected one applied pass on the 1.18.2 route")
    result, = report["passes"]
    if (result.get("pass") != "Forge 1.18.2 to Fabric 1.18.2 (PROTOCOL_V1)" or result.get("status") != "ran"
            or any(result.get(key) != [] for key in ("errors", "skipped", "refusals", "fallbacks"))):
        raise ValueError("Skipped or blocked migration pass")
    expected = {"forge1182.fabric1182." + key: counts for key, counts in EXPECTED.items()}
    for rule in result["rules"]:
        counts = expected.pop(rule["ruleId"], None)
        if (counts is None or rule.get("registered") is not True
                or any(type(rule.get(k)) is not int for k in ("changes", "accepted", "hiddenChanges", "refused", "fallbacks"))
                or (rule["changes"], rule["accepted"]) != counts
                or any(rule[k] != 0 for k in ("hiddenChanges", "refused", "fallbacks"))):
            raise ValueError("Unexpected rule or unverified outcome")
    if expected:
        raise ValueError("Missing registered rule outcomes")
    verify_attribution(markdown)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1182_FABRIC1182_SDK_LOCK"))
    args = parser.parse_args()
    producer = args.jar.resolve(strict=True)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules = work / "rule-report.json"
    if any(p.exists() for p in (src, out, report, rules, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    if args.sdk_lock is not None:
        lock = args.sdk_lock.resolve(strict=True)
    else:
        spec = importlib.util.spec_from_file_location("route_sdk", BACKEND / "validation/prepare_sdk.py")
        recipe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(recipe)
        lock = Path(recipe.prepare_sdks(work / "sdk", BACKEND.parents[1], gradle_home=home,
                                        jdk17_home=jdk, mappings="yarn")["sdkLock"])
    lock_hash = digest(lock)
    producer_hash = digest(producer)
    shutil.copytree(BACKEND / "src/test/resources/forge1182", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    subprocess.run([java, "-jar", producer, "port", "--src", src, "--out", out, "--experimental",
                    "--from", "forge@1.18.2", "--to", "fabric@1.18.2", "--offline",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules], env=env, cwd=work, check=True)
    rules_hash, report_hash = digest(rules), digest(report)
    verify_report(rules, report)
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    subprocess.run([java, "-cp", out / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "remapJar", "--no-daemon", "--console=plain", "--max-workers=2"],
                   cwd=out, env=env, check=True)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    with zipfile.ZipFile(jar) as archive:
        descriptor = json.loads(archive.read("fabric.mod.json"))
        entries = descriptor["entrypoints"]
        if ("META-INF/mods.toml" in archive.namelist() or not entries["main"] or not entries["client"]
                or any(name.replace(".", "/") + ".class" not in archive.namelist()
                       for name in entries["main"] + entries["client"])):
            raise RuntimeError("Missing or conflicting packaged entrypoints")
    if (digest(producer) != producer_hash or digest(lock) != lock_hash
            or digest(rules) != rules_hash or digest(report) != report_hash):
        raise RuntimeError("Producer, SDK lock or migration reports changed during smoke")
    receipt = dict(passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", ruleReport=rules.name, ruleReportSha256=rules_hash,
                   built=[jar.relative_to(work).as_posix()])
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
