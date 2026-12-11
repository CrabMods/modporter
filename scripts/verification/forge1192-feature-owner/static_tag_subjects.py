"""Owner-side materialization for compiler-checked stages; never import reported outcomes."""
from dataclasses import dataclass
from pathlib import Path
import re

from deployment_native_issuer import Workspace
from managed_exact_native_evidence import _digest_file, _hash, _require


@dataclass(frozen=True)
class TagSubject:
    admission: Workspace
    binary: str
    tag_paths: dict
    modern: tuple
    target: tuple
    java: Path

    def source_entry(self):
        return "src/main/java/" + self.binary.replace(".","/") + ".java"


def read_stage(source, owned_stage, label):
    """Read a stage produced in the current owner run, not a user-provided descriptor."""
    rows=(owned_stage/"UNSIGNED-STATIC-TAGS.tsv").read_text(encoding="utf-8").splitlines()
    _require(rows and rows.pop(0)=="schema\tmodporter-unsigned-static-tags-stage-v1", "Not a typed owner stage")
    roles={}
    paths={}
    modern=[]
    target=[]
    namespace=re.compile(r"[a-z0-9_.-]+")
    location=re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
    digest=re.compile(r"[a-f0-9]{64}")
    for entry in rows:
        r,*v=entry.split("\t")
        if r in {"source","target","runtime","compiler","class"}:
            _require(len(v)==1 and r not in roles,"Duplicate/invalid stage descriptor")
            roles[r]=v[0]
        elif r in {"modern","target-sdk"}:
            _require(len(v)==2 and digest.fullmatch(v[0]) and _digest_file(Path(v[1]))==v[0],"Changed typed compiler input")
            (modern if r=="modern" else target).append((Path(v[1]),v[0]))
        elif r=="tag":
            _require(len(v)==3 and v[0] not in paths and location.fullmatch(v[1]) and v[1].startswith("minecraft:")
                     and (v[2]=="-" or location.fullmatch(v[2])),"Unverified stage tag")
            file=Path(v[0])
            _require(file.as_posix()==v[0] and not file.is_absolute() and ".." not in file.parts and "." not in file.parts
                     and len(file.parts)>=5 and file.parts[0]=="data" and namespace.fullmatch(file.parts[1])
                     and file.parts[2]=="tags" and file.parts[3] in {"block_entity_type","enchantment"} and file.suffix==".json",
                     "Unsupported tag output location")
            value=[v[1]]
            if v[2]!="-": value.append({"id":v[2],"required":False})
            paths[v[0]]={"values":value}
        else:
            raise ValueError("Unknown static-tag descriptor record " + r)
    _require(set(roles)=={"source","target","runtime","compiler","class"} and paths
             and len(modern)==7 and len(target)==6,"Incomplete typed deployment stage")
    binary=roles["class"]
    _require(re.fullmatch(r"[A-Za-z0-9_$]+(?:\.[A-Za-z0-9_$]+)+",binary) is not None,"No qualified provider class")
    join=lambda groups:_hash("".join(f"{len(g)}\n"+"".join(d+"\n" for _,d in g) for g in groups).encode("ascii"))
    _require(roles["compiler"]==join((modern,target)),"Ordered stage compiler digest changed")
    def fingerprint(root):
        entries={p.relative_to(root).as_posix():_digest_file(p) for p in root.rglob("*") if p.is_file()}
        return _hash("".join(f"{k}\t{d}\n" for k,d in sorted(entries.items())).encode("ascii"))
    tree=owned_stage/"unsigned-build-input"
    _require(roles["source"]==fingerprint(source) and roles["target"]==fingerprint(tree),
             "Owner stage no longer matches physical source inventories")
    return TagSubject(Workspace(label,roles["source"],roles["target"],roles["compiler"],roles["runtime"]),
                      binary,paths,tuple(modern),tuple(target),tree.joinpath("src/main/java",*binary.split(".")).with_suffix(".java"))


def materialize(subjects, project, template):
    _require(1<=len(subjects)<=2,"A run admits one or two independently staged static providers")
    generation={}
    providers=[]
    seen_roles=set()
    tree=project/"src/main/java"
    for i,s in enumerate(subjects):
        roles = {k.split("/")[3] for k in s.tag_paths}
        _require(len(roles)==1 and not seen_roles.intersection(roles),"Duplicate/dynamic native tag provider role")
        seen_roles.update(roles)
        _require(not generation.keys() & s.tag_paths.keys(),"Conflicting tag provider outputs")
        generation.update(s.tag_paths)
        pkg,name=s.binary.rsplit(".",1)
        _require(pkg!="org.modporter.owned.statictag" and not pkg.startswith(("java.","net.minecraft.","net.minecraftforge.")),
                 "Provider source shadows a protected/loader package")
        original=tree.joinpath(*pkg.split("."),name+".java")
        original.parent.mkdir(parents=True,exist_ok=True)
        with original.open("xb") as f:f.write(s.java.read_bytes())
        bridge="ModPorterOwnerStaticTagBridge"+str(i)
        providers.append(pkg+"."+bridge+".register(e);")
        with (original.parent/(bridge+".java")).open("x",encoding="ascii") as f:
            f.write(f"package {pkg};\npublic final class {bridge} {{ public static void register(net.minecraftforge.data.event.GatherDataEvent e) {{ {name}.register(e); }} }}\n")
    launch=tree/"org/modporter/owned/statictag/Loader.java"
    launch.parent.mkdir(parents=True)
    launch.write_text("""package org.modporter.owned.statictag;
@net.minecraftforge.fml.common.Mod("modporter_static_tags_owner_probe")
public final class Loader {
    public Loader() {
        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(Loader::gather);
    }
    private static void gather(net.minecraftforge.data.event.GatherDataEvent e) {
        if (!e.includeServer() || !e.validate() || e.getExistingFileHelper() == null || !e.getExistingFileHelper().isEnabled())
            throw new IllegalStateException("Missing validated native static-tag environment");
        %s
        System.out.println("MODPORTER_OWNER_STATIC_TAGS_REGISTERED");
    }
}
""" % "\n        ".join(providers),encoding="ascii")
    for filename in ("build.gradle","settings.gradle"):
        (project/filename).write_bytes((template/filename).read_bytes())
    resources=project/"src/main/resources/META-INF"
    resources.mkdir(parents=True)
    (resources/"mods.toml").write_bytes((template/"mods.toml").read_bytes())
    return generation
