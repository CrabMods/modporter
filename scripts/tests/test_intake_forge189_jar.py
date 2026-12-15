import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import intake_forge189_jar as intake  # noqa: E402

JAVA_EXE = intake.DEFAULT_JAVA
JAVAC_EXE = JAVA_EXE.with_name("javac.exe" if os.name == "nt" else "javac")
ROOT = SCRIPTS_DIR.parent
SDK = Path(os.environ.get("MODPORTER_FORGE1122_SDK", ROOT / ".modporter/sdk"))
GRADLE_HOME = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
MCP_ZIP = SDK / "ws-189-run" / "maven" / "de" / "oceanlabs" / "mcp" / "mcp_stable" / "22-1.8.9" / "mcp_stable-22-1.8.9.zip"
VINEFLOWER_JAR = SDK / "tools" / "vineflower-1.10.1.jar"
GRADLE_8_LIB = GRADLE_HOME / "wrapper" / "dists" / "gradle-8.14.4-bin" / "92wwslzcyst3phie3o264zltu" / "gradle-8.14.4" / "lib"
ASM_JARS = [
    GRADLE_8_LIB / "asm-9.8.jar",
    GRADLE_8_LIB / "asm-commons-9.8.jar",
    GRADLE_8_LIB / "asm-tree-9.8.jar",
]
MODPORTER_JAR = Path(os.environ.get("MODPORTER_TEST_JAR", ROOT / "build/libs/modporter-test-all.jar"))


