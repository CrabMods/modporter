#!/usr/bin/env python3
"""Construct or embed a reviewed byte-exact Forge 1.19.2 shared compatibility runtime."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path, PurePosixPath
from tempfile import TemporaryDirectory
from typing import NamedTuple
import json
import os
import re
import subprocess
import tomllib
import zipfile

SDK = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
MAPPING = "4b72682ab9e3b4e1caecdfb1805804cf746579192bae91a82f35ac8e21c8ed51"
FART = "c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
class Family(NamedTuple):
    source: str
    runtime: str
    short: str
    description: str
    primary: str
    private_names: tuple[str, ...]
    artifact: str

FAMILIES = {
    "blocknames": Family(
        "17697fb1c42264592e2404a75e0b39202d3ea5c49416240286dc44fe40ce4a37",
        "e6f42a7883c97050aa70642f36ea36b0fb93a94773b923eae417b3ac205506b9",
        "blocknames", "block registry names", "BlockNames", (), "legacy-block-names"),
    "jei": Family(
        "9cc5e5139064407e8c3f88dace0ff7dd7f5431fecd4abbc569cb09b0b031fb39",
        "81c8543ce4c5e6a0e26266bdb84219b1dfe883eeebbc78892118bd939d874604",
        "jei", "JEI item layout", "LegacyItemLayout",
        ("LegacyItemLayout$Rows", "LegacyItemLayout$Slot", "LegacyItemLayout$Inset", "LegacyItemLayout$Contents"), "legacy-jei-layout"),
    "predicate": Family(
        "8f7ed1529ef9a614c039eda9ee235772245f3c2ad91ccb6c61178ec065265967",
        "67e2db6f50b004dc6b1ed6021455aefc79627f43fcb647a7a0d0f73915c667ca",
        "predicate", "singleton predicate", "LegacyBlockPredicates", (), "legacy-singleton-predicate"),
    "durability": Family(
        "7618ae489f3f163c65e21fddeb09c2a7cdb4c9d172fcb0e373e9a9e462cd1c2b",
        "37ddfcb0781e4aacc677810c30cb4a07f3debca9b6912b4b83bc512a51463182",
        "durability", "no-player durability", "LegacyItemDamage", ("LegacyItemDamage$Borrowed",), "legacy-no-player-durability"),
    "renderquads": Family(
        "b61107fdf8aa09828745d8ec6cb80d718e4f399438fe78794ab30af8fdfeeccb",
        "4f361dfbb76d7bea41db021c4cce020103f76c04e1909a5db5bc281620d9a9d6",
        "renderquads", "quad copies", "LegacyBlockQuadCopies", (), "renderquads"),
}
VERSION = "0.1.0"
OLD_PACKAGE = "com/modporter/compat/forge1192"


def runtime_parts(spec):
    if spec.short == "renderquads":
        return ("modporter_forge1192_renderquads_runtime", "modporter.forge1192.renderquads",
                f"{OLD_PACKAGE}/renderquads", {"group": "com.modporter.compat", "artifact": "forge1192-renderquads"},
                "META-INF/jarjar/modporter-forge1192-renderquads-runtime.jar")
    mod_id = f"modporter_forge1192_legacy_{spec.short}_runtime"
    module = f"modporter.forge1192.legacy.{spec.short}"
    api = f"{OLD_PACKAGE}/{spec.short}"
    artifact = {"group": "com.modporter.compat", "artifact": "forge1192-"+spec.artifact}
    nested = f"META-INF/jarjar/modporter-legacy-{spec.short}-runtime.jar"
    return mod_id, module, api, artifact, nested

METADATA = "META-INF/jarjar/metadata.json"
MANIFEST = "META-INF/MANIFEST.MF"
MODS = "META-INF/mods.toml"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def digest(path):
    with path.open("rb") as stream:
        from hashlib import file_digest
        return file_digest(stream, "sha256").hexdigest()


def physical(path):
    path = path.absolute()
    require(path.is_file() and path.resolve(strict=True) == path, f"Requires physical input: {path}")
    return path


def pinned(path, expected):
    path = physical(path)
    require(digest(path) == expected, f"Wrong digest: {path}")
    return path


def new_output(path):
    path = path.absolute()
    require(path.parent.resolve(strict=True) == path.parent and not os.path.lexists(path), "Output must not already exist")
    return path


def zip_bytes(path, entries):
    with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        for name, data in sorted(entries.items()):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o100644 << 16
            out.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)


def load_zip(path):
    require(path.stat().st_size <= 256_000_000, "Input archive exceeds normalized assembly scope")
    result = {}
    total = 0
    with zipfile.ZipFile(path) as jar:
        for entry in jar.infolist():
            name = entry.filename
            parsed = PurePosixPath(name)
            require(not parsed.is_absolute() and ".." not in parsed.parts and "\\" not in name and ":" not in name,
                    "Noncanonical consumer archive path")
            require(entry.file_size <= 96_000_000 and name not in result, "Oversize or duplicate archive entry")
            total += entry.file_size
            require(total <= 500_000_000, "Expanded archive exceeds normalized assembly scope")
            if not entry.is_dir():
                result[name] = jar.read(entry)
    return result


def build(args):
    spec = FAMILIES[args.family]
    MOD_ID, MODULE, API, _, _ = runtime_parts(spec)
    java = physical(args.java)
    javac = physical(java.with_name("javac"))
    sdk = pinned(args.named_sdk,
        "03abb3b7f7ebbf59ecd1dbf2c2c0321e8918168a2bc90842c930864fc30ed7f2" if spec.short in {"jei", "blocknames"} else SDK)
    bridge = pinned(args.mapping, "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7"
                    if spec.short in {"jei", "renderquads", "blocknames"} else MAPPING)
    fart = pinned(args.fart, FART)
    source = pinned(args.source, spec.source)
    final = new_output(args.output)
    raw = physical(args.compile_manifest).read_bytes()
    require(len(raw) <= 65_536, "Compile manifest exceeds scope")
    cp = [sdk]
    for line in raw.decode("utf-8").splitlines():
        sha, row = line.split("\t")
        require(re.fullmatch("[0-9a-f]{64}", sha), "Invalid compile manifest digest")
        jar = pinned(Path(row), sha)
        require(jar not in cp and len(cp) < 161, "Duplicate or excessive compiler operands")
        cp.append(jar)
    remap_libs = []
    notices = {}
    if spec.short == "blocknames":
        top = Path(__file__).resolve().parents[1]
        for file, fingerprint in {
            "LICENSE": "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4",
            "NOTICE": "e60904f5daf8d7dc5c336deaac359cf1519458197f1793d22bb1ba4d8aee7c6b",
        }.items():
            notices["META-INF/" + file] = pinned(top / file, fingerprint).read_bytes()
        ordered = "".join(digest(jar) + "\n" for jar in cp[1:]).encode("ascii")
        require(len(cp) == 101 and sha256(ordered).hexdigest() ==
                "971830feb71ed051049510e2428141d3fdcaa1bd0920df2e1a467c5f91ce20fc",
                "Expected the ordered stock target classpath for block names")
        guava = pinned(cp[5], "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9")
        remap_libs = ["--lib", str(guava)]
    if spec.short == "jei":
        ordered = "".join(digest(jar) + "\n" for jar in cp[1:]).encode("ascii")
        require(len(cp) == 103 and sha256(ordered).hexdigest() ==
                "e9a556e66836c5a434a19d9a9f0e13053e2e2d7fe40ae78f34a8bc703509b223",
                "Expected the ordered stock target classpath followed by JEI common and Forge APIs")
        remap_libs = ["--lib", str(cp[-2]), "--lib", str(cp[-1])]
    expected_classes = {f"{API}/{name}.class" for name in (spec.primary, *spec.private_names)}
    with TemporaryDirectory(prefix="forge1192-shared-legacy-predicate-") as temporary:
        tmp = Path(temporary)
        classes = tmp / "classes"
        classes.mkdir()
        extra_compile = (["-J-Xmx183m", "-J-XX:ActiveProcessorCount=1", "-J-XX:+UseSerialGC", "-J-XX:-UsePerfData",
                          "-Xlint:all,-processing,-classfile", "-Werror", "-implicit:none", "-encoding", "UTF-8"]
                         if spec.short == "blocknames" else [])
        subprocess.run([str(javac), *extra_compile, "--release", "17", "-proc:none", "-g:none", "-cp", os.pathsep.join(map(str, cp)),
                        "-d", str(classes), str(source)], check=True)
        named = tmp / "named.jar"
        zip_bytes(named, {f.relative_to(classes).as_posix(): f.read_bytes() for f in classes.rglob("*.class")})
        srg = tmp / "srg.jar"
        budget = (["-Xmx305m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1", "-XX:-UsePerfData"]
                  if spec.short == "blocknames" else ["-Xmx455m"])
        threads = "1" if spec.short == "blocknames" else "2"
        subprocess.run([str(java), *budget, "-jar", str(fart), "--input", str(named), "--output", str(srg),
                        "--map", str(bridge), "--reverse", "--threads", threads, "--lib", str(sdk), *remap_libs], check=True)
        content = {k: val for k, val in load_zip(srg).items() if k.endswith(".class")}
        require(set(content) == expected_classes, "Shared runtime class set changed")
        content[MANIFEST] = f"Manifest-Version: 1.0\r\nAutomatic-Module-Name: {MODULE}\r\n\r\n".encode()
        license_id = "Apache-2.0" if spec.short == "blocknames" else "MIT"
        content[MODS] = f'''modLoader="lowcodefml"
loaderVersion="[1,)"
license="{license_id}"
[[mods]]
modId="{MOD_ID}"
version="{VERSION}"
displayName="ModPorter Forge 1.19.2 legacy {spec.description} runtime"
displayTest="IGNORE_ALL_VERSION"
[[dependencies.{MOD_ID}]]
modId="forge"
mandatory=true
versionRange="[43.5.0]"
ordering="NONE"
side="BOTH"
'''.encode()
        if spec.short == "blocknames":
            content.update(notices)
            content["pack.mcmeta"] = b'{"pack":{"pack_format":9,"forge:resource_pack_format":9,"forge:data_pack_format":10,"description":"ModPorter legacy block names"}}'
        if spec.short == "renderquads":
            content[MODS] = content[MODS].replace(b"legacy quad copies runtime", b"legacy quad copies")
            content["pack.mcmeta"] = b'{"pack":{"pack_format":9,"description":"ModPorter legacy render quads"}}'
        if spec.short == "jei":
            content[MODS] += f"""[[dependencies.{MOD_ID}]]
