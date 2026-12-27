"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.20.1-to-forge-1.20.1"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk(major):
    home = Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]).resolve(strict=True)
    if not any(line.startswith(f'JAVA_VERSION="{major}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    result = args.result.resolve()
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    cli, target = jdk("21"), jdk("17")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    source, project, report = work / "source", work / "converted", work / "report.md"
    if result.parent != work or any(path.exists() for path in (source, project, report, result)):
        raise ValueError("Expected a fresh component work directory and receipt")
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    subprocess.run([cli, "-jar", jar, "port", "--src", source, "--out", project,
                    "--from", "fabric@1.20.1", "--to", "forge@1.20.1", "--experimental",
                    "--report", report], check=True, cwd=work, timeout=900)
    summary = report.read_text(encoding="utf-8").splitlines()
    if any(f"**Total {field}**: 0" not in [s.removeprefix("- ").strip() for s in summary]
           for field in ("errors", "skipped")):
        raise ValueError("Expected zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "jar", "--no-daemon", "--max-workers=3", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if len(artifacts) != 1 or digest(jar) != producer:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        expected = {"org/example/Bootstrap.class", "org/example/ClientHooks.class", "META-INF/mods.toml", "pack.mcmeta"}
        if not expected.issubset(built.namelist()) or "fabric.mod.json" in built.namelist() or built.testzip():
            raise ValueError("Incomplete or corrupt target mod")
        if json.loads(built.read("pack.mcmeta"))["pack"]["pack_format"] != 15:
            raise ValueError("Wrong resource pack format")
        for name in expected:
            if name.endswith(".class") and b"net/fabricmc/" in built.read(name):
                raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, report=report.name, project=project.name,
                       built=[artifacts[0].relative_to(work).as_posix()]), stream, indent=2)


if __name__ == "__main__":
    main()