class IntakeForge189JarTest(unittest.TestCase):
    def test_parse_manifest_and_mcmod_info(self):
        raw_manifest = (
            b"Manifest-Version: 1.0\r\n"
            b"FMLCorePlugin: com.example.sample\r\n"
            b" .CorePluginEntry\r\n"
            b"FMLAT: sample_at.cfg\r\n"
            b"\r\n"
            b"Name: com/example/IgnoredSection.class\r\n"
        )
        attrs = intake.parse_manifest(raw_manifest)
        self.assertEqual(attrs["FMLCorePlugin"], "com.example.sample.CorePluginEntry")
        self.assertEqual(attrs["FMLAT"], "sample_at.cfg")
        self.assertNotIn("Name", attrs)

        strict_info = b'[{"modid": "samplemod", "version": "1.2.3",}]'
        self.assertEqual(intake.parse_mcmod_info(strict_info), ("samplemod", "1.2.3"))

        relaxed_info = b'{\n  "modList": [{\n    "modid": "nestedmod",\n    "version": "2.0.1"\n  }]\n}'
        self.assertEqual(intake.parse_mcmod_info(relaxed_info), ("nestedmod", "2.0.1"))

    def test_end_to_end_remap_and_decompile(self):
        for req in [JAVA_EXE, JAVAC_EXE, MCP_ZIP, VINEFLOWER_JAR, *ASM_JARS]:
            if not req.is_file():
                self.skipTest(f"External toolchain file unavailable: {req}")

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            stub_src = root / "stub" / "src"
            stub_cls = root / "stub" / "cls"
            stub_src.mkdir(parents=True)
            stub_cls.mkdir(parents=True)

            # Synthetic Minecraft + mod classes using genuine 1.8.9 SRG IDs:
            # func_71410_x -> getMinecraft, field_71439_g -> thePlayer
            (stub_src / "StubMc.java").write_text(
                "package net.minecraft.client;\n"
                "public class StubMc {\n"
                "    public Object field_71439_g;\n"
                "    public static StubMc func_71410_x() { return new StubMc(); }\n"
                "}\n",
                encoding="utf-8",
            )
            (stub_src / "SampleCaller.java").write_text(
                "package com.example.sample;\n"
                "import net.minecraft.client.StubMc;\n"
                "public class SampleCaller {\n"
                "    public Object readPlayer() {\n"
                "        return StubMc.func_71410_x().field_71439_g;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            env = intake.clean_java_env()
            subprocess.run(
                [
                    str(JAVAC_EXE),
                    "--release",
                    "8",
                    "-g",
                    "-d",
                    str(stub_cls),
                    str(stub_src / "StubMc.java"),
                    str(stub_src / "SampleCaller.java"),
                ],
                check=True,
                env=env,
            )

            sample_jar = root / "sample-1.8.9.jar"
            at_bytes = b"public net.minecraft.client.Minecraft field_71439_g\n"
            mcmod_bytes = b'[{"modid": "samplemod", "version": "0.9.5"}]'
            manifest_bytes = (
                b"Manifest-Version: 1.0\r\n"
                b"FMLAT: sample_at.cfg\r\n"
                b"FMLCorePlugin: com.example.SampleCore\r\n\r\n"
            )
            with ZipFile(sample_jar, "w") as zf:
                zf.write(stub_cls / "net" / "minecraft" / "client" / "StubMc.class", "net/minecraft/client/StubMc.class")
                zf.write(stub_cls / "com" / "example" / "sample" / "SampleCaller.class", "com/example/sample/SampleCaller.class")
                zf.writestr("META-INF/MANIFEST.MF", manifest_bytes)
                zf.writestr("META-INF/SAMPLE.SF", b"Signature-Version: 1.0\r\n")
                zf.writestr("META-INF/sample_at.cfg", at_bytes)
                zf.writestr("mcmod.info", mcmod_bytes)

            out_dir = root / "out_project"
            receipt = intake.intake_jar(
                jar_path=sample_jar,
                out_dir=out_dir,
                mcp_zip=MCP_ZIP,
                vineflower=VINEFLOWER_JAR,
                asm_jars=ASM_JARS,
                javaparser_jars=[MODPORTER_JAR] if MODPORTER_JAR.is_file() else [],
                external_libs=[],
                java_exe=JAVA_EXE,
            )

            caller_java = (out_dir / "src" / "main" / "java" / "com" / "example" / "sample" / "SampleCaller.java").read_text(encoding="utf-8")
            self.assertIn("getMinecraft", caller_java)
            self.assertIn("thePlayer", caller_java)
            self.assertNotIn("func_71410_x", caller_java)
            self.assertNotIn("field_71439_g", caller_java)

            self.assertEqual((out_dir / "src" / "main" / "resources" / "META-INF" / "sample_at.cfg").read_bytes(), at_bytes)
            self.assertEqual((out_dir / "src" / "main" / "resources" / "mcmod.info").read_bytes(), mcmod_bytes)
            self.assertFalse((out_dir / "src" / "main" / "resources" / "META-INF" / "SAMPLE.SF").exists())
            self.assertFalse((out_dir / "src" / "main" / "resources" / "META-INF" / "MANIFEST.MF").exists())

            build_gradle = (out_dir / "build.gradle").read_text(encoding="utf-8")
            self.assertIn("'FMLAT': 'sample_at.cfg'", build_gradle)
            self.assertIn("'FMLCorePlugin': 'com.example.SampleCore'", build_gradle)

            saved_receipt = json.loads((out_dir / "intake.json").read_text(encoding="utf-8"))
            self.assertEqual(saved_receipt["modid"], "samplemod")
            self.assertEqual(saved_receipt["version"], "0.9.5")
            self.assertEqual(saved_receipt["decompiledJavaCount"], 2)
            self.assertEqual(saved_receipt["resourceCount"], 2)
            self.assertEqual(len(saved_receipt["inputJar"]["sha256"]), 64)
            self.assertEqual(receipt["remappedJarSha256"], saved_receipt["remappedJarSha256"])

    def test_normalize_decompiled_java_and_compile(self):
        for req in [JAVA_EXE, JAVAC_EXE, MODPORTER_JAR]:
            if not req.is_file():
                self.skipTest(f"External toolchain file unavailable: {req}")

        normalize_src = SCRIPTS_DIR / "NormalizeDecompiledJava.java"
        self.assertTrue(normalize_src.is_file())

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src_dir = root / "src"
            pkg_dir = src_dir / "com" / "example"
            classes_dir = root / "classes"
            out_cls = root / "out_cls"
            pkg_dir.mkdir(parents=True)
            classes_dir.mkdir(parents=True)
            out_cls.mkdir(parents=True)

            sample_java = pkg_dir / "SampleNorm.java"
            sample_java.write_text(
                "package com.example;\n"
                "import java.util.ArrayList;\n"
                "import java.util.List;\n"
                "public class SampleNorm {\n"
                "    static class Base {}\n"
                "    static class Sub extends Base {}\n"
                "    static Sub makeSub() { return new Sub(); }\n"
                "    public int testSwitch(char kind) {\n"
                "        switch (kind) {\n"
                "            case 'a':\n"
                "                int weight = 1;\n"
                "                return weight;\n"
                "            case 'b':\n"
                "                int weight = 2;\n"
                "                return weight;\n"
                "        }\n"
                "        return 0;\n"
                "    }\n"
                "    public int countStrings() {\n"
                "        List raw = new ArrayList();\n"
                "        raw.add(\"hi\");\n"
                "        int total = 0;\n"
                "        for (String s : raw) {\n"
                "            total += s.length();\n"
                "        }\n"
                "        java.util.Map rawMap = new java.util.LinkedHashMap();\n"
                "        rawMap.put(\"a\", 3);\n"
                "        for (int v : rawMap.values()) {\n"
                "            total += v;\n"
                "        }\n"
                "        return total;\n"
                "    }\n"
                "    public Sub narrowLocal() {\n"
                "        Sub target = null;\n"
                "        Base holder = makeSub();\n"
                "        if (holder != null) {\n"
                "            target = holder;\n"
                "        }\n"
                "        return target;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            empty_enum_java = pkg_dir / "SampleEmptyEnum.java"
            empty_enum_java.write_text(
                "package com.example;\n"
                "public enum SampleEmptyEnum {\n"
                "    @Deprecated\n"
                "    public static int helper() {\n"
                "        return NestedUtil.X;\n"
                "    }\n"
                "    static enum NestedUtil {\n"
                "        private static final int X = 7;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            env = intake.clean_java_env()
            subprocess.run(
                [str(JAVAC_EXE), "-cp", str(MODPORTER_JAR), "-d", str(classes_dir), str(normalize_src)],
                check=True,
                env=env,
            )
            proc = subprocess.run(
                [
                    str(JAVA_EXE),
                    "-cp",
                    f"{classes_dir}{os.pathsep}{MODPORTER_JAR}",
                    "NormalizeDecompiledJava",
                    str(src_dir),
                ],
                check=True,
                capture_output=True,
                text=True,
                env=env,
            )
            self.assertIn("normalized_files=2", proc.stdout)
            self.assertIn("switch_blocks=2", proc.stdout)
            self.assertIn("raw_foreach=2", proc.stdout)
            self.assertIn("narrowed_locals=1", proc.stdout)
            self.assertIn("empty_enums=2", proc.stdout)

            # Verify new Stage 7C decompiler normalizations on tricky raw/generic/inner-ctor cases
            tc_src = root / "tc_norm_src"
            tc_ext = root / "tc_norm_ext"
            tc_ext_cls = root / "tc_norm_ext_cls"
            tc_out_cls = root / "tc_norm_out_cls"
            for d in (
                tc_src / "com" / "example",
                tc_ext / "com" / "ext",
                tc_ext_cls,
                tc_out_cls,
            ):
                d.mkdir(parents=True, exist_ok=True)
            ext_outer = tc_ext / "com" / "ext" / "OuterHolder.java"
            ext_outer.write_text(
                "package com.ext;\n"
                "public class OuterHolder {\n"
                "    public class Entry {\n"
                "        public final int value;\n"
                "        public Entry(int value) { this.value = value; }\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            subprocess.run(
                [str(JAVAC_EXE), "--release", "8", "-d", str(tc_ext_cls), str(ext_outer)],
                check=True,
                env=env,
            )
            ext_jar = root / "tc-ext-holder.jar"
            with ZipFile(ext_jar, "w") as zf:
                zf.write(tc_ext_cls / "com" / "ext" / "OuterHolder.class", "com/ext/OuterHolder.class")
                zf.write(tc_ext_cls / "com" / "ext" / "OuterHolder$Entry.class", "com/ext/OuterHolder$Entry.class")

            norm_sample = tc_src / "com" / "example" / "Stage7CNormSample.java"
            norm_sample.write_text(
                "package com.example;\n"
                "import com.ext.OuterHolder;\n"
                "import com.ext.OuterHolder.Entry;\n"
                "import java.util.ArrayList;\n"
                "import java.util.List;\n"
                "public class Stage7CNormSample extends OuterHolder {\n"
                "    public enum Axis { X, Y, Z }\n"
                "    public static class Box<T> {}\n"
                "    public static <T> T copyBox(Box<T> box, T src, int len) { return src; }\n"
                "    public static Box<?> getWildBox() { return new Box<Object>(); }\n"
                "    public <T> int arrayLen(T arr) { return arr.length; }\n"
                "    public float useRawList(List raw) {\n"
                "        int[] table = new int[]{10, 20};\n"
                "        int k = 10;\n"
                "        float f = 0.0F;\n"
                "        if (raw.get(0) != k) {\n"
                "            f += raw.get(1);\n"
                "        }\n"
                "        return f + table[raw.get(0)];\n"
                "    }\n"
                "    public Axis narrowComparable(Comparable c) {\n"
                "        Axis ax = Axis.Y;\n"
                "        ax = c;\n"
                "        return ax;\n"
                "    }\n"
                "    public Object callWildcard(List raw) {\n"
                "        return copyBox(getWildBox(), raw.get(0), 2);\n"
                "    }\n"
                "    public Entry makeEntry() {\n"
                "        return new Entry(this, 42);\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            tc_proc = subprocess.run(
                [
                    str(JAVA_EXE),
                    "-cp",
                    f"{classes_dir}{os.pathsep}{MODPORTER_JAR}",
                    "NormalizeDecompiledJava",
                    str(tc_src),
                    str(ext_jar),
                ],
                check=True,
                capture_output=True,
                text=True,
                env=env,
            )
            self.assertIn("generic_lengths=1", tc_proc.stdout)
            self.assertIn("raw_primitive_casts=3", tc_proc.stdout)
            self.assertIn("narrowed_assigns=1", tc_proc.stdout)
            self.assertIn("wildcard_args=1", tc_proc.stdout)
            self.assertIn("inner_ctor_scopes=1", tc_proc.stdout)
            subprocess.run(
                [
                    str(JAVAC_EXE),
                    "--release",
                    "8",
                    "-cp",
                    str(ext_jar),
                    "-d",
                    str(tc_out_cls),
                    str(norm_sample),
                ],
                check=True,
                env=env,
            )

            # Verify the normalized source now compiles cleanly under javac!
            subprocess.run(
                [str(JAVAC_EXE), "--release", "8", "-d", str(out_cls), str(sample_java), str(empty_enum_java)],
                check=True,
                env=env,
            )

            # Also verify generic raw PropertyEnum parameterization (create & anonymous constructor)
            prop_src = root / "prop_src"
            prop_pkg = prop_src / "net" / "minecraft" / "block" / "properties"
            mod_pkg = prop_src / "com" / "example"
            prop_cls = root / "prop_cls"
            prop_pkg.mkdir(parents=True)
            mod_pkg.mkdir(parents=True)
            prop_cls.mkdir(parents=True)
            (prop_pkg / "PropertyEnum.java").write_text(
                "package net.minecraft.block.properties;\n"
                "import java.util.Collection;\n"
                "public class PropertyEnum<T extends Enum<T>> {\n"
                "    protected PropertyEnum(String name, Class<T> valueClass, Collection<T> allowed) {}\n"
                "    public static <T extends Enum<T>> PropertyEnum<T> create(String name, Class<T> clazz) {\n"
                "        return new PropertyEnum<T>(name, clazz, java.util.Collections.<T>emptyList());\n"
                "    }\n"
                "    public T readValue() { return null; }\n"
                "}\n",
                encoding="utf-8",
            )
            prop_sample = mod_pkg / "SampleProps.java"
            prop_sample.write_text(
                "package com.example;\n"
                "import net.minecraft.block.properties.PropertyEnum;\n"
                "public class SampleProps {\n"
                "    public enum MyEnum { A, B }\n"
                "    public static final PropertyEnum PART = PropertyEnum.create(\"part\", MyEnum.class);\n"
                "    public static final PropertyEnum PLANE = new PropertyEnum(\"plane\", MyEnum.class, java.util.Collections.emptyList()) {};\n"
                "    public MyEnum readBoth() {\n"
                "        MyEnum a = PART.readValue();\n"
                "        MyEnum b = PLANE.readValue();\n"
                "        return a != null ? a : b;\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            prop_proc = subprocess.run(
                [
                    str(JAVA_EXE),
                    "-cp",
                    f"{classes_dir}{os.pathsep}{MODPORTER_JAR}",
                    "NormalizeDecompiledJava",
                    str(prop_src),
                ],
                check=True,
                capture_output=True,
                text=True,
                env=env,
            )
            self.assertIn("raw_property_enums=2", prop_proc.stdout)
            prop_after = prop_sample.read_text(encoding="utf-8")
            self.assertIn("PropertyEnum<MyEnum> PART = PropertyEnum.create(\"part\", MyEnum.class);", prop_after)
            self.assertIn("PropertyEnum<MyEnum> PLANE = new PropertyEnum<MyEnum>(\"plane\", MyEnum.class", prop_after)
            subprocess.run(
                [
                    str(JAVAC_EXE),
                    "--release",
                    "8",
                    "-d",
                    str(prop_cls),
                    str(prop_pkg / "PropertyEnum.java"),
                    str(prop_sample),
                ],
                check=True,
                env=env,
            )

    def test_external_enum_ordinal_switch_recovers_cleanly(self):
        for req in [JAVA_EXE, JAVAC_EXE, VINEFLOWER_JAR, MCP_ZIP, *ASM_JARS]:
            if not req.is_file():
                self.skipTest(f"External toolchain file unavailable: {req}")

        env = intake.clean_java_env()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ext_src = root / "ext_src" / "net" / "minecraft" / "util"
            ext_cls = root / "ext_cls"
            mod_src = root / "mod_src" / "com" / "example"
            mod_cls = root / "mod_cls"
            verify_cls = root / "verify_cls"
            for d in (ext_src, ext_cls, mod_src, mod_cls, verify_cls):
                d.mkdir(parents=True, exist_ok=True)

            ext_enum = ext_src / "EnumFacing.java"
            ext_enum.write_text(
                "package net.minecraft.util;\n"
                "public enum EnumFacing {\n"
                "    DOWN, UP, NORTH, SOUTH, WEST, EAST;\n"
                "}\n",
                encoding="utf-8",
            )
            subprocess.run(
                [str(JAVAC_EXE), "--release", "8", "-d", str(ext_cls), str(ext_enum)],
                check=True,
                env=env,
            )
            ext_jar = root / "ext-enum.jar"
            with ZipFile(ext_jar, "w") as zf:
                zf.write(
                    ext_cls / "net" / "minecraft" / "util" / "EnumFacing.class",
                    "net/minecraft/util/EnumFacing.class",
                )

            mod_file = mod_src / "OrdinalSwitchMod.java"
            mod_file.write_text(
                "package com.example;\n"
                "import net.minecraft.util.EnumFacing;\n"
                "public class OrdinalSwitchMod {\n"
                "    public int sideCode(EnumFacing f) {\n"
                "        switch (f.ordinal()) {\n"
                "            case 0:\n"
                "                return 10;\n"
                "            case 2:\n"
                "                return 20;\n"
                "            case 5:\n"
                "                return 50;\n"
                "            default:\n"
                "                return -1;\n"
                "        }\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            subprocess.run(
                [str(JAVAC_EXE), "--release", "8", "-cp", str(ext_jar), "-d", str(mod_cls), str(mod_file)],
                check=True,
                env=env,
            )
            mod_jar = root / "mod-enum-switch.jar"
            with ZipFile(mod_jar, "w") as zf:
                zf.write(
                    mod_cls / "com" / "example" / "OrdinalSwitchMod.class",
                    "com/example/OrdinalSwitchMod.class",
                )

            out_dir = root / "out_project"
            receipt = intake.intake_jar(
                jar_path=mod_jar,
                out_dir=out_dir,
                mcp_zip=MCP_ZIP,
                vineflower=VINEFLOWER_JAR,
                asm_jars=ASM_JARS,
                javaparser_jars=[MODPORTER_JAR] if MODPORTER_JAR.is_file() else [],
                external_libs=[ext_jar],
                java_exe=JAVA_EXE,
            )

            self.assertIn("net/minecraft/util/EnumFacing", receipt["stagedExternalEnums"])
            self.assertFalse((out_dir / "src" / "main" / "java" / "net" / "minecraft" / "util" / "EnumFacing.java").exists())
            decompiled = (out_dir / "src" / "main" / "java" / "com" / "example" / "OrdinalSwitchMod.java").read_text(
                encoding="utf-8"
            )
            self.assertNotIn("Couldn't be decompiled", decompiled)
            subprocess.run(
                [
                    str(JAVAC_EXE),
                    "--release",
                    "8",
                    "-cp",
                    str(ext_jar),
                    "-d",
                    str(verify_cls),
                    str(out_dir / "src" / "main" / "java" / "com" / "example" / "OrdinalSwitchMod.java"),
                ],
                check=True,
                env=env,
            )

    def test_normalize_variable_declarator_cast_from_comparable(self):
        for req in [JAVA_EXE, JAVAC_EXE]:
            if not req.is_file():
                self.skipTest(f"External toolchain file unavailable: {req}")
        if not MODPORTER_JAR.is_file():
            self.skipTest(f"Shadow jar unavailable: {MODPORTER_JAR}")

        env = intake.clean_java_env()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            norm_cls = root / "norm_cls"
            src_dir = root / "src"
            verify_cls = root / "verify_cls"
            norm_cls.mkdir()
            src_dir.mkdir()
            verify_cls.mkdir()

            mod_pkg = src_dir / "com" / "example"
            mod_pkg.mkdir(parents=True)
            (mod_pkg / "GenericRawFieldSample.java").write_text(
                "package com.example;\n"
                "public class GenericRawFieldSample {\n"
                "    public interface Prop<T extends Comparable<T>> {}\n"
                "    public static class PropEnum<T extends Enum<T>> implements Prop<T> {}\n"
                "    public interface State {\n"
                "        <T extends Comparable<T>> T getValue(Prop<T> prop);\n"
                "    }\n"
                "    public static class BaseHolder<T extends Enum<T>> {\n"
                "        public final PropEnum<T> VARIANT = new PropEnum<T>();\n"
                "    }\n"
                "    public enum MyEnum { ALPHA, BETA }\n"
                "    @SuppressWarnings(\"rawtypes\")\n"
                "    public static class SubHolder extends BaseHolder {\n"
                "        public int read(State state) {\n"
                "            MyEnum v = state.getValue(this.VARIANT);\n"
                "            return v == MyEnum.ALPHA ? 1 : 0;\n"
                "        }\n"
                "    }\n"
                "    public interface ExtraMarker {}\n"
                "    public static class MultiBase<T extends Enum<T> & ExtraMarker> {\n"
                "        public final PropEnum<T> VARIANT = new PropEnum<T>();\n"
                "    }\n"
                "    public enum MultiEnum implements ExtraMarker { ONE, TWO }\n"
                "    @SuppressWarnings(\"rawtypes\")\n"
                "    public static class MultiSub extends MultiBase {\n"
                "        public int read(State state) {\n"
                "            MultiEnum v = state.getValue(this.VARIANT);\n"
                "            return v == MultiEnum.ONE ? 1 : 0;\n"
                "        }\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )

            subprocess.run(
                [str(JAVAC_EXE), "-cp", str(MODPORTER_JAR), "-d", str(norm_cls), str(SCRIPTS_DIR / "NormalizeDecompiledJava.java")],
                check=True,
                env=env,
            )
            norm_res = subprocess.run(
                [
                    str(JAVA_EXE),
                    "-cp",
                    f"{norm_cls}{os.pathsep}{MODPORTER_JAR}",
                    "NormalizeDecompiledJava",
                    str(src_dir),
                ],
                check=True,
                capture_output=True,
                text=True,
                env=env,
            )
            self.assertIn("narrowed_assigns=", norm_res.stdout)
            normalized = (mod_pkg / "GenericRawFieldSample.java").read_text(encoding="utf-8")
            self.assertIn("(com.example.GenericRawFieldSample.MyEnum)", normalized)
            self.assertIn("(com.example.GenericRawFieldSample.MultiEnum)", normalized)

            subprocess.run(
                [str(JAVAC_EXE), "--release", "8", "-d", str(verify_cls), str(mod_pkg / "GenericRawFieldSample.java")],
                check=True,
                env=env,
            )


if __name__ == "__main__":
    unittest.main()
