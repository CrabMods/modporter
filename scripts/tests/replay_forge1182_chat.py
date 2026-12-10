"""Replay the production route against checksum-pinned, externally supplied authored files."""
import argparse
import hashlib
import pathlib
import re
import shutil
import subprocess
import tempfile

# These declarations describe test inputs, not applicability conditions in the production pass.
WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/items/PearleporterItem.java",
     "6c0931aa7b430a8f65f7cd33a58d7c1f6d7f8220e1ca727259561f6651555e79", (1, 2)),
    ("super-circuit", "TechnicalitiesMC/SuperCircuitMaker", "887dae42e55cc7b8e3f5b007f85caff53aaf0729",
     "src/main/java/com/technicalitiesmc/scm/client/screen/ConstantScreen.java",
     "c6ee8531b801ce7b3a3cbec107f7c2dbdc975e7abf46eac840a10390e3b3f11d", (0, 4)),
    ("goblins", "superlord9362/GoblinsAndDungeons", "170d658de3e074e52f0ad4c37f5eb7f0af0cbe8f",
     "src/main/java/superlord/goblinsanddungeons/common/item/GoblinCrownItem.java",
     "9767eda784d7fa07ff05155a239330c6ccc44a3c3bd9c18bf71fbd107be51aa2", (0, 2)),
)

ANIMATION_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/blocks/PetrifiedFlowerBlock.java",
     "654ac7e597bc5356c4dae2a02ab10949c84e161fcf6b02b0371a668a18238e26", (b"Random rand)",)),
    ("goblins", "superlord9362/GoblinsAndDungeons", "170d658de3e074e52f0ad4c37f5eb7f0af0cbe8f",
     "src/main/java/superlord/goblinsanddungeons/common/blocks/SoulAshCampfireBlock.java",
     "2b63ac28043a648173dad8c95fc2b6f524d2eebe5fa959d4a375a96a132995ad", (b"Random p_51290_)", b"Random random = p_51252_.getRandom()")),
)

PRODUCER_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/loot/functions/RandomPotionFunction.java",
     "7e03baceb6d0a10eb94ee76d8ea75fa43160c7e85714c0f4b282130e066d00ac",
     (b"Random random = context.getRandom()",)),
)

def expected(source, counts):
    root = b"net.minecraft.network.chat."
    target = b"import " + root + b"Component;"
    imports = re.compile(rb"import net\.minecraft\.network\.chat\.(?:TextComponent|TranslatableComponent);")
    used = target in source
    def substitute(_):
        nonlocal used
        if used:
            return b""
        used = True
        return target
    after = imports.sub(substitute, source)
    observed = [after.count(b"new TextComponent("), after.count(b"new TranslatableComponent(")]
    if tuple(observed) != counts:
        raise ValueError(f"Authored rule witness changed: {observed} != {counts}")
    return after.replace(b"new TextComponent(", b"Component.literal(").replace(
        b"new TranslatableComponent(", b"Component.translatable(")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sources", required=True, type=pathlib.Path,
                        help="folder with one <label>-source/<original relative path> per pinned input")
    parser.add_argument("--kind", choices=("chat", "random"), default="chat")
    parser.add_argument("--java", required=True)
    parser.add_argument("--classpath", required=True, help="ModPorter CLI and its runtime dependencies")
    parser.add_argument("--work-dir", type=pathlib.Path, required=True)
    args = parser.parse_args()
    def invoke(*arguments, count):
        command = [args.java, "-cp", args.classpath, "com.modporter.cli.MainKt", "port",
                   "--from", "forge@1.18.2", "--to", "forge@1.19.2",
                   "--experimental", "--offline", *arguments]
        result = subprocess.run(command, check=True, capture_output=True, text=True)
        observations = re.findall(r"Total changes:\s*(\d+)", result.stdout)
        if observations != [str(count)]:
            raise ValueError(f"Unexpected CLI preview/apply result: {result.stdout}")
    with tempfile.TemporaryDirectory(prefix="forge-1182-chat-", dir=args.work_dir) as root_path:
        root = pathlib.Path(root_path)

        random_source = args.kind == "random"
        witnesses = ANIMATION_WITNESSES + PRODUCER_WITNESSES if random_source else WITNESSES
        for i, (label, repo, ref, path, sha, rules) in enumerate(witnesses):
            witness = args.sources / f"{label}-source" / path
            before = witness.read_bytes()
            if hashlib.sha256(before).hexdigest() != sha:
                raise ValueError(f"Wrong authored Java bytes: {repo}@{ref}:{path}")
            incoming = root / f"{i}-{label}" / "in"
            output = root / f"{i}-{label}" / "out"
            data = incoming / path
            data.parent.mkdir(parents=True)
            shutil.copyfile(witness, data)
            (incoming / "build.gradle").write_text(
                'dependencies { minecraft "net.minecraftforge:forge:1.18.2-40.1.0" }\n', encoding="utf-8")
            if random_source:
                expected_bytes = before
                for old in rules:
                    if before.count(old) != 1:
                        raise ValueError("Authored Random usage must be unique")
                    expected_bytes = expected_bytes.replace(old, old.replace(b"Random", b"net.minecraft.util.RandomSource", 1))
                count, label_text = len(rules), f"native Random declarations={len(rules)}"
            else:
                expected_bytes = expected(before, rules)
                count, label_text = sum(rules), f"literal={rules[0]} translatable={rules[1]}"
            invoke("--src", str(incoming), "--dry-run", count=count)
            if data.read_bytes() != before:
                raise ValueError("CLI preview modified the authored input")
            invoke("--src", str(incoming), "--out", str(output), count=count)
            if data.read_bytes() != before or (output / path).read_bytes() != expected_bytes:
                raise ValueError("CLI changed bytes outside demonstrated API edits")
            invoke("--src", str(output), "--dry-run", count=0)
            print(f"{repo}@{ref}: {label_text}; exact output, immutable preview, idempotent")
if __name__ == "__main__":
    main()
