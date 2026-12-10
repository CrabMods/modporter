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

PLACEMENT_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/world/DebugPlacement.java",
     "8e29c5a4630bd18a610e9bebbe7e28ab04a36ccab222f69f907345c350191d4b", (b"Random p_191836_,",)),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/world/DimensionPlacement.java",
     "7c2c3a04200d9ded1c8e65874a4fff4764b9e448a94063369068daa745f58a23", (b"Random p_191836_,",)),
)

MISSING_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/events/forge/mappings/Remaps.java",
     "583ae5b3cf483bfebefe47769da019781fab240de484b73899c54cd36a5d11f8",
     ((b"Item", b"ITEMS"), (b"Block", b"BLOCKS"), (b"EntityType<?>", b"ENTITY_TYPES"))),
)

REGISTRY_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/capability/PlayerShoulderCapability.java",
     "9b74a76d4577fb81268bd969d5a955ea1fef590a523b9fc552d877af44d5a60d", (b"ForgeRegistries.ENTITIES",)),
    ("goblins", "superlord9362/GoblinsAndDungeons", "170d658de3e074e52f0ad4c37f5eb7f0af0cbe8f",
     "src/main/java/superlord/goblinsanddungeons/init/EntityInit.java",
     "ea77b6cf50ad4895733af65572334eba1ecdaa5542cbd013fa9e69e57eb75947", (b"ForgeRegistries.ENTITIES",)),
)

EVENT_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/events/forge/ShoulderHandler.java",
     "a017d7b36f21b3cdc4a8e8a749bd8c84c7e04bd73e687952d3ca51116a87b5d5",
     ((b"event.getWorld()", b"event.getLevel()", 1), (b"event.getPlayer()", b"event.getEntity()", 1),
      (b"event.getEntityLiving()", b"event.getEntity()", 1))),
    ("goblins", "superlord9362/GoblinsAndDungeons", "170d658de3e074e52f0ad4c37f5eb7f0af0cbe8f",
     "src/main/java/superlord/goblinsanddungeons/common/CommonEvents.java",
     "af49198fe6b303953f2ad6b5200dedc34399988232135141454d9c37e6f8e01f",
     ((b"import net.minecraftforge.event.entity.EntityJoinWorldEvent;", b"import net.minecraftforge.event.entity.EntityJoinLevelEvent;", 1),
      (b"EntityJoinWorldEvent event", b"EntityJoinLevelEvent event", 2),
      (b"net.minecraftforge.event.world.BlockEvent", b"net.minecraftforge.event.level.BlockEvent", 1),
      (b"event.getWorld()", b"event.getLevel()", 3))),
)

DATAGEN_WITNESSES = (
    ("mcjty", "McJty/TutorialV3", "270ff33667f209ba73d0d83d7cd4efcbb17b2c99",
     "src/main/java/com/example/tutorialv3/datagen/DataGenerators.java",
     "a4c73a67f96ea63c2dfceae912d66862c207e1314244d9ab06519dacf370188e",
     ((b"net.minecraftforge.forge.event.lifecycle.GatherDataEvent", b"net.minecraftforge.data.event.GatherDataEvent", 1),
      (b"generator.addProvider(", b"generator.addProvider(true, ", 9))),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/events/mod/DataSetup.java",
     "0518d0e54943571ab9bf2914a18eed6a9371332d15cd4d9ec3fcd5296a6c472c",
     ((b"net.minecraftforge.forge.event.lifecycle.GatherDataEvent", b"net.minecraftforge.data.event.GatherDataEvent", 1),
      (b".addProvider(new ", b".addProvider(true, new ", 3))),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/integration/DTIntegration.java",
     "ac27eb3d6e53776fa0071e4ff2d3457c872ddc5c42ce32238e73b3f1f8efe0fe",
     ((b"net.minecraftforge.forge.event.lifecycle.GatherDataEvent", b"net.minecraftforge.data.event.GatherDataEvent", 1),)),
)

