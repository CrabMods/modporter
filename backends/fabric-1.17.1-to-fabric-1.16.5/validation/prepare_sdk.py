"""Export both named Loom classpaths using only the bundled project and wrapper."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.17.1-to-fabric-1.16.5"
ENDPOINTS = (('1.17.1', '1.17.1+build.65', '0.16.14'), ('1.16.5', '1.16.5+build.1', '0.16.14'))
GRADLE = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
LOADER_HASHES = {
    "0.16.14": "9ed7b7f4197153ad97d71b4b9cd9148989e8f0c600934b035ce45f3ef003efc0",
    "0.16.10": "23557a7d6da3db971a6f9620cb62e7b6e6d1509f5138ebb87529877d2400e568",
}


def export(root, repo, side, game, yarn, loader, jdk, home):
    project = root / side
    wrapper = project / "gradle/wrapper"
    wrapper.mkdir(parents=True)
    shutil.copyfile(repo / "gradle/wrapper/gradle-wrapper.jar", wrapper / "gradle-wrapper.jar")
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        f"distributionSha256Sum={GRADLE}\n", encoding="utf8")
    (project / "settings.gradle").write_text("""pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'named-sdk'
""", encoding="utf8")
    (project / "build.gradle").write_text(f"""plugins {{ id 'fabric-loom' version '1.8.13' }}
dependencies {{
    minecraft "com.mojang:minecraft:{game}"
    mappings "net.fabricmc:yarn:{yarn}:v2"
    modImplementation "net.fabricmc:fabric-loader:{loader}"
}}
tasks.register('exportNamedClasspath') {{
    doLast {{
        def mapping = project.dependencies.create("net.fabricmc:yarn:{yarn}:v2")
        def archive = project.configurations.detachedConfiguration(mapping).singleFile
        def jars = project.configurations.compileClasspath.files + [archive]
        project.file('export.json').setText(groovy.json.JsonOutput.toJson(jars.collect {{ it.absolutePath }}), 'UTF-8')
    }}
}}
""", encoding="utf8")
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    subprocess.run([java, "-cp", wrapper / "gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                    "--no-daemon", "--max-workers=2", "exportNamedClasspath"], cwd=project, check=True,
                   env=dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home)))
    named, libraries, loaders, mappings = [], [], [], []
    for index, raw in enumerate(json.loads((project / "export.json").read_bytes())):
        path = Path(raw)
        if (not path.is_absolute() or path.resolve(strict=True) != path or not path.is_file()
                or path.suffix != ".jar" or not (path.is_relative_to(home) or path.is_relative_to(project))):
            raise ValueError("Unconfined Loom classpath entry")
        target = root / "jars" / side / str(index) / path.name
        target.parent.mkdir(parents=True)
        shutil.copyfile(path, target)
        with target.open("rb") as stream:
            sha = hashlib.file_digest(stream, "sha256").hexdigest()
        with zipfile.ZipFile(target) as jar:
            names = set(jar.namelist())
            is_game = "net/minecraft/item/ItemStack.class" in names
            if is_game and json.loads(jar.read("version.json"))["id"] != game:
                raise ValueError("Wrong named game version")
            if "fabric.mod.json" in names and json.loads(jar.read("fabric.mod.json"))["id"] == "fabricloader":
                loaders.append(sha)
            if "mappings/mappings.tiny" in names:
                mappings.append(path.name)
        (named if is_game else libraries).append(dict(path=target.relative_to(root).as_posix(), sha256=sha))
    if len(named) != 1 or loaders != [LOADER_HASHES[loader]] or mappings != [f"yarn-{yarn}-v2.jar"]:
        raise ValueError(f"Missing or conflicting game, Loader or Yarn for {game}")
    return {side: named[0], side + "Classpath": libraries}


def prepare_sdks(root, repo, *, gradle_home, jdk17_home):
    root.mkdir()
    lock = dict(schema="modporter.sdk-pair.v1", route=ROUTE)
    for side, endpoint in zip(("source", "target"), ENDPOINTS, strict=True):
        lock.update(export(root, repo, side, *endpoint, jdk17_home, gradle_home))
    path = root / "sdk.json"
    with path.open("x", encoding="utf8") as stream:
        json.dump(lock, stream, indent=2)
    return {"sdkLock": str(path)}
