"""Cross-loader JDK 17 recipes. Export actual remapped compile classpaths, in Gradle order."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import zipfile

import prepare_forge1192_sdk as forge

YARN = {"1.18.2": "1.18.2+build.4", "1.19.2": "1.19.2+build.28"}
PINS = {
    "fabric-loom-1.8.13.jar": "27a4fb8206ba9806b46663cc762ddbbbf43154cea9566f68f79673e220496771",
    "fabric-loader-0.16.10.jar": "23557a7d6da3db971a6f9620cb62e7b6e6d1509f5138ebb87529877d2400e568",
    "fabric-api-0.77.0+1.18.2.jar": "131c74c0409a004f5227781700de190e97630e0fe0a85dc9a3a88af2bbc5a38c",
    "fabric-api-0.77.0+1.19.2.jar": "0fc62744a38f629fe0840893713e6a111ed1263719f93e499c990688811824ec",
    "intermediary-1.18.2-v2.jar": "fc9863bf2f3e93478b24f1c71c2ce316ebd9f768f408ab3a25cd575bf31340df",
    "intermediary-1.19.2-v2.jar": "0f5dc71d6d24ec0f573953d005a66b0b2e02a85cc0302231e95c5e1a681f2767",
    "yarn-1.18.2+build.4-v2.jar": "707f6efcfa69446817a532fe5f90011bdcd991f3827978d04184e39c23a3774b",
    "yarn-1.19.2+build.28-v2.jar": "116df44bc49704d9e0ac8f4e99eb0f7ae5550c6041ff7f2915461e776283301f",
}
MARKERS = {"official": "net/minecraft/world/item/Item.class", "yarn": "net/minecraft/item/Item.class"}


# Mojang version metadata, downloads.client_mappings. The public file is cached privately.
OFFICIAL = {"1.18.2": "a661c6a55a0600bd391bdbbd6827654c05b2109c",
            "1.19.2": "8e8c9be5dc27802caba47053d4fdea328f7f89bd"}


def proof_pin(version, namespace):
    if namespace == "official":
        return "client.txt", "sha1", OFFICIAL[version]
    if namespace == "intermediary":
        name = f"intermediary-{version}-v2.jar"
        return name, "sha256", PINS[name]
    if namespace == "yarn":
        name = f"yarn-{YARN[version]}-v2.jar"
        return name, "sha256", PINS[name]
    raise ValueError("Missing mapping namespace")


def read_proof(base, version, namespace):
    name, algorithm, expected = proof_pin(version, namespace)
    path = base / name
    if not path.is_file() or path.resolve() != path:
        raise ValueError("Missing or indirect mapping namespace proof")
    data = path.read_bytes()
    if hashlib.new(algorithm, data).hexdigest() != expected:
        raise ValueError("Changed mapping namespace proof")
    return Path(name), hashlib.sha256(data).hexdigest(), data


def tiny(data, namespaces):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        lines = archive.read("mappings/mappings.tiny").decode().splitlines()
    if not lines or lines[0] != "tiny\t2\t0\t" + namespaces:
        raise ValueError("Wrong Tiny mapping namespace")
    return {line.split("\t")[1]: line.split("\t")[2] for line in lines if line.startswith("c\t")}


def mapping_index(base, version, namespace, files):
    name, files_hash, data = read_proof(base, version, namespace)
    files[name] = files_hash
    names = set()
    intermediary = {}
    if namespace == "yarn":
        mapped = tiny(data, "intermediary\tnamed")
        path, checksum, raw = read_proof(base, version, "intermediary")
        files[path] = checksum
        intermediary = tiny(raw, "official\tintermediary")
        names.update(mapped.values())
        for owner in intermediary.values():
            prefix = owner
            while prefix not in mapped and "$" in prefix:
                prefix = prefix.rsplit("$", 1)[0]
            names.add(mapped[prefix] + owner[len(prefix):] if prefix in mapped else owner)
        path, checksum, data = read_proof(base, version, "official")
        files[path] = checksum
    # Tiny can omit unchanged classes. Never override an explicit intermediary mapping.
    for line in data.decode().splitlines():
        if line.startswith((" ", "#")) or not line.endswith(":") or " -> " not in line:
            continue
        official, obf = line[:-1].replace(".", "/").split(" -> ", 1)
        if namespace == "official" or (official == obf and obf not in intermediary):
            names.add(official)
    if MARKERS[namespace][:-6] not in names:
        raise ValueError("Incomplete mapping namespace proof")
    return names


def verify_classes(archive, allowed, primary):
    seen = set()
    for entry in archive.namelist():
        name = re.sub(r"^META-INF/versions/[0-9]+/", "", entry)
        if not name.startswith("net/minecraft/") or not name.endswith(".class"):
            continue
        owner = name[:-6]
        if not primary or owner in seen or owner not in allowed:
            raise ValueError(f"Unverified mapping namespace class: {entry}")
        seen.add(owner)


def stage_mapping(output, home, version, mappings):
    name, algorithm, expected = proof_pin(version, mappings)
    if mappings in ("yarn", "intermediary"):
        paths = sorted((home / "caches/modules-2/files-2.1").rglob(name))
        if len(paths) != 1:
            raise ValueError("Missing or ambiguous mapping input")
        data = paths[0].read_bytes()
    else:
        url = f"https://piston-data.mojang.com/v1/objects/{expected}/client.txt"
        with urllib.request.urlopen(url, timeout=120) as response:
            data = response.read()
    if hashlib.new(algorithm, data).hexdigest() != expected:
        raise ValueError("Wrong mapping input")
    with (output / name).open("xb") as stream:
        stream.write(data)


def verify_inputs(home, version, mappings):
    names = ["fabric-loom-1.8.13.jar", "fabric-loader-0.16.10.jar",
             f"fabric-api-0.77.0+{version}.jar", f"intermediary-{version}-v2.jar"]
    if mappings == "yarn":
        names.append(f"yarn-{YARN[version]}-v2.jar")
    for name in names:
        matches = list((home / "caches/modules-2/files-2.1").rglob(name))
        if not matches or any(forge.sha256_file(p) != PINS[name] for p in matches):
            raise ValueError(f"Missing or changed Fabric input: {name}")
    client = home / "caches/fabric-loom" / version / "minecraft-client.jar"
    if forge.sha256_file(client) != forge.PINNED_SDK_INPUTS[version]["clientSha256"]:
        raise ValueError("Unexpected Loom client")


def loom(work, root, gradle_home, java, version, mappings):
    folder = work / "loom"
    wrapper = folder / "gradle/wrapper"
    wrapper.mkdir(parents=True)
    jar = wrapper / "gradle-wrapper.jar"
    shutil.copyfile(root / "gradle/wrapper/gradle-wrapper.jar", jar)
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n",
        encoding="utf8")
    (folder / "settings.gradle").write_text("""
pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'named-sdk'
""", encoding="utf8")
    mapping = {"official": "loom.officialMojangMappings()", "yarn": f"'net.fabricmc:yarn:{YARN[version]}:v2'"}[mappings]
    (folder / "build.gradle").write_text(f"""
plugins {{ id 'fabric-loom' version '1.8.13' }}
repositories {{ mavenCentral() }}
dependencies {{
    minecraft 'com.mojang:minecraft:{version}'
    mappings {mapping}
    modImplementation 'net.fabricmc:fabric-loader:0.16.10'
    modImplementation 'net.fabricmc.fabric-api:fabric-api:0.77.0+{version}'
}}
tasks.register('exportNamed') {{
    doLast {{
        def cp = configurations.compileClasspath.files.collect {{ it.absolutePath }}
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }}
}}
""", encoding="utf8")
    subprocess.run([java, "-cp", jar, "org.gradle.wrapper.GradleWrapperMain", "exportNamed",
                    "--no-daemon", "--max-workers=3", "--console=plain"], cwd=folder, check=True, timeout=1800,
                   env=dict(os.environ, JAVA_HOME=str(java.parents[1]), GRADLE_USER_HOME=str(gradle_home)))
    verify_inputs(gradle_home, version, mappings)
    paths = [Path(p).resolve(strict=True) for p in json.loads((folder / "classpath.json").read_bytes())]
    game, libs, found = [], [], set()
    for path in paths:
        if path.suffix != ".jar":
            raise ValueError(f"Non-JAR compile dependency: {path.name}")
        with zipfile.ZipFile(path) as archive:
            names = set(archive.namelist())
            if any(marker in names for key, marker in MARKERS.items() if key != mappings):
                raise ValueError("Conflicting mapping namespace")
            (game if MARKERS[mappings] in names else libs).append(path)
            found.update(names & {"net/fabricmc/api/ModInitializer.class",
                                  "net/fabricmc/fabric/api/event/lifecycle/v1/ServerLifecycleEvents.class"})
    if len(game) != 1 or len(found) != 2 or len(set(paths)) != len(paths):
        raise ValueError("Missing or ambiguous named Minecraft, loader or Fabric API classpath")
    return game[0], libs


def prepare(route, output, root, *, gradle_home, jdk17_home, mappings):
    start, end = route.split("-to-")
    version = start.split("-", 1)[1]
    if version not in YARN or {start, end} != {f"forge-{version}", f"fabric-{version}"}:
        raise ValueError("Unexpected cross-loader route")
    if mappings not in MARKERS or (start.startswith("forge-") and mappings != "yarn"):
        raise ValueError("Unsupported Fabric namespace")
    java = jdk17_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    output.mkdir(parents=True, exist_ok=False)
    # Use the signed-off same-loader bootstrap unchanged. Its lock is never relabelled.
    work = output / "work"
    old = forge.bootstrap_sdks(work / "fg", work / "pair/sdk.json", root, java, gradle_home)
    pair = forge.verify_sdk_lock(old)
    side = {"1.18.2": "source", "1.19.2": "target"}[version]

    def checked(entry):
        path = old.parent / entry["path"]
        if forge.sha256_file(path) != entry["sha256"]:
            raise ValueError("Forge input changed")
        return path

    endpoints = {
        "forge": (checked(pair[side]), [checked(e) for e in pair[side + "Classpath"]]),
        "fabric": loom(work, root, gradle_home, java, version, mappings),
    }

    stage_mapping(output, gradle_home, version, mappings)
    if mappings == "yarn":
        stage_mapping(output, gradle_home, version, "intermediary")
        stage_mapping(output, gradle_home, version, "official")

    def stage(path, name):
        destination = output / name
        expected = forge.sha256_file(path)
        with path.open("rb") as src, destination.open("xb") as dst:
            shutil.copyfileobj(src, dst)
        if forge.sha256_file(destination) != expected or not zipfile.is_zipfile(destination):
            raise ValueError(f"Invalid SDK artifact: {name}")
        return {"path": name, "sha256": expected}

    data = {"schema": "modporter.sdk-pair.v1", "route": route}
    for key, platform in (("source", start), ("target", end)):
        loader = platform.split("-", 1)[0]
        primary, libraries = endpoints[loader]
        label = "forge-official" if loader == "forge" else "fabric-" + mappings
        data[key] = stage(primary, label + ".jar")
        data[key + "Classpath"] = [stage(p, f"{label}-{i:04d}.jar") for i, p in enumerate(libraries)]
    if data["source"]["sha256"] == data["target"]["sha256"]:
        raise ValueError("Identical SDKs")
    lock = output / "sdk.json"
    with lock.open("x", encoding="utf8") as stream:
        json.dump(data, stream, indent=2)
    return {"sdkLock": str(lock)}