ARMOR_PARENT = ("src/main/java/mysticmods/mysticalworld/items/modified/ModifiedArmorItem.java",
                "e313db0256d4fa52ec8f2538321c401b3e89c7cdccfd591ad20088f77ab45e84")
ARMOR_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/items/AntlerHatItem.java",
     "ea2b9828f8ce4e369a159d796bedf9913e71e23ad88be0c355e1e73f57f1f447", ()),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/items/BeetleArmorItem.java",
     "ca5221821f1edf11479bbe1191abffc40966635ee09c5e495f8f303d834db702", ()),
)

SUBSCRIBER_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/init/ModLoot.java",
     "bd216e9a7617771fe6a6e9a982f1ef2996d6f7de2df79e33bf188c2015889247", ()),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/events/mod/CommonSetup.java",
     "4a6ce90af34bb9dccafa276ee3a5558e93dc9f60cbc0d8402b1295cd19d345c2", ()),
)

LOOT_WITNESSES = (
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/loot/modifiers/GrassDropModifier.java",
     "dec4244def3d66232726049b39fcbabda992970b3363657a0abdd69d64b0751a", ()),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/loot/modifiers/SilkwormEggModifier.java",
     "3b6a0a1293d93c1368c02f3c009491563359033b7aaf784fa50a785e8aced5a7", ()),
    ("mystical", "EpicSquid/MysticalWorld", "8ca03f2a922ab42ee90b63bf918dc92571c11841",
     "src/main/java/mysticmods/mysticalworld/loot/modifiers/AddLootTableModifier.java",
     "dbc7c0bbfc4093a2e254ec5ad94ccb51a30c1a1cf91975731049c7cdc9f6a9d7", ()),
)

CODEC_GROUP = (
    ("loot/modifiers/AddLootTableModifier.java",
     "dbc7c0bbfc4093a2e254ec5ad94ccb51a30c1a1cf91975731049c7cdc9f6a9d7",
     "4b1fc374ed1ae7269f77e58304a10df1cfc4e6f7aff193270a87b6074484e6cc"),
    ("loot/modifiers/GrassDropModifier.java",
     "dec4244def3d66232726049b39fcbabda992970b3363657a0abdd69d64b0751a",
     "cea488bdd78b3a958df4022dac7a4656e4aadbdc3d8942f07b964efcabb317a9"),
    ("loot/modifiers/SilkwormEggModifier.java",
     "3b6a0a1293d93c1368c02f3c009491563359033b7aaf784fa50a785e8aced5a7",
     "2f650ef948cd9a9e9308ac14ce96a269c5ceae8ba0f5d7971d50cb0c885a33eb"),
    ("events/forge/global/LootModifiersHandler.java",
     "edb1fbe405febdefe49e3b9df9a6e3d6f9f87b8e4ba4ee25f2cf5f941b973e5d",
     "30fa9a52a07273204058d3bcf2d4dd618821a66fcf0ea7a865c25bd064e09db3"),
)

