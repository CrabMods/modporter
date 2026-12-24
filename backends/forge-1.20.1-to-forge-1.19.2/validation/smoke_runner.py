"""Component smoke runner for the forge-1.20.1-to-forge-1.19.2 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "forge-1.20.1-to-forge-1.19.2"
DEFAULT_JDK17 = Path(
    os.getenv("MODPORTER_JAVA_17_HOME")
    or os.getenv("JAVA_HOME_17_X64")
    or r"C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java(explicit_home: Path | None, *env_keys: str) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    if DEFAULT_JDK17.is_dir():
        candidates.append(DEFAULT_JDK17)
    for home in candidates:
        bin_java = home.resolve() / "bin" / exe
        if bin_java.is_file():
            return str(bin_java)
    found = shutil.which(exe)
    if found:
        return found
    raise FileNotFoundError(f"Could not locate {exe}")


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smoke1201"
    res_meta = src_dir / "src" / "main" / "resources" / "META-INF"
    loot_dir = src_dir / "src" / "main" / "resources" / "data" / "smoke1201" / "loot_tables" / "blocks"
    fn_dir = src_dir / "src" / "main" / "resources" / "data" / "smoke1201" / "functions"
    recipe_dir = src_dir / "src" / "main" / "resources" / "data" / "smoke1201" / "recipes"
    for d in (pkg_dir, res_meta, loot_dir, fn_dir, recipe_dir):
        d.mkdir(parents=True, exist_ok=True)

    wrapper_dir = src_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src_script = repo_root / fname
        if src_script.is_file():
            shutil.copy2(src_script, src_dir / fname)
    shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n"
        "distributionSha256Sum=a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612\n",
        encoding="utf-8",
    )

    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        gradlePluginPortal()\n"
        "        maven {\n"
        "            name = 'MinecraftForge'\n"
        "            url = 'https://maven.minecraftforge.net/'\n"
        "        }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smoke1201'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.20.1\n"
        "forge_version=47.4.0\n"
        "mapping_channel=official\n"
        "mapping_version=1.20.1\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}

version = '1.0.0'
group = 'com.example.smoke1201'
archivesBaseName = 'smoke1201'

java.toolchain.languageVersion = JavaLanguageVersion.of(17)

minecraft {
    mappings channel: 'official', version: '1.20.1'
}

dependencies {
    minecraft 'net.minecraftforge:forge:1.20.1-47.4.0'
}
""",
        encoding="utf-8",
    )
    (res_meta / "mods.toml").write_text(
        """modLoader="javafml"
loaderVersion="[47,)"
license="MIT"

[[mods]]
modId="smoke1201"
version="1.0.0"
displayName="Smoke 1201"

[[dependencies.smoke1201]]
    modId="forge"
    mandatory=true
    versionRange="[47,)"
    ordering="NONE"
    side="BOTH"

[[dependencies.smoke1201]]
    modId="minecraft"
    mandatory=true
    versionRange="[1.20.1,1.21)"
    ordering="NONE"
    side="BOTH"
""",
        encoding="utf-8",
    )
    (src_dir / "src" / "main" / "resources" / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 1201", "pack_format": 15, "forge:server_data_pack_format": 15}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (loot_dir / "smoke_block.json").write_text(
        json.dumps({
            "type": "minecraft:block",
            "pools": [{
                "rolls": 1,
                "entries": [{
                    "type": "minecraft:item",
                    "name": "minecraft:stone",
                    "conditions": [{
                        "condition": "minecraft:any_of",
                        "terms": [
                            {"condition": "minecraft:survives_explosion"},
                            {"condition": "minecraft:inverted", "term": {"condition": "minecraft:survives_explosion"}}
                        ]
                    }]
                }]
            }]
        }, indent=2) + "\n",
        encoding="utf-8",
    )
    (fn_dir / "weather_test.mcfunction").write_text("weather clear 120s\n", encoding="utf-8")
    (recipe_dir / "upgrade.json").write_text(
        json.dumps({
            "type": "minecraft:smithing_transform",
            "template": [],
            "base": {"item": "minecraft:stone"},
            "addition": {"item": "minecraft:iron_ingot"},
            "result": {"item": "minecraft:iron_block"}
        }, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeMod.java").write_text(
        """package com.example.smoke1201;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.ExplosionCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.joml.Vector3f;

@Mod("smoke1201")
public class SmokeMod {
    public static final DeferredRegister<SoundEvent> SOUNDS =
        DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, "smoke1201");
    public static final RegistryObject<SoundEvent> PING = SOUNDS.register(
        "ping",
        () -> SoundEvent.createVariableRangeEvent(new ResourceLocation("smoke1201", "ping"))
    );

    public SmokeMod() {
        MinecraftForge.EVENT_BUS.addListener(this::onJoin);
    }

    public static LootItemCondition.Builder orCond() {
        return AnyOfCondition.anyOf(ExplosionCondition.survivesExplosion());
    }

    public static void report(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    private void onJoin(EntityJoinLevelEvent event) {
        Entity entity = event.getEntity();
        if (!entity.level().isClientSide() && entity.onGround()) {
            BlockPos pos = BlockPos.containing(entity.getX(), entity.getY(), entity.getZ());
            MapColor color = MapColor.STONE;
            Vector3f v = new Vector3f(pos.getX(), pos.getY(), pos.getZ());
            if (color != null && v.x() == pos.getX()) {
                return;
            }
        }
    }
}
""",
        encoding="utf-8",
    )

    # Permanent target-name shadowing & unrelated nested class regression checks
    checks_dir = src_dir / "src" / "main" / "java" / "checks"
    samepkg_dir = checks_dir / "samepkg"
    imp_dir = checks_dir / "imp"
    for d in (checks_dir, samepkg_dir, imp_dir):
        d.mkdir(parents=True, exist_ok=True)
    (checks_dir / "OldTargetName.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class OldTargetName {\n"
        "    static class MaterialColor {}\n"
        "    public Object check() { return MapColor.GRASS; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "NestedGrassShadow.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class NestedGrassShadow {\n"
        "    static class MaterialColor { public static final Object GRASS = \"user-shadow\"; }\n"
        "    public Object check() { return MapColor.GRASS; }\n"
        "    public Object user() { return MaterialColor.GRASS; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "CustomBlockPosContaining.java").write_text(
        "package checks;\n"
        "import net.minecraft.core.BlockPos;\n"
        "public class CustomBlockPosContaining {\n"
        "    static class BlockPos {\n"
        "        public static String containing(double x, double y, double z) { return \"user-pos\"; }\n"
        "    }\n"
        "    public String check() { return BlockPos.containing(1.0, 2.0, 3.0); }\n"
        "}\n",
        encoding="utf-8",
    )
    (samepkg_dir / "MaterialColor.java").write_text(
        "package checks.samepkg;\n"
        "public class MaterialColor { public static Object USER_TAG = \"user\"; }\n",
        encoding="utf-8",
    )
    (samepkg_dir / "SamePkgShadow.java").write_text(
        "package checks.samepkg;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class SamePkgShadow {\n"
        "    public Object check() { return MapColor.GRASS; }\n"
        "    public Object user() { return MaterialColor.USER_TAG; }\n"
        "}\n",
        encoding="utf-8",
    )
    (imp_dir / "ImportShadow.java").write_text(
        "package checks.imp;\n"
        "import checks.samepkg.MaterialColor;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class ImportShadow {\n"
        "    public Object check() { return MapColor.GRASS; }\n"
        "    public Object user() { return MaterialColor.USER_TAG; }\n"
        "}\n",
        encoding="utf-8",
    )
    (imp_dir / "WildcardShadow.java").write_text(
        "package checks.imp;\n"
        "import checks.samepkg.*;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class WildcardShadow {\n"
        "    public Object check() { return MapColor.GRASS; }\n"
        "    public Object user() { return MaterialColor.USER_TAG; }\n"
        "}\n",
        encoding="utf-8",
    )
    # Permanent lexical source-name shadowing regression checks
    (checks_dir / "ShadowedColor.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class ShadowedColor {\n"
        "    static class MapColor { int foo; }\n"
        "    public MapColor test(){ return new MapColor(); }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "MixedNestedMapColor.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class MixedNestedMapColor {\n"
        "    static class Inner {\n"
        "        static class MapColor { int foo; }\n"
        "        public MapColor user() { return new MapColor(); }\n"
        "    }\n"
        "    public MapColor game() { return MapColor.GRASS; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "TypeParamMapColor.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class TypeParamMapColor {\n"
        "    public <MapColor> MapColor identity(MapColor value) { return value; }\n"
        "    public MapColor game() { return MapColor.GRASS; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "ClassTypeParamOnly.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class ClassTypeParamOnly<MapColor> {\n"
        "    private MapColor value;\n"
        "    public MapColor get() { return value; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "FqnWithShadowedMapColor.java").write_text(
        "package checks;\n"
        "import net.minecraft.world.level.material.MapColor;\n"
        "public class FqnWithShadowedMapColor {\n"
        "    static class MapColor { int foo; }\n"
        "    public MapColor user() { return new MapColor(); }\n"
        "    public Object game() { return net.minecraft.world.level.material.MapColor.GRASS; }\n"
        "}\n",
        encoding="utf-8",
    )
    (checks_dir / "HeaderVsBodyRenderable.java").write_text(
        "package checks;\n"
        "import net.minecraft.client.gui.GuiGraphics;\n"
        "import net.minecraft.client.gui.components.Renderable;\n"
        "public class HeaderVsBodyRenderable implements Renderable {\n"
        "    static class Renderable { int tag; }\n"
        "    public Renderable user() { return new Renderable(); }\n"
        "    @Override\n"
        "    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {}\n"
        "}\n",
        encoding="utf-8",
    )


def _sdk_classpath(sdk_lock: Path, side: str) -> str:
    data = json.loads(sdk_lock.read_text(encoding="utf-8"))
    base = sdk_lock.parent
    primary = base / data[side]["path"]
    extras = [base / entry["path"] for entry in data.get(f"{side}Classpath", [])]
    return os.pathsep.join(str(p.resolve()) for p in [primary, *extras] if p.is_file())


def _run_javac(jdk17_bin: Path, project_dir: Path, classpath: str, out_dir: Path, argfile: Path) -> None:
    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    java_files = sorted(str(p.resolve()) for p in (project_dir / "src" / "main" / "java").rglob("*.java"))
    lines = ["-encoding", "UTF-8", "-cp", classpath, "-d", str(out_dir.resolve()), *java_files]
    quoted = [f'"{line.replace(chr(92), "/")}"' for line in lines]
    argfile.write_text("\n".join(quoted) + "\n", encoding="utf-8")
    javac_exe = jdk17_bin / ("javac.exe" if os.name == "nt" else "javac")
    subprocess.run([str(javac_exe), f"@{argfile}"], check=True)


def _verify_bytecode_symbols(jdk17_bin: Path, classes_dir: Path, side: str) -> None:
    javap_exe = jdk17_bin / ("javap.exe" if os.name == "nt" else "javap")
    if side == "source":
        expectations = {
            "checks/OldTargetName.class": ["net/minecraft/world/level/material/MapColor.GRASS"],
            "checks/NestedGrassShadow.class": [
                "net/minecraft/world/level/material/MapColor.GRASS",
                "checks/NestedGrassShadow$MaterialColor.GRASS",
            ],
            "checks/samepkg/SamePkgShadow.class": [
                "net/minecraft/world/level/material/MapColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/imp/ImportShadow.class": [
                "net/minecraft/world/level/material/MapColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/imp/WildcardShadow.class": [
                "net/minecraft/world/level/material/MapColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/CustomBlockPosContaining.class": [
                "checks/CustomBlockPosContaining$BlockPos.containing:(DDD)Ljava/lang/String;",
            ],
            "checks/ShadowedColor.class": [
                "public checks.ShadowedColor$MapColor test();",
                "new           #7",
                "checks/ShadowedColor$MapColor",
            ],
            "checks/MixedNestedMapColor.class": [
                "public net.minecraft.world.level.material.MapColor game();",
                "net/minecraft/world/level/material/MapColor.GRASS",
            ],
            "checks/MixedNestedMapColor$Inner.class": [
                "public checks.MixedNestedMapColor$Inner$MapColor user();",
                "checks/MixedNestedMapColor$Inner$MapColor",
            ],
            "checks/TypeParamMapColor.class": [
                "public <MapColor> MapColor identity(MapColor);",
                "public net.minecraft.world.level.material.MapColor game();",
                "net/minecraft/world/level/material/MapColor.GRASS",
            ],
            "checks/ClassTypeParamOnly.class": [
                "public class checks.ClassTypeParamOnly<MapColor>",
                "private MapColor value;",
            ],
            "checks/FqnWithShadowedMapColor.class": [
                "public checks.FqnWithShadowedMapColor$MapColor user();",
                "net/minecraft/world/level/material/MapColor.GRASS",
            ],
            "checks/HeaderVsBodyRenderable.class": [
                "implements net.minecraft.client.gui.components.Renderable",
                "public checks.HeaderVsBodyRenderable$Renderable user();",
                "public void render(net.minecraft.client.gui.GuiGraphics, int, int, float);",
            ],
        }
        forbidden_by_class = {
            "checks/ShadowedColor.class": ["net/minecraft/world/level/material/MapColor", "net.minecraft.world.level.material.MapColor"],
            "checks/ClassTypeParamOnly.class": ["net/minecraft/world/level/material/MapColor", "net.minecraft.world.level.material.MapColor"],
        }
    elif side == "target":
        expectations = {
            "checks/OldTargetName.class": ["net/minecraft/world/level/material/MaterialColor.GRASS"],
            "checks/NestedGrassShadow.class": [
                "net/minecraft/world/level/material/MaterialColor.GRASS",
                "checks/NestedGrassShadow$MaterialColor.GRASS",
            ],
            "checks/samepkg/SamePkgShadow.class": [
                "net/minecraft/world/level/material/MaterialColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/imp/ImportShadow.class": [
                "net/minecraft/world/level/material/MaterialColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/imp/WildcardShadow.class": [
                "net/minecraft/world/level/material/MaterialColor.GRASS",
                "checks/samepkg/MaterialColor.USER_TAG",
            ],
            "checks/CustomBlockPosContaining.class": [
                "checks/CustomBlockPosContaining$BlockPos.containing:(DDD)Ljava/lang/String;",
            ],
            "checks/ShadowedColor.class": [
                "public checks.ShadowedColor$MapColor test();",
                "checks/ShadowedColor$MapColor",
            ],
            "checks/MixedNestedMapColor.class": [
                "public net.minecraft.world.level.material.MaterialColor game();",
                "net/minecraft/world/level/material/MaterialColor.GRASS",
            ],
            "checks/MixedNestedMapColor$Inner.class": [
                "public checks.MixedNestedMapColor$Inner$MapColor user();",
                "checks/MixedNestedMapColor$Inner$MapColor",
            ],
            "checks/TypeParamMapColor.class": [
                "public <MapColor> MapColor identity(MapColor);",
                "public net.minecraft.world.level.material.MaterialColor game();",
                "net/minecraft/world/level/material/MaterialColor.GRASS",
            ],
            "checks/ClassTypeParamOnly.class": [
                "public class checks.ClassTypeParamOnly<MapColor>",
                "private MapColor value;",
            ],
            "checks/FqnWithShadowedMapColor.class": [
                "public checks.FqnWithShadowedMapColor$MapColor user();",
                "net/minecraft/world/level/material/MaterialColor.GRASS",
            ],
            "checks/HeaderVsBodyRenderable.class": [
                "implements net.minecraft.client.gui.components.Widget",
                "public checks.HeaderVsBodyRenderable$Renderable user();",
                "public void render(com.mojang.blaze3d.vertex.PoseStack, int, int, float);",
            ],
        }
        forbidden_by_class = {
            rel: [
                "net/minecraft/world/level/material/MapColor",
                "net.minecraft.world.level.material.MapColor",
                "net/minecraft/client/gui/components/Renderable",
                "net.minecraft.client.gui.components.Renderable",
            ]
            for rel in expectations
        }
    else:
        raise ValueError(f"Unknown bytecode check side: {side!r}")

    for rel_cls, needles in expectations.items():
        cls_path = classes_dir / rel_cls
        if not cls_path.is_file():
            raise RuntimeError(f"Missing compiled class for {side} bytecode check: {cls_path}")
        proc = subprocess.run([str(javap_exe), "-p", "-c", str(cls_path)], capture_output=True, text=True, check=True)
        for needle in needles:
            if needle == "new           #7":
                if "new           #" not in proc.stdout:
                    raise RuntimeError(f"Bytecode check ({side}) failed for {rel_cls}: missing 'new' instruction\n{proc.stdout}")
                continue
            if needle not in proc.stdout:
                raise RuntimeError(f"Bytecode check ({side}) failed for {rel_cls}: missing '{needle}'\n{proc.stdout}")
        for bad in forbidden_by_class.get(rel_cls, []):
            if bad in proc.stdout:
                raise RuntimeError(f"Bytecode check ({side}) failed for {rel_cls}: forbidden leftover '{bad}'\n{proc.stdout}")


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs_dir = project_dir / "build" / "libs"
    if not libs_dir.is_dir():
        return []
    return [
        p
        for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar"))
        and p.is_file()
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)
    repo_root = Path(__file__).resolve().parents[3]

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FORGE1192_BACKPORT_SDK_LOCK"])
        if os.environ.get("MODPORTER_FORGE1192_BACKPORT_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        sys.path.insert(0, str(repo_root / "scripts"))
        from prepare_forge1192_backport_sdk import prepare_sdks
        java = _resolve_java(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME")
        work_root = args.work.resolve()
        gradle_home = args.gradle_home or work_root / "gradle-home"
        spec = prepare_sdks(work_root, work_root / "dep-cache", Path(java).parent.parent,
                            gradle_home_override=gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
        os.environ["GRADLE_USER_HOME"] = str(gradle_home)
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    input_dir = work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    _write_smoke_fixture(input_dir, repo_root)

    cli_java = _resolve_java(
        None,
        "MODPORTER_JAVA_21_HOME",
        "MODPORTER_GATE_JAVA_21_HOME",
        "JAVA_HOME",
        "MODPORTER_JAVA_17_HOME",
    )
    jdk17_java = Path(_resolve_java(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME"))
    jdk17_home = jdk17_java.parent.parent
    jdk17_bin = jdk17_home / "bin"

    # Dual-side javac + javap bytecode check: source must compile against 1.20.1 SDK before port
    _run_javac(
        jdk17_bin, input_dir, _sdk_classpath(sdk_lock, "source"),
        work / "javac-source", work / "javac-source.args",
    )
    _verify_bytecode_symbols(jdk17_bin, work / "javac-source", side="source")

    port_cmd = [
        cli_java, "-jar", str(jar_path), "port",
        "--src", str(input_dir),
        "--out", str(ported_dir),
        "--from", "forge@1.20.1",
        "--to", "forge@1.19.2",
        "--experimental", "--offline",
        "--sdk-lock", str(sdk_lock),
        "--report", str(report_path),
    ]
    subprocess.run(port_cmd, check=True)
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    # Dual-side javac + javap bytecode check: target must compile against 1.19.2 SDK and bind exact owners
    _run_javac(
        jdk17_bin, ported_dir, _sdk_classpath(sdk_lock, "target"),
        work / "javac-target", work / "javac-target.args",
    )
    _verify_bytecode_symbols(jdk17_bin, work / "javac-target", side="target")

    rule_scope_script = repo_root / "scripts" / "verify_forge1192_backport_rule_scope.py"
    if rule_scope_script.is_file():
        subprocess.run([
            sys.executable, "-B", str(rule_scope_script),
            "--repo", str(repo_root),
            "--jar", str(jar_path),
            "--upstream", str(input_dir),
            "--converted", str(ported_dir),
        ], check=True)

    gradle_env = os.environ.copy()
    gradle_env["JAVA_HOME"] = str(jdk17_home)
    gradle_env["PATH"] = f"{jdk17_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
    gradle_env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"

    build_cmd = [
        str(jdk17_java), "-cp", str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
        "org.gradle.wrapper.GradleWrapperMain",
        "build", "--no-daemon", "--max-workers=3", "--console=plain",
    ]
    if args.gradle_home is not None:
        gradle_env["GRADLE_USER_HOME"] = str(args.gradle_home.resolve(strict=True))
    subprocess.run(build_cmd, cwd=str(ported_dir), env=gradle_env, check=True)

    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR produced in {ported_dir / 'build' / 'libs'}")
    for built in built_jars:
        if not zipfile.is_zipfile(built):
            raise RuntimeError(f"Built artifact is not a valid ZIP archive: {built}")

    result_payload = {
        "passed": True,
        "dualJavacVerified": True,
        "dualBytecodeVerified": True,
        "sourceBytecodeChecksPassed": True,
        "targetBytecodeChecksPassed": True,
        "bytecodeChecksPassed": True,
        "sdkLock": _sha256(sdk_lock),
        "producer": producer_sha,
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
