"""Verify the explicit Forge 1.18.1 common-rule edge on one pinned original project."""
import argparse
import hashlib
import pathlib
import re
import shutil
import subprocess
import tempfile

SOURCE = "7fef5390450e8d0f60f7ea9036bfc8c9e0bec933"
PINS = {
    "gradle.properties": "cca2668b7ca9853339d1cfc69f59df4c1be98b0d523c27422f9ce989f3ef6ebb",
    "build.gradle": "be4249d92fd2b8f3701410d23e0d4f8d4df85fd7d77b78e991811f036d31d659",
    "src/main/java/net/parkermc/advancementbook/blockentities/AdvancementBookstandBlockEntity.java":
        "2e0d9798e4e252a998d5466cd11b8bb2d9bc5c926a3793b8af2382110a4ba722",
    "src/main/java/net/parkermc/advancementbook/blockentities/AdvancementBookBlockEntities.java":
        "8353cb1af7abf8c804cd46c186205228693aa97e6a54c24fab929b9859cbe525",
    "src/main/java/net/parkermc/advancementbook/events/EventHandler.java":
        "35db9cf1e4b8abc92a454cd0bc2fabde0afc76b4aa968a67543d1f3edbaee5d0",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=pathlib.Path, required=True)
    parser.add_argument("--work-dir", type=pathlib.Path, required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    for path, sha in PINS.items():
        if hashlib.sha256((args.source / path).read_bytes()).hexdigest() != sha:
            raise ValueError(f"Unexpected original bytes: {path}")
    with tempfile.TemporaryDirectory(prefix="declared-1181-", dir=args.work_dir) as working:
        root = pathlib.Path(working)
        source = root / "in"
        target = root / "out"
        shutil.copytree(args.source, source, ignore=shutil.ignore_patterns(".git", ".gradle", "build"))
        original = {p.relative_to(source): p.read_bytes() for p in source.rglob("*") if p.is_file()}
        expected = {}
        for path, before in original.items():
            after = before
            if path.name == "AdvancementBookstandBlockEntity.java":
                after = after.replace(b"import net.minecraft.network.chat.TranslatableComponent;", b"")
                after = after.replace(b"new TranslatableComponent(", b"Component.translatable(")
            elif path.name == "AdvancementBookBlockEntities.java":
                after = after.replace(b"ForgeRegistries.BLOCK_ENTITIES", b"ForgeRegistries.BLOCK_ENTITY_TYPES")
            elif path.name == "EventHandler.java":
                after = after.replace(b"EntityJoinWorldEvent", b"EntityJoinLevelEvent")
                after = after.replace(b"event.getWorld()", b"event.getLevel()")
            expected[path] = after

        def invoke(version, *extra):
            return subprocess.run([args.java, "-cp", args.classpath, "com.modporter.cli.MainKt", "port",
                                   "--from", "forge@" + version, "--to", "forge@1.19.2",
                                   "--experimental", "--offline", *extra],
                                  capture_output=True, text=True)

        def changes(result, count):
            if result.returncode != 0 or re.findall(r"Total changes:\s*(\d+)", result.stdout) != [str(count)]:
                raise AssertionError(result.stdout + result.stderr)

        mismatched = invoke("1.18.2", "--src", str(source), "--dry-run")
        if mismatched.returncode == 0 or "conflicts with detected Minecraft versions [1.18.1]" not in (
                mismatched.stdout + mismatched.stderr):
            raise AssertionError("Existing source-version guard did not reject a mislabelled project")
        changes(invoke("1.18.1", "--src", str(source), "--dry-run"), 5)
        changes(invoke("1.18.1", "--src", str(source), "--out", str(target)), 5)
        for path, before in original.items():
            if (source / path).read_bytes() != before or (target / path).read_bytes() != expected[path]:
                raise AssertionError(f"Changed authored behavior or unplanned bytes: {path}")
        if set(expected) != {p.relative_to(target) for p in target.rglob("*") if p.is_file()}:
            raise AssertionError("Unplanned source tree files")
        changes(invoke("1.18.1", "--src", str(target), "--dry-run"), 0)
        print(f"Advancement Book author {SOURCE}: exact declared 1.18.1; common edits=5; version conflict retained; save untouched")


if __name__ == "__main__":
    main()
