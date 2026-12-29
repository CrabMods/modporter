"""Build 1.20.1 named classpaths and a descriptor-exact Tiny projection in an isolated ZIP SDK job."""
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

FABRIC = "fabric-1.20.1-to-forge-1.20.1"
FORGE = "forge-1.20.1-to-fabric-1.20.1"
YARN = "1.20.1+build.10"
YARN_SHA256 = "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea"
CLASS_NAME = re.compile(r"(?:[A-Za-z_$][\w$]*\.)*(?:[A-Za-z_$][\w$]*|package-info|module-info)")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def download(url, checksum, algorithm):
    require(url.startswith(("https://piston-meta.mojang.com/", "https://piston-data.mojang.com/",
                            "https://maven.fabricmc.net/")), "Unexpected mapping host")
    with urllib.request.urlopen(url, timeout=120) as response:
        data = response.read()
    require(hashlib.new(algorithm, data).hexdigest() == checksum, f"Mapping checksum mismatch for {url}")
    return data


def tiny(artifact, version, pin, namespaces):
    url = f"https://maven.fabricmc.net/net/fabricmc/{artifact}/{version}/{artifact}-{version}-v2.jar"
    with zipfile.ZipFile(io.BytesIO(download(url, pin, "sha256"))) as jar:
        header, *lines = jar.read("mappings/mappings.tiny").decode().splitlines()
    require(header == "tiny\t2\t0\t" + namespaces, "Unexpected mapping namespaces")
    classes, members = {}, {}
    owner = None
    for line in lines:
        parts = line.split("\t")
        if parts[0] == "c":
            _, owner, target = parts
            require(owner not in classes and target, "Duplicate or blank class row")
            # This pinned Yarn build encodes package-info as PackageInfo<intermediary ID>.
            # Keep each container distinct and reject aliases belonging to a different ID.
            if artifact == "yarn" and version == YARN and pin == YARN_SHA256:
                alias = re.fullmatch(r"net/minecraft/unused/packageinfo/PackageInfo([0-9]+)", target)
                if alias:
                    require(owner == "net/minecraft/class_" + alias[1], "Mismatched Yarn package-info ID")
                    target += "/package-info"
            classes[owner] = target
        elif parts[:2] in (["", "m"], ["", "f"]):
            _, kind, desc, name, target = parts
            key = owner, kind, name, desc
            require(owner and key not in members and target, "Duplicate or blank member row")
            members[key] = target
    return classes, members


def official():
    with urllib.request.urlopen("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json", timeout=90) as r:
        version, = (v for v in json.load(r)["versions"] if v["id"] == "1.20.1")
    meta = json.loads(download(version["url"], version["sha1"], "sha1"))
    require(meta["id"] == "1.20.1", "Wrong Minecraft mapping release")
    entry = meta["downloads"]["client_mappings"]
    return download(entry["url"], entry["sha1"], "sha1").decode().splitlines()


def class_header(line):
    names = line.removesuffix(":").split(" -> ")
    require(line.endswith(":") and len(names) == 2 and all(CLASS_NAME.fullmatch(name) for name in names),
            f"Invalid Mojang class header: {line}")
    return names


def projection():
    intermediary, inter_members = tiny("intermediary", "1.20.1",
        "26b60a7dac40e19609cdf095f7124a79ea426d8a84344bc8883c7210f0294799", "official\tintermediary")
    yarn, named_members = tiny("yarn", YARN, YARN_SHA256, "intermediary\tnamed")
    # Only the normalized Yarn names identify containers. Check each hop independently
    # before the projection can discard members missing from the other tables.
    container_ids = {inter for inter, target in yarn.items() if target.endswith(("/package-info", "/module-info"))}
    for obf, _, _, _ in inter_members:
        if intermediary[obf] in container_ids:
            raise ValueError(f"Unexpected Intermediary member under excluded container {obf}")
    for inter, _, _, _ in named_members:
        if inter in container_ids:
            raise ValueError(f"Unexpected Yarn member under excluded container {inter}")
    rows = official()
    classes, owners = {}, {}
    for line in rows:
        if not line or line.startswith("#") or line[0].isspace():
            continue
        real, obf = class_header(line)
        require(real not in classes and obf not in owners, "Ambiguous Mojang class")
        classes[real] = obf
        owners[obf] = real
    primitives = dict(zip("void boolean byte char double float int long short".split(), "VZBCDFIJS"))

    def desc(name, namespace):
        if name.endswith("[]"):
            return "[" + desc(name[:-2], namespace)
        if name in primitives:
            return primitives[name]
        if name in classes:
            value = classes[name]
            if namespace in ("intermediary", "yarn"):
                value = intermediary[value]
            if namespace == "yarn":
                value = yarn[value]
                if value not in bound:
                    raise KeyError(value)
        else:
            require(not name.startswith("net.minecraft."), "Missing game descriptor owner")
            value = name.replace(".", "/")
        return "L" + value + ";"

    bound, containers = {}, set()
    for real, obf in classes.items():
        inter = intermediary.get(obf)
        target = yarn.get(inter) if inter else None
        mojang_container = real.endswith((".package-info", ".module-info"))
        yarn_container = inter in container_ids
        if mojang_container or yarn_container:
            require(inter and target, f"Missing container mapping for {real}")
            require(mojang_container and yarn_container and real.rsplit(".", 1)[1] == target.rsplit("/", 1)[1],
                    f"Mismatched container mapping: {real} -> {target}")
            require(target not in containers, f"Duplicate Yarn container: {target}")
            containers.add(target)
        elif real.startswith("net.minecraft.") and target and target.startswith("net/minecraft/"):
            require(target not in bound, "Ambiguous Yarn class")
            bound[target] = real.replace(".", "/")
    out = ["tiny\t2\t0\tyarn\tmojang"]
    owner = None
    excluded_container = False
    for line in rows:
        if not line or line.startswith("#"):
            continue
        if not line[0].isspace():
            real, obf = class_header(line)
            inter = intermediary.get(obf)
            owner = yarn.get(inter) if inter else None
            excluded_container = owner in containers
            if owner in bound:
                out.append(f"c\t{owner}\t{bound[owner]}")
            continue
        require(not excluded_container, f"Unexpected member under excluded container {owner}")
        if owner not in bound:
            continue
        sig, raw = line.strip().split(" -> ")
        result, member = re.sub(r"^\d+:\d+:", "", sig).split(" ", 1)
        method = "(" in member
        kind = "m" if method else "f"
        name = member.partition("(")[0]
        if name in ("<init>", "<clinit>"):
            continue
        args = member.partition("(")[2].partition(")")[0]

        def signature(namespace):
            params = "".join(desc(a, namespace) for a in args.split(",") if a)
            return ("(" + params + ")" if method else "") + desc(result, namespace)

        # The table is the intersection only. No identity rows are manufactured.
        # Referencing any excluded class, descriptor or member is a hard error in PairedNames.
        try:
            old = inter_members[obf, kind, raw, signature("official")]
            new = named_members[inter, kind, old, signature("intermediary")]
            descriptor = signature("yarn")
        except KeyError:
            continue
        out.append(f"\t{kind}\t{descriptor}\t{new}\t{name}")
    require(bound and any(row.startswith("\tm\t") for row in out), "Empty mapping intersection")
    return "\n".join(out) + "\n"


