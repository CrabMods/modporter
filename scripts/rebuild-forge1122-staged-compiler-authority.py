#!/usr/bin/env python3
"""Rebuild the separate Forge 2859 compiler-only authority from locally pinned publisher inputs.

This reconstructs mapped class declarations with the listed publisher tools. It
does not install Forge, run Minecraft, produce ForgeGradle's complete userdev
worktree, or modify any of the pre-existing ModPorter SDK pins.
"""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


PINS = {
    "minecraft-1.12.2-client.jar": "8ada07da5ee77dad3527bd7278fbd05ee1fc8a597813b216a871a2d7d64cc64f",
    "minecraft-1.12.2-server.jar": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "forge-1.12.2-14.23.5.2859-universal.jar": "bd8314729d787e35164476d75afb337afb9783917e4f6fa1f77f049adba22f2d",
    "forge-1.12.2-14.23.5.2859-userdev3.jar": "a53ba5db24966e9bd628a8689fba093ab5d729c90daeb05341ac7091b47e9930",
    "mcp_config-1.12.2-20200226.224830.zip": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "mcp_snapshot-20171003-1.12.zip": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
    "ForgeGradle-3.0.197.jar": "52370df87d9dfa19d3be56a9a7af7b4ac31f811d0cdac1ed2a9ada9de5ae4dfb",
    "gradle-api-4.9.jar": "fbbd9fae1d7ee4264b92156664b5256bebe7b11bc5c577cc01e35922511315f9",
    "mergetool-0.2.3.2-fatjar.jar": "00f405d3bcbdb20a3d4e41b3a22c9199d1fd0cce481da3363a9433867803749d",
    "binarypatcher-1.1.1-fatjar.jar": "0b035c849666cdd839b2c44deebf488736bdb19c1d588e8adf0bc9e15a5541cd",
    "SpecialSource-1.8.3-shaded.jar": "9105207cc68fbba768b314fa8584f7c63de2cf664f1fd50aaab4a386975a88bd",
    "guava-26.0-jre.jar": "a0e9cabad665bc20bcd2b01f108e5fc03f756e13aea80abaadb9f407033bea2c",
    "commons-io-2.4.jar": "cc6a41dc3eaacc9e440a6bd0d2890b20d36b4ee408fe2d67122f328bb6e01581",
    "fastcsv-1.0.2.jar": "1423630f0091e29381ccfa581bb19f5b0478f931bcba4fdba37431e543e0710c",
}
EXPECTED = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"

STRIP = r"""
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
public final class OfficialStrip {
    public static void main(String[] args) throws Exception {
        Class<?> owner = Class.forName("net.minecraftforge.gradle.mcp.function.StripJarFunction");
        Object tool = owner.getDeclaredConstructor().newInstance();
        Set<String> whitelist;
        try (Stream<String> lines = Files.lines(Paths.get(args[0]))) {
            whitelist = lines.filter(s -> !s.startsWith("\t"))
                .map(s -> s.split(" ")[0] + ".class").collect(Collectors.toSet());
        }
        Field storage = owner.getDeclaredField("filter");
        storage.setAccessible(true);
        storage.set(tool, whitelist);
        Method run = owner.getDeclaredMethod("strip", File.class, File.class, boolean.class);
        run.setAccessible(true);
        run.invoke(tool, new File(args[1]), new File(args[2]), true);
    }
}
"""
MAP = r"""
import java.io.File;
import net.minecraftforge.gradle.common.util.MappingFile;
import net.minecraftforge.gradle.common.util.McpNames;
public final class OfficialMap {
    public static void main(String[] args) throws Exception {
        MappingFile original = MappingFile.load(new File(args[0]));
        MappingFile output = new MappingFile();
        McpNames names = McpNames.load(new File(args[1]));
        for (MappingFile.Package pkg : original.getPackages())
            output.addPackage(pkg.getMapped(), pkg.getMapped());
        for (MappingFile.Cls cls : original.getClasses()) {
            output.addClass(cls.getMapped(), cls.getMapped());
            MappingFile.Cls to = output.getClass(cls.getMapped());
            for (MappingFile.Cls.Field field : cls.getFields())
                to.addField(field.getMapped(), names.rename(field.getMapped()));
            for (MappingFile.Cls.Method method : cls.getMethods())
                to.addMethod(method.getMapped(), method.getMappedDescriptor(), names.rename(method.getMapped()));
        }
        output.write(MappingFile.Format.TSRG, new File(args[2]));
    }
}
"""


def digest(path):
    state = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            state.update(chunk)
    return state.hexdigest()


def entries(path):
    with zipfile.ZipFile(path) as archive:
        names = [n for n in archive.namelist() if n.endswith(".class")]
        if len(names) != len(set(names)):
            raise ValueError(f"Duplicate classes in {path.name}")
        return {n: archive.read(n) for n in names}


def write_classes(path, selected, compression):
    with zipfile.ZipFile(path, "x", compression=compression) as output:
        for n in sorted(selected):
            record = zipfile.ZipInfo(n, date_time=(1980, 1, 1, 0, 0, 0))
            if compression == zipfile.ZIP_STORED:
                record.create_system = 3
                record.external_attr = 0o100644 << 16
            output.writestr(record, selected[n], compress_type=compression)