modId="jei"
mandatory=false
versionRange="[11.81.0.1103]"
ordering="AFTER"
side="CLIENT"
""".encode()
            content["pack.mcmeta"] = b'{"pack":{"pack_format":9,"description":"ModPorter legacy JEI item layout"}}'
        staged = tmp / "ready.jar"
        zip_bytes(staged, content)
        require(digest(staged) == spec.runtime, "Reviewed runtime bytes did not reproduce")
        with final.open("xb") as dest:
            dest.write(staged.read_bytes())
    print(f"{spec.runtime}  {final}")


def package(args):
    spec = FAMILIES[args.family]
    MOD_ID, _, API, ARTIFACT, NESTED = runtime_parts(spec)
    base = physical(args.consumer)
    shared = pinned(args.runtime, spec.runtime)
    final = new_output(args.output)
    files = load_zip(base)
    require(not any(re.fullmatch(r"META-INF/[^/]+\.(?:SF|RSA|DSA|EC)", name, re.I) for name in files),
            "Signed archives cannot be repackaged by this tool")
    require(NESTED not in files and not any(n.startswith(API+"/") or
            n.startswith(OLD_PACKAGE+"/"+spec.primary) for n in files), "Embedded shared runtime already occupies the consumer")
    require(any(f"{API}/{spec.primary}".encode() in val for n, val in files.items() if n.endswith(".class")),
            "No compiled shared helper reference in consumer")
    if spec.short == "blocknames":
        links = set()
        for name, data in files.items():
            if name.endswith(".class"):
                require(len(data) <= 4_000_000 and not name.startswith("META-INF/versions/"),
                        "Block names packaging needs a single class view")
                owner, _ = class_owners(data, links)
                require(not owner.startswith(BLOCK_NAMES.rpartition(b"/")[0] + b"/"),
                        "Embedded block names implementation")
            if name.endswith(".jar"):
                require(sha256(data).hexdigest() != spec.runtime, "Shared block names runtime already nested")
        require(links, "No typed block names method reference")
    raw = files[MODS].decode("utf-8")
    config = tomllib.loads(raw)
    require(re.fullmatch("[a-z][a-z0-9_]{1,63}", args.mod_id) and args.mod_id != MOD_ID and
            [m["modId"] for m in config.get("mods", [])] == [args.mod_id],
            "A single matching independent Forge modId is required")
    dependency = {"modId": MOD_ID, "mandatory": True, "versionRange": f"[{VERSION}]",
                  "ordering": "AFTER", "side": "BOTH"}
    matches = [r for r in config.get("dependencies", {}).get(args.mod_id, []) if r.get("modId") == MOD_ID]
    require(not matches or matches == [dependency], "Consumer already declares a different shared runtime dependency")
    if not matches:
        raw = raw.rstrip("\r\n") + f'''
[[dependencies.{args.mod_id}]]
modId="{MOD_ID}"
mandatory=true
versionRange="[{VERSION}]"
ordering="AFTER"
side="BOTH"
'''
        tomllib.loads(raw)
    metadata = (unique_json if spec.short == "blocknames" else json.loads)(files.get(METADATA, b'{"jars":[]}'))
    require(isinstance(metadata, dict) and isinstance(metadata.get("jars"), list), "Wrong existing JarJar metadata")
    require(not any(r.get("identifier") == ARTIFACT or r.get("path") == NESTED for r in metadata["jars"]),
            "Existing JarJar path or runtime identity conflicts")
    metadata["jars"].append({"identifier": ARTIFACT,
                              "version": {"range": f"[{VERSION}]", "artifactVersion": VERSION},
                              "path": NESTED, "isObfuscated": True})
    files.update({MODS: raw.encode(), METADATA: json.dumps(metadata, separators=(",", ":"), sort_keys=True).encode(),
                  NESTED: shared.read_bytes()})
    zip_bytes(final, files)
    print(f"{digest(final)}  {final}")


# Auditing is read-only and includes the independently reviewed tool-action family.
AUDIT_ONLY_TOOL = Family(
    "",
    "b21ba9d0fe1f33b8abe9861dcb4cc4da100ec38d568aa1ddf167228e2690b36a",
    "tool", "tool-action", "LegacyToolHooks", ("LegacyToolHooks$OriginalHook",), "legacy-tool-action",
)
def audit_parts():
    roles = []
    for family, spec in FAMILIES.items():
        mod_id, module, api, artifact, nested = runtime_parts(spec)
        roles.append((family, spec, mod_id, api, artifact, nested))
    roles.append(("tool", AUDIT_ONLY_TOOL, "modporter_forge1192_legacy_tool_runtime",
                  OLD_PACKAGE + "/toolaction", {"group": "com.modporter.compat",
                  "artifact": "forge1192-legacy-tool-action"}, "META-INF/jarjar/modporter-legacy-tool-runtime.jar"))
    return roles


BLOCK_NAMES = b"com/modporter/compat/forge1192/blocknames/BlockNames"
_BLOCK = b"Lnet/minecraft/world/level/block/Block;"
_KEY = b"Lnet/minecraft/resources/ResourceLocation;"
_STRING = b"Ljava/lang/String;"
BLOCK_NAME_LINKS = {
    (b"read", b"(" + _BLOCK + b")" + _KEY),
    (b"assign", b"(" + _BLOCK + _KEY + b")" + _BLOCK),
    (b"assign", b"(" + _BLOCK + _STRING + b")" + _BLOCK),
    (b"assign", b"(" + _BLOCK + _STRING + _STRING + b")" + _BLOCK),
}


def class_owners(data, block_names=None):
    """Read CONSTANT_Class names, not coincidentally matching raw bytes or Java string literals."""
    require(len(data) >= 12 and data[:4] == bytes.fromhex("cafebabe"), "Invalid class in audited archive")
    pool_count = int.from_bytes(data[8:10],"big")
    utf8 = {}
    classes = {}
    references, types = [], {}
    i, pos = 1, 10
    sizes = {3:4,4:4,5:8,6:8,8:2,9:4,10:4,11:4,12:4,15:3,16:2,17:4,18:4,19:2,20:2}
    while i < pool_count:
        require(pos < len(data), "Truncated class constant pool")
        tag = data[pos]
        pos += 1
        if tag == 1:
            require(pos+2 <= len(data), "Truncated class UTF-8 size")
            size = int.from_bytes(data[pos:pos+2],"big")
            pos += 2
            require(pos+size <= len(data), "Truncated class UTF-8 value")
            utf8[i] = data[pos:pos+size]
            pos += size
        elif tag == 7:
            require(pos+2 <= len(data), "Truncated symbolic class owner")
            classes[i] = int.from_bytes(data[pos:pos+2],"big")
            pos += 2
        else:
            require(tag in sizes and pos+sizes[tag] <= len(data), "Unsupported class constant pool element")
            if block_names is not None and tag in (9, 10, 11, 12):
                left = int.from_bytes(data[pos:pos+2], "big")
                right = int.from_bytes(data[pos+2:pos+4], "big")
                if tag == 12:
                    types[i] = (left, right)
                else:
                    references.append((tag, left, right))
            pos += sizes[tag]
            if tag in (5,6):
                i += 1
        i += 1
    require(pos+6 <= len(data) and all(v in utf8 for v in classes.values()), "Invalid audited class-owner table")
    owner = int.from_bytes(data[pos+2:pos+4],"big")
    require(owner in classes, "Missing declaring class in audited archive")
    if block_names is not None:
        for tag, c, ref in references:
            if c not in classes or utf8[classes[c]] != BLOCK_NAMES:
                continue
            require(tag == 10 and ref in types, "Incompatible block names member reference")
            name, descriptor = types[ref]
            link = (utf8.get(name), utf8.get(descriptor))
            require(link in BLOCK_NAME_LINKS, "Unknown block names method descriptor")
            block_names.add(link)
    return utf8[classes[owner]], {utf8[index] for index in classes.values()}


def unique_json(text):
    def pairs(entries):
        out = {}
        for key, val in entries:
            require(key not in out, "Duplicate key in audited Jar-in-Jar metadata")
            out[key] = val
        return out
    return json.loads(text, object_pairs_hook=pairs)


def audit(args):
    """Validate known compatibility payloads and package ownership before a separate native launch."""
    roles = audit_parts()
    class_tokens = {family: f"{api}/{spec.primary}".encode() for family,spec,_,api,_,_ in roles}
    relevant = {}
    pak_owners = {}
    seen_mods = {}
    seen_archives = []
    findings = set()
    audited = []
    for supplied in args.consumer:
        path = physical(supplied)
        require(all(not path.samefile(prior) for prior in seen_archives), "Same consumer archive supplied twice")
        require(len(seen_archives) < 64, "Audited consumer set exceeds bounded scope")
        seen_archives.append(path)
        require(path.stat().st_size <= 256_000_000, "Outer archive exceeds audited size limit")
        initial = digest(path)
        role_seen = set()
        claims = set()
        block_names = set()
        with zipfile.ZipFile(path) as z:
            files = {}
            total = 0
            for entry in z.infolist():
                raw = entry.filename
                posix = PurePosixPath(raw)
                name = posix.as_posix()
                require(not posix.is_absolute() and ".." not in posix.parts and raw.rstrip("/") == name and
                        "\\" not in raw and ":" not in raw and name not in files,
                        "Noncanonical or duplicate audited archive entry")
                total += entry.file_size
                require(total <= 500_000_000 and not (entry.flag_bits & 1), "Oversize or encrypted audited archive")
                files[name] = entry
            def read(name,limit):
                if name not in files:
                    return None
                entry=files[name]
                require(not entry.is_dir() and entry.file_size <= limit, "Oversize tracked audit payload")
                return z.read(entry)
            mods=read(MODS,524_288)
            require(mods is not None,"Claimed consumer lacks Forge metadata")
            config=tomllib.loads(mods.decode("utf-8"))
            ids=[m["modId"] for m in config.get("mods",[])]
            require(len(ids)==1 and re.fullmatch("[a-z][a-z0-9_]{1,63}",ids[0]), "Audit expects one identified Forge mod per outer")
            mod=ids[0]
            if mod in seen_mods:
                findings.add("DUPLICATE_MOD_ID "+mod)
            seen_mods[mod]=initial
            metadata=unique_json((read(METADATA,524_288) or b'{"jars":[]}').decode("utf-8"))
            require(isinstance(metadata,dict) and isinstance(metadata.get("jars"),list), "Wrong Jar-in-Jar metadata")
            items=metadata["jars"]
            links=set()
            for item in items:
                require(isinstance(item,dict) and isinstance(item.get("path"),str),"Wrong Jar-in-Jar entry")
                name=item["path"]
                require(name not in links and name in files and not files[name].is_dir(),"Duplicate or missing nested archive member")
                links.add(name)
            for name,entry in files.items():
                if entry.is_dir() or not name.endswith(".class"):
                    continue
                v=re.fullmatch(r"META-INF/versions/[0-9]+/(.+)",name)
                real=v.group(1) if v else name
                owner, refs=class_owners(read(name,4_000_000), block_names)
                # Class-file UTF-8 encodes supplementary characters as two UTF-16 surrogate units.
                units = real[:-6].encode("utf-16-be")
                expected = b"".join(chr(int.from_bytes(units[i:i+2],"big")).encode("utf-8","surrogatepass")
                                    for i in range(0,len(units),2))
                require(owner==expected,"Class name/path mismatch in audited consumer")
                claims.update(family for family,token in class_tokens.items() if token in refs)
                package=real.rpartition("/")[0]
                if package == OLD_PACKAGE or package.startswith(OLD_PACKAGE+"/"):
                    pak_owners.setdefault(package,set()).add(mod)
                if any(package == api or package.startswith(api+"/") for _,_,_,api,_,_ in roles):
                    findings.add("EMBEDDED_PER_MOD_RUNTIME_CLASS "+mod+" "+real)
                if package == OLD_PACKAGE:
                    simple = real.rsplit("/",1)[-1].removesuffix(".class").split("$",1)[0]
                    if simple in {"LegacyOreBlock", *(spec.primary for _,spec,_,_,_,_ in roles)}:
                        findings.add("EMBEDDED_LEGACY_SPLIT_CLASS "+mod+" "+real)
            for family,spec,mod_id,api,artifact,nested in roles:
                rows=[i for i in items if i.get("identifier")==artifact or i.get("path")==nested]
                deps=[i for i in config.get("dependencies",{}).get(mod,[]) if i.get("modId")==mod_id]
                if not rows and not deps and family not in claims and nested not in files:
                    continue
                if family == "blocknames":
                    if not block_names:
                        findings.add("MISSING_BLOCK_NAMES_LINK "+mod)
                    if any(n.startswith("META-INF/versions/") and n.endswith(".class") for n in files):
                        findings.add("MULTI_RELEASE_BLOCK_NAMES "+mod)
                if len(rows)!=1 or rows[0].get("isObfuscated") is not True or rows[0] != {"identifier":artifact,"path":nested,"isObfuscated":True,
                    "version":{"range":f"[{VERSION}]","artifactVersion":VERSION}}:
                    findings.add("RUNTIME_METADATA_MISMATCH "+mod+" "+family)
                    continue
                payload=read(nested,1_048_576)
                if payload is None or sha256(payload).hexdigest()!=spec.runtime:
                    findings.add("RUNTIME_DIGEST_MISMATCH "+mod+" "+family)
                    continue
                expected={"modId":mod_id,"mandatory":True,"versionRange":f"[{VERSION}]","ordering":"AFTER","side":"BOTH"}
                if deps != [expected] or deps[0].get("mandatory") is not True:
                    findings.add("RUNTIME_DEPENDENCY_MISMATCH "+mod+" "+family)
                    continue
                role_seen.add(family)
                relevant.setdefault(family,{}).update({mod:spec.runtime})
            if claims-role_seen:
                findings.add("UNSATISFIED_RUNTIME "+mod+" "+",".join(sorted(claims-role_seen)))
        require(digest(path)==initial,"Audited consumer bytes changed during read")
        audited.append({"modId":mod,"sha256":initial,"runtimeFamilies":sorted(role_seen)})
    for package, mods in pak_owners.items():
        if len(mods)>1:
            findings.add("SPLIT_COMPATIBILITY_PACKAGE "+package+" "+",".join(sorted(mods)))
    print(json.dumps({"scope":"modporter-forge1192-known-compatibility-packaging",
                      "status":"rejected" if findings else "accepted",
                      "consumers":sorted(audited,key=lambda r:r["modId"]),
                      "verifiedFamilies":{k:relevant[k] for k in sorted(relevant)},"findings":sorted(findings)},
                      sort_keys=True,separators=(",",":")))
    if findings:
        raise SystemExit(1)


def main():
    cli = ArgumentParser(description=__doc__)
    cmd = cli.add_subparsers(dest="command", required=True)
    b = cmd.add_parser("build")
    for flag in ("java", "named-sdk", "mapping", "fart", "source", "compile-manifest", "output"):
        b.add_argument("--"+flag, type=Path, required=True)
    p = cmd.add_parser("package")
    for flag in ("consumer", "runtime", "output"):
        p.add_argument("--"+flag, type=Path, required=True)
    p.add_argument("--mod-id", required=True)
    for subparser in (b,p):
        subparser.add_argument("--family", choices=FAMILIES, default="predicate")
    a = cmd.add_parser("audit")
    a.add_argument("--consumer", type=Path, required=True, action="append")
    args = cli.parse_args()
    {"build":build,"package":package,"audit":audit}[args.command](args)


if __name__ == "__main__":
    main()