ORE_GROUP = (
    ("init/ModBlocks.java",
     "36081b5948d8186d4942038220ae620cdd39ccede19696e0e31366bb8a16a8a0",
     "629a259ff8483e6797bcf43d0378810ba265b63720f9c8763fbcc6bbf2b0183b"),
    ("blocks/BonesBlock.java",
     "c93792deda8d7402b985b305358c480bc6045b772d7042964cf4caa28897b2a6",
     "c93792deda8d7402b985b305358c480bc6045b772d7042964cf4caa28897b2a6"),
    ("blocks/CharredLogBlock.java",
     "1f6fd57c65924886df7405e6e853178a8b62816daebe40e161027182460bc548",
     "1f6fd57c65924886df7405e6e853178a8b62816daebe40e161027182460bc548"),
    ("blocks/OakAppleBlock.java",
     "538cf898a9c7b457a3b53c512235cb774d3c1711484419852f3fb84696d9df5d",
     "538cf898a9c7b457a3b53c512235cb774d3c1711484419852f3fb84696d9df5d"),
    ("blocks/PetrifiedFlowerBlock.java",
     "654ac7e597bc5356c4dae2a02ab10949c84e161fcf6b02b0371a668a18238e26",
     "ab90a0fd2c18f75d49d856b99d1591ca412dc1ba0993e5ad66531cfb0f5e4ead"),
    ("blocks/SoftObsidian.java",
     "f52b2e8b932e7663056a0bcd53d42bc6eb0de9fa2489d380adf402d39724131b",
     "f52b2e8b932e7663056a0bcd53d42bc6eb0de9fa2489d380adf402d39724131b"),
    ("blocks/WetMudBlock.java",
     "9177d78005be3d72a8604c7ae7cb6b1fc32fe9f292479e991d821822954e8e8e",
     "9177d78005be3d72a8604c7ae7cb6b1fc32fe9f292479e991d821822954e8e8e"),
)
ORE_GENERATED = {
    "src/main/java/com/modporter/compat/forge1192/LegacyOreBlock.java":
        "aea0fce66d839eb05c7e59430316e9ad5210619b323ab87dad445460dfd650a1",
}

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
    parser.add_argument("--kind", choices=("chat", "random", "missing", "registry", "event", "datagen", "armor", "subscriber", "loot", "codec", "ore"), default="chat")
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
        if args.kind in ("codec", "ore"):
            incoming, output = root / "in", root / "out"
            java = pathlib.Path("src/main/java/mysticmods/mysticalworld")
            originals = {}
            group, expected_changes, generated = (CODEC_GROUP, 7, {}) if args.kind == "codec" else (ORE_GROUP, 20, ORE_GENERATED)
            for path, original_sha, expected_sha in group:
                relative = java / path
                data = (args.sources / "mystical-source" / relative).read_bytes()
                if hashlib.sha256(data).hexdigest() != original_sha:
                    raise ValueError(f"Wrong group input bytes: {relative}")
                originals[relative] = (data, expected_sha)
                destination = incoming / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(data)
            (incoming / "build.gradle").write_text(
                'dependencies { minecraft "net.minecraftforge:forge:1.18.2-40.1.0" }\n', encoding="utf-8")
            invoke("--src", str(incoming), "--dry-run", count=expected_changes)
            invoke("--src", str(incoming), "--out", str(output), count=expected_changes)
            for relative, (original, expected_sha) in originals.items():
                if (incoming / relative).read_bytes() != original or hashlib.sha256(
                        (output / relative).read_bytes()).hexdigest() != expected_sha:
                    raise ValueError(f"Wrong group output or original modified: {relative}")
            for relative, expected_sha in generated.items():
                if (incoming / relative).exists() or hashlib.sha256((output / relative).read_bytes()).hexdigest() != expected_sha:
                    raise ValueError(f"Wrong compatibility source: {relative}")
            invoke("--src", str(output), "--dry-run", count=0)
            description = "three codecs and keyed registrar" if args.kind == "codec" else "18 ore uses and native compatibility source"
            print(f"EpicSquid/MysticalWorld@8ca03f2a922ab42ee90b63bf918dc92571c11841: {description}, exact output, immutable preview, idempotent")
            return

        random_source = args.kind == "random"
        missing = args.kind == "missing"
        registry = args.kind == "registry"
        event = args.kind == "event"
        datagen = args.kind == "datagen"
        armor = args.kind == "armor"
        subscriber = args.kind == "subscriber"
        loot = args.kind == "loot"
        witnesses = {"chat": WITNESSES, "random": ANIMATION_WITNESSES + PRODUCER_WITNESSES + PLACEMENT_WITNESSES,
                     "missing": MISSING_WITNESSES, "registry": REGISTRY_WITNESSES, "event": EVENT_WITNESSES,
                     "datagen": DATAGEN_WITNESSES, "armor": ARMOR_WITNESSES,
                     "subscriber": SUBSCRIBER_WITNESSES, "loot": LOOT_WITNESSES}[args.kind]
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
            if loot:
                native = b"it.unimi.dsi.fastutil.objects.ObjectArrayList<ItemStack>"
                expected_bytes = before.replace(b"List<ItemStack> doApply(List<ItemStack> generatedLoot, LootContext context) {",
                    native + b" doApply(" + native + b" modporterNativeLoot, LootContext context) {\n"
                    b"    final List<ItemStack> generatedLoot = modporterNativeLoot;")
                expected_bytes = expected_bytes.replace(b"return generatedLoot;", b"return modporterNativeLoot;")
                count, label_text = 1, "native identity and List overloads=1"
            elif subscriber:
                expected_bytes = before.replace(b"import net.minecraftforge.event.RegistryEvent;", b"")
                expected_bytes = expected_bytes.replace(b"RegistryEvent.Register<RecipeSerializer<?>> event) {",
                    b"net.minecraftforge.registries.RegisterEvent event) {\n"
                    b"    if (event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.RECIPE_SERIALIZERS) return;")
                count, label_text = 1, "typed registry dispatch filter=1"
            elif armor:
                support_path, support_sha = ARMOR_PARENT
                support = (args.sources / f"{label}-source" / support_path).read_bytes()
                if hashlib.sha256(support).hexdigest() != support_sha:
                    raise ValueError("Wrong authored armor superclass")
                support_dest = incoming / support_path
                support_dest.parent.mkdir(parents=True, exist_ok=True)
                support_dest.write_bytes(support)
                expected_bytes = before.replace(b"net.minecraftforge.client.IItemRenderProperties",
                                                b"net.minecraftforge.client.extensions.common.IClientItemExtensions")
                expected_bytes = expected_bytes.replace(b"IItemRenderProperties", b"IClientItemExtensions")
                expected_bytes = expected_bytes.replace(b"getArmorModel(", b"getHumanoidArmorModel(")
                expected_bytes = expected_bytes.replace(b"return ArmorModel.getModel(itemStack);",
                    b"final HumanoidModel<?> modporterArmorResult = ArmorModel.getModel(itemStack);\n"
                    b"        return modporterArmorResult == null ? _default : modporterArmorResult;")
                count, label_text = 1, "preserved nullable armor hook=1"
            elif event or datagen:
                expected_bytes = before
                count = 0
                for old, new, expected_count in rules:
                    if before.count(old) != expected_count:
                        raise ValueError("Authored event witness changed")
                    expected_bytes = expected_bytes.replace(old, new)
                    if not old.startswith(b"import "):
                        count += expected_count
                label_text = f"typed native {'datagen' if datagen else 'event'} edits={count}"
            elif missing:
                next_event = b"net.minecraftforge.registries.MissingMappingsEvent"
                expected_bytes = before.replace(b"import net.minecraftforge.event.RegistryEvent;", b"")
                expected_bytes = expected_bytes.replace(b"RegistryEvent.MissingMappings.Mapping", next_event + b".Mapping")
                for old_type, key in rules:
                    expected_bytes = expected_bytes.replace(b"RegistryEvent.MissingMappings<" + old_type + b">", next_event, 1)
                    expected_bytes = expected_bytes.replace(b"event.getAllMappings()", b"event.getAllMappings(ForgeRegistries.Keys." + key + b")", 1)
                expected_bytes = expected_bytes.replace(b"mapping.key", b"mapping.getKey()")
                expected_bytes = expected_bytes.replace(b"ForgeRegistries.ENTITIES", b"ForgeRegistries.ENTITY_TYPES")
                count, label_text = len(rules) + 1, f"keyed missing-mappings subscribers={len(rules)}; registry handle=1"
            elif registry:
                expected_bytes = before
                for old in rules:
                    if before.count(old) != 1:
                        raise ValueError("Authored registry handle must be unique")
                    expected_bytes = expected_bytes.replace(old, old.replace(b"ENTITIES", b"ENTITY_TYPES", 1))
                count, label_text = len(rules), f"typed registry handles={len(rules)}"
            elif random_source:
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