def artifact(path):
    with path.open("rb") as stream:
        return dict(path=path.name, sha256=hashlib.file_digest(stream, "sha256").hexdigest())


def capture(work, root, java, fabric, api):
    label = "fabric" if fabric else "forge"
    project = work / label
    wrapper = project / "gradle/wrapper"
    wrapper.mkdir(parents=True)
    shutil.copyfile(root / "gradle/wrapper/gradle-wrapper.jar", wrapper / "gradle-wrapper.jar")
    if fabric:
        version, pin = "8.10.2", "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        repo = "https://maven.fabricmc.net/"
        build = f"""plugins {{ id 'fabric-loom' version '1.8.13' }}
repositories {{ mavenCentral() }}
dependencies {{
    minecraft 'com.mojang:minecraft:1.20.1'
    mappings 'net.fabricmc:yarn:{YARN}:v2'
    modImplementation 'net.fabricmc:fabric-loader:0.16.10'
    modImplementation 'net.fabricmc.fabric-api:fabric-api:{api}'
}}
"""
        anchor = "net/minecraft/item/Item.class"
    else:
        version, pin = "8.8", "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        repo = "https://maven.minecraftforge.net/"
        build = """plugins {
    id 'java'
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}
minecraft { mappings channel: 'official', version: '1.20.1' }
dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.4.0' }
"""
        anchor = "net/minecraft/world/item/Item.class"
    (wrapper / "gradle-wrapper.properties").write_text(
        f"distributionUrl=https\\://services.gradle.org/distributions/gradle-{version}-bin.zip\n"
        f"distributionSha256Sum={pin}\n", encoding="utf8")
    (project / "settings.gradle").write_text(
        "pluginManagement { repositories { maven { url = uri('" + repo + "') }; gradlePluginPortal(); mavenCentral() } }\n"
        "rootProject.name = 'sdk'\n", encoding="utf8")
    (project / "build.gradle").write_text(build + """
tasks.register('exportSdk') {
    dependsOn 'compileJava'
    doLast {
        def cp = project.configurations.compileClasspath.files.collect { it.absolutePath }
        project.file('cp.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }
}
""", encoding="utf8")
    subprocess.run([java, "-cp", wrapper / "gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                    "--no-daemon", "--max-workers=2", "exportSdk"], cwd=project, check=True,
                   env=dict(os.environ, JAVA_HOME=str(java.parent.parent)))
    games, libs = [], []
    for i, filename in enumerate(json.loads((project / "cp.json").read_bytes())):
        src = Path(filename)
        require(src.suffix == ".jar" and src.is_file(), "Non-JAR compile input")
        with zipfile.ZipFile(src) as jar:
            game = anchor in jar.namelist()
        copy = work / f"{label}-{i}.jar"
        shutil.copyfile(src, copy)
        (games if game else libs).append(artifact(copy))
    require(len(games) == 1, f"Expected one named {label} SDK")
    return games[0], libs


def prepare(route, work, root, java):
    require(route in (FABRIC, FORGE), "Unsupported SDK direction")
    data = projection()
    yarn = capture(work, root, java, True, "0.92.2+1.20.1" if route == FABRIC else "0.92.6+1.20.1")
    mojang = capture(work, root, java, False, None)
    path = work / "names.jar"
    with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED) as jar:
        jar.writestr("META-INF/modporter/1.20.1/names.tiny", data)
        jar.writestr("META-INF/modporter/1.20.1/pair", f"{YARN}\n{yarn[0]['sha256']}\n{mojang[0]['sha256']}\n")
    source, target = (yarn, mojang) if route == FABRIC else (mojang, yarn)
    mapping = artifact(path)
    lock = work / "sdk.json"
    lock.write_text(json.dumps(dict(schema="modporter.sdk-pair.v1", route=route,
        source=source[0], target=target[0], sourceClasspath=source[1] + [mapping],
        targetClasspath=target[1] + [mapping])), encoding="utf8")
    return lock
