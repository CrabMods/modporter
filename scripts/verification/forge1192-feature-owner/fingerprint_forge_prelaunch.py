"""Hash an owner-captured prepared ForgeGradle 6.0.54 execution vector; no JVM launch."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import zipfile
from managed_exact_native_evidence import _digest_file, _json, _hash


def closure(capture, roots, *, executing=False, output_target=None, output_parent=None):
    j=json.loads(capture.read_text(encoding="utf-8"))
    def demand(b,r):
        if not b: raise ValueError(r)
    def path(raw):
        p=Path(raw)
        demand(p.is_absolute() and p==Path(os.path.normpath(p)) and any(p.is_relative_to(q) for q in roots),
               "Unapproved execution path "+str(p))
        physical=p.resolve(strict=True)
        demand(any(physical.is_relative_to(q) for q in roots),"Alias escaped known roots "+str(p))
        return p,physical
    def index(raw):
        p,q=path(raw)
        if q.is_dir():
            files=[]
            for child in sorted(q.rglob("*")):
                demand(not child.is_symlink(),"Unmeasured native/source tree link")
                if child.is_file():
                    files.append((child.relative_to(q).as_posix(),_digest_file(child)))
            demand(bool(files),"Empty execution directory")
            return dict(path=str(p),physical=str(q),treeFiles=files)
        demand(q.is_file(),"Expected concrete runtime input")
        return dict(path=str(p),physical=str(q),sha256=_digest_file(q))
    def path_list(s):
        a=s.split(os.pathsep);demand(all(a),"Empty or implicit classpath slot")
        return a

    jvm=j["jvmArgs"]
    sentinel="-javaagent:"+str(capture)+".nonexistent-agent"
    if executing:
        demand(sentinel not in jvm,"Unexpected capture sentinel in real launch")
    else:
        demand(jvm.count(sentinel)==1 and not Path(sentinel.split(":",1)[1]).exists(),"Capture sentinel absent or unsafe")
        jvm=[x for x in jvm if x!=sentinel]
    app=j["appArgs"]
    demand(j["mainClass"]=="cpw.mods.bootstraplauncher.BootstrapLauncher" and
           "--server" in app and "--validate" in app and
           app[app.index("--launchTarget")+1]=="forgedatauserdev","Unsupported native Java route")
    if output_target is not None:
        demand(output_parent is not None and app.count("--output")==1,"Unclassified receiver slot")
        at=app.index("--output")+1
        target=Path(app[at])
        demand(target == output_target and target.is_absolute() and not target.exists() and target.parent.resolve(strict=True)==target.parent
                and target.parent.is_relative_to(output_parent),"Invalid, existing, or nonphysical deployment output receiver")
        app=app[:]
        app[at]="@managed-output"
    flags={}
    legacy=None
    modules=[]
    jvm_roles=[]
    repeatable={"--add-opens","--add-exports","--add-modules"}
    path2={"-p","--module-path","-cp","--class-path","--upgrade-module-path"}
    blocked=("-agentlib","-agentpath","-javaagent","-Xbootclasspath","-XX:SharedArchiveFile","--patch-module","@")
    i=0
    while i<len(jvm):
        a=jvm[i]; i+=1
        if a in path2|repeatable:
            demand(i<len(jvm),"Dangling launch option")
            b=jvm[i]; i+=1
            if a in {"-p","--module-path"}:
                demand(not modules,"Duplicate module input list")
                modules=path_list(b)
            elif a in path2:
                jvm_roles.append((a, [index(p) for p in path_list(b)]))
            else:
                flags.setdefault(a,[]).append(b)
        elif a.startswith("-DlegacyClassPath.file="):
            demand(legacy is None,"Duplicate legacy input list")
            p=path(a.split("=",1)[1])[1]
            rows=p.read_text(encoding="utf-8").splitlines()
            legacy={"manifest":index(str(p)),"ordered": [index(x) for x in rows]}
        elif a.startswith("-Djava.library.path="):
            jvm_roles.append(("native-search-path", [index(x) for x in path_list(a.split("=",1)[1])]))
        elif a.startswith(blocked) or a.split("=",1)[0] in path2:
            raise ValueError("Unknown executable-loading JVM flag "+a.split("=",1)[0].split(":",1)[0])
        elif a.startswith("-D"):
            prop=a[2:].split("=",1)[0]
            demand(prop in {"ignoreList","java.net.preferIPv6Addresses","mergeModules","file.encoding","user.country","user.language","user.variant"},
                   "Unreviewed executable-system property "+prop)
        else:
            raise ValueError("Unknown JVM argument "+a)
    demand(legacy is not None and modules and j["classpath"],"Missing native classpath role")
    env=j["classEnvironment"]
    demand(not any(v for k,v in env.items() if k!="MOD_CLASSES"),"Ambient classloader settings not admitted")
    sources=[]
    for item in path_list(env["MOD_CLASSES"]):
        n,p=item.split("%%",1)
        demand(bool(re.fullmatch("[a-z0-9_]+",n)),"Invalid named Forge class source")
        sources.append((n,index(p)))
    java=path(j["java"])[1]
    legacy_rows=legacy["ordered"]
    cp=[index(p) for p in j["classpath"]]
    module_rows=[index(p) for p in modules]
    archive_paths={r["physical"] for r in cp+module_rows+legacy_rows if "sha256" in r and r["physical"].endswith(".jar")}
    for s in archive_paths:
        with zipfile.ZipFile(s) as z:
            try:m=z.read("META-INF/MANIFEST.MF").replace(b"\r\n",b"\n").replace(b"\n ",b"")
            except KeyError:continue
            demand(not re.search(br"(?mi)^Class-Path:",m),"Unreviewed JAR Manifest Class-Path: "+Path(s).name)
    assets_path=path(app[app.index("--assetsDir")+1])[1]
    asset_id=app[app.index("--assetIndex")+1]
    demand(re.fullmatch(r"[0-9.]+",asset_id)!=None,"Invalid asset index name")
    asset_index=assets_path/"indexes"/(asset_id+".json")
    assets={e["hash"]:e["size"] for e in json.loads(asset_index.read_text())["objects"].values()}
    resolved_assets=[]
    for h,n in sorted(assets.items()):
        demand(re.fullmatch("[a-f0-9]{40}",h)!=None,"Invalid publisher asset digest")
        a=assets_path/"objects"/h[:2]/h
        _,p=path(str(a))
        with p.open('rb') as fh:
            sha1=hashlib.file_digest(fh,'sha1').hexdigest()
        demand(sha1==h and p.stat().st_size==n,"Publisher asset changed "+h)
        resolved_assets.append((h,n,_digest_file(p)))
    return dict(schema="forgegradle-owner-prelaunch-v1",java=index(str(java)),javaModules=index(str(java.parent.parent/"lib/modules")),
      javaRelease=index(str(java.parent.parent/"release")),main=j["mainClass"],workDir=str(path(j["workingDir"])[1]),
      applicationArgs=app, jvmArgs=jvm, classpath=cp,modulePath=module_rows, legacy=legacy, optionalJvmPaths=jvm_roles,
      modSources=sources,assetIndex=index(str(asset_index)),assetObjects=resolved_assets)


def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("capture",type=Path)
    a.add_argument("output",type=Path)
    a.add_argument("--root",type=Path,action="append",required=True)
    a.add_argument("--expect-sha", help="Refuse a prepared launch closure that differs from this trusted SHA-256")
    a.add_argument("--executing",action="store_true")
    a.add_argument("--output-target",type=Path)
    a.add_argument("--output-parent",type=Path)
    p=a.parse_args()
    capture=p.capture.resolve(strict=True)
    measure=closure(capture,[x.resolve(strict=True) for x in p.root],executing=p.executing,
                    output_target=p.output_target,output_parent=p.output_parent)
    b=_json(measure)+b"\n"
    if p.expect_sha is not None and _hash(b) != p.expect_sha:
        raise ValueError("Physical prepared launch closure differs from deployment pin")
    with p.output.open("xb") as f: f.write(b)
    print("PHYSICAL_PRELAUNCH_CLOSURE",len(measure["classpath"]),len(measure["modulePath"]),
      len(measure["legacy"]["ordered"]),len(measure["modSources"]),len(measure["assetObjects"]),_hash(b))


if __name__=="__main__":
    main()
