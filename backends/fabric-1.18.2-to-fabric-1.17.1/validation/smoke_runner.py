"""Offline component smoke using a prepared wrapper home, named SDK pair and the candidate producer."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.18.2-to-fabric-1.17.1"
ROOT = Path(__file__).resolve().parents[3]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fixture(src, lock):
    names = [Path(row["path"]).name for row in json.loads(lock.read_bytes())["sourceClasspath"]]
    yarn, = [name[5:-7] for name in names if re.fullmatch(r"yarn-1\.18\.2\+build\.\d+-v2\.jar", name)]
    src.mkdir()
    for script in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar"):
        (src / script).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / script, src / script)
    files = {
        "gradle/wrapper/gradle-wrapper.properties": (
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
            "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n"
        ),
        "settings.gradle": """pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'route-smoke'
""",
        "gradle.properties": f"minecraft_version=1.18.2\nyarn_mappings={yarn}\nloader_version=0.16.10\n",
        "build.gradle": """plugins { id 'fabric-loom' version '1.8.13' }
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
tasks.withType(JavaCompile).configureEach { options.release = 17 }
""",
        "src/main/resources/fabric.mod.json": json.dumps({
            "schemaVersion": 1, "id": "route_smoke", "version": "1.0.0",
            "entrypoints": {"main": ["example.RouteSmoke"]},
            "depends": {"minecraft": "1.18.2", "java": ">=17", "fabricloader": ">=0.16.10"},
        }),
        "src/main/resources/pack.mcmeta": '{"pack":{"pack_format":8,"description":"Smoke"}}',
        "src/main/java/example/RouteSmoke.java": """package example;
import net.fabricmc.api.ModInitializer;
import net.minecraft.util.math.MathHelper;
public final class RouteSmoke implements ModInitializer {
    public void onInitialize() {
        int i = 1;
        if (MathHelper.clamp(i++, 0, 2) != 1 || i != 2) throw new AssertionError();
    }
}
""",
    }
    for name, text in files.items():
        path = src / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")


def main():
    parser = argparse.ArgumentParser()
    for name in ("jar", "result", "work"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("MODPORTER_FABRIC_1182_1171_SDK_LOCK"))
    args = parser.parse_args()
    if args.sdk_lock is None:
        parser.error("Set MODPORTER_FABRIC_1182_1171_SDK_LOCK to the prepared SDK pair")
    lock = args.sdk_lock.resolve(strict=True)
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    src, out, report = work / "input", work / "ported", work / "report.md"
    if any(path.exists() for path in (out, report, args.result)):
        raise FileExistsError("Smoke requires fresh output paths")
    jdk = Path(os.environ["MODPORTER_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)))

    def build(path, task):
        subprocess.run([java, "-cp", path / "gradle/wrapper/gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                        "--offline", "--no-daemon", "--max-workers=3", task], cwd=path, env=env, check=True)

    fixture(src, lock)
    build(src, "compileJava")
    subprocess.run([java, "-jar", jar, "port", "--src", src, "--out", out, "--from", "fabric@1.18.2",
                    "--to", "fabric@1.17.1", "--experimental", "--offline", "--sdk-lock", lock, "--report", report],
                   cwd=work, env=env, check=True)
    summary = report.read_text(encoding="utf-8")
    if any(f"**Total {metric}**: 0" not in summary for metric in ("errors", "skipped")):
        raise RuntimeError("Migration did not produce a clean report")
    build(out, "remapJar")
    built, = [p for p in (out / "build/libs").glob("*.jar") if not p.name.endswith(("-dev.jar", "-sources.jar"))]
    with zipfile.ZipFile(built) as archive:
        deps = json.loads(archive.read("fabric.mod.json"))["depends"]
        metadata = json.loads(archive.read("pack.mcmeta"))["pack"]
        header = archive.read("example/RouteSmoke.class")[:8]
        if (deps["minecraft"] != "1.17.1" or deps["java"] != ">=16" or metadata["pack_format"] != 7
                or header != bytes.fromhex("cafebabe0000003c") or digest(jar) != producer):
            raise RuntimeError("Unexpected producer, target metadata or Java class version")
    receipt = dict(passed=True, producer=producer, report=report.name, project=out.name,
                   sdkLock=digest(lock), built=[built.relative_to(work).as_posix()])
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)


if __name__ == "__main__":
    main()
