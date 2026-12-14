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

JAVA_EXE = Path(r"C:\Program Files\Java\jdk-21\bin\java.exe")
JAVAC_EXE = Path(r"C:\Program Files\Java\jdk-21\bin\javac.exe")
WORK_ROOT = Path(r"S:\modporter-189-to-1122-work")
MCP_ZIP = WORK_ROOT / "sdk" / "ws-189-run" / "maven" / "de" / "oceanlabs" / "mcp" / "mcp_stable" / "22-1.8.9" / "mcp_stable-22-1.8.9.zip"
VINEFLOWER_JAR = WORK_ROOT / "sdk" / "tools" / "vineflower-1.10.1.jar"
GRADLE_8_LIB = WORK_ROOT / "gradle-home" / "wrapper" / "dists" / "gradle-8.14.4-bin" / "92wwslzcyst3phie3o264zltu" / "gradle-8.14.4" / "lib"
ASM_JARS = [
    GRADLE_8_LIB / "asm-9.8.jar",
    GRADLE_8_LIB / "asm-commons-9.8.jar",
    GRADLE_8_LIB / "asm-tree-9.8.jar",
]
MODPORTER_JAR = Path(__file__).resolve().parents[2] / "build" / "libs" / "modporter-0.5.5-all.jar"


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
            self.assertIn("raw_foreach=1", proc.stdout)
            self.assertIn("narrowed_locals=1", proc.stdout)
            self.assertIn("empty_enums=2", proc.stdout)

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


if __name__ == "__main__":
    unittest.main()