def extract(source, member, dest):
    with zipfile.ZipFile(source) as src:
        dest.write_bytes(src.read(member))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--inputs", type=Path, required=True, help="Directory with the 14 pinned local publisher inputs")
    p.add_argument("--jdk8", type=Path, required=True, help="Full JDK 8 home")
    p.add_argument("--output", type=Path, required=True, help="A new compiler-only JAR path")
    args = p.parse_args()
    src = args.inputs.resolve(strict=True)
    jdk = args.jdk8.resolve(strict=True) / "bin"
    out = args.output.absolute()
    if out.exists() or out.is_symlink():
        p.error("output already exists")
    for name, expected in PINS.items():
        f = src / name
        if not f.is_file() or digest(f) != expected:
            p.error(f"missing or nonmatching publisher input: {name}")
    version = subprocess.check_output([str(jdk / "javac"), "-version"], stderr=subprocess.STDOUT, text=True)
    if not version.strip().startswith("javac 1.8.0"):
        p.error("the supplied compiler must be JDK 8")
    with tempfile.TemporaryDirectory(prefix="forge2859-staged-compiler-") as tmp:
        d = Path(tmp)
        fg = src / "ForgeGradle-3.0.197.jar"
        ssg = src / "SpecialSource-1.8.3-shaded.jar"
        cp = [str(d), str(fg), str(src / "guava-26.0-jre.jar"), str(src / "commons-io-2.4.jar"),
              str(src / "fastcsv-1.0.2.jar"), str(src / "gradle-api-4.9.jar")]
        import os
        classpath = os.pathsep.join(cp)
        (d / "OfficialStrip.java").write_text(STRIP, encoding="utf-8")
        (d / "OfficialMap.java").write_text(MAP, encoding="utf-8")
        extract(src / "mcp_config-1.12.2-20200226.224830.zip", "config/joined.tsrg", d / "joined.tsrg")
        extract(src / "forge-1.12.2-14.23.5.2859-userdev3.jar", "joined.lzma", d / "joined.lzma")

        def run(command, name):
            with (d / (name + ".log")).open("wb") as log:
                proc = subprocess.run([str(x) for x in command], cwd=d, stdout=log, stderr=subprocess.STDOUT)
            if proc.returncode:
                tail = (d / (name + ".log")).read_text(encoding="utf-8", errors="replace")
                raise RuntimeError(f"{name} exited {proc.returncode}\n{tail[-6000:]}")
        java = [jdk / "java", "-Xmx650m"]
        run([jdk / "javac", "-proc:none", "-cp", classpath, "OfficialStrip.java", "OfficialMap.java"], "helpers")
        for side in ("client", "server"):
            run(java + ["-cp", classpath, "OfficialStrip", "joined.tsrg",
                        src / f"minecraft-1.12.2-{side}.jar", f"{side}-strip.jar"], f"strip-{side}")
        run(java + ["-jar", src / "mergetool-0.2.3.2-fatjar.jar", "--client", "client-strip.jar",
                    "--server", "server-strip.jar", "--ann", "1.12.2", "--output", "clean.jar",
                    "--inject", "false"], "merge")
        run(java + ["-jar", src / "binarypatcher-1.1.1-fatjar.jar", "--clean", "clean.jar", "--output",
                    "patched-only.jar", "--apply", "joined.lzma"], "patch")
        run(java + ["-cp", classpath, "OfficialMap", "joined.tsrg", src / "mcp_snapshot-20171003-1.12.zip",
                    d / "srg-to-mcp.tsrg"], "mcp-map")
        patched = entries(d / "patched-only.jar")
        if not {"bib.class", "bhc.class", "bhc$a.class", "ain$22.class"} <= set(patched):
            raise RuntimeError("missing expected publisher-patched Minecraft classes")
        combined = entries(src / "forge-1.12.2-14.23.5.2859-universal.jar")
        combined.update(entries(d / "clean.jar"))
        combined.update(patched)
        write_classes(d / "obf.jar", combined, zipfile.ZIP_DEFLATED)
        for before, after, mapping in [("obf.jar", "srg.jar", "joined.tsrg"),
                                        ("srg.jar", "mcp.jar", "srg-to-mcp.tsrg")]:
            run(java + ["-jar", ssg, "--in-jar", before, "--out-jar", after, "--srg-in", mapping], after)
        named = entries(d / "mcp.jar")
        if len(named) != 4787:
            raise RuntimeError(f"unexpected exact class inventory: {len(named)}")
        canonical = d / "compiler-only.jar"
        write_classes(canonical, named, zipfile.ZIP_STORED)
        if digest(canonical) != EXPECTED or entries(canonical) != named:
            raise RuntimeError(f"named compiler authority did not match its fixed digest: {digest(canonical)}")
        with canonical.open("rb") as source, out.open("xb") as sink:
            shutil.copyfileobj(source, sink)
    print(f"{EXPECTED}  {out}")


if __name__ == "__main__":
    main()
