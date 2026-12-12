"""Build a test-only 1.16.5 observer from an owner's exact offline SDK.

No installation, world launch, deobfuscation downloads or acceptance claims.
The build is separate from both the candidate project and the CLI classpath.
Python >= 3.11; caller supplies the trusted JDK8 executable digests.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT=Path(__file__).resolve().parent

def require(ok,reason):
    if not ok:
        raise ValueError(reason)

def digest(raw):
    return hashlib.sha256(raw).hexdigest()

def read_sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def pin(path,expected):
    path=path.resolve(strict=True)
    require(path.is_file() and read_sha(path)==expected, f"Unexpected dependency: {path.name}")
    return path

def read_zip(path):
    with zipfile.ZipFile(path) as jar:
        names=jar.namelist()
        require(len(names)==len(set(names)) and jar.testzip() is None,"Malformed archive")
        return {k:digest(jar.read(k)) for k in names if not k.endswith("/")}

def write(path,raw):
    with path.open("xb") as f:
        f.write(raw)
    require(path.read_bytes()==raw,"Failed output read-back")

def record(path,value):
    write(path,(json.dumps(value,indent=2,sort_keys=True)+"\n").encode())

def execute(folder,label,argv,home):
    flags=[str(a) for a in argv]
    record(folder/(label+".argv.json"),flags)
    env={k:v for k,v in os.environ.items()
         if k.upper() not in {"JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","CLASSPATH"}}
    run=subprocess.run(flags,cwd=home,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,
                       stderr=subprocess.STDOUT,env=env,timeout=180,check=False)
    write(folder/(label+".log"),run.stdout)
    record(folder/(label+".exit.json"),{"exit":run.returncode,"log":digest(run.stdout)})
    require(run.returncode==0,label+" failed; read the captured log")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    for k in ("java","javac","sdk","out"):
        parser.add_argument("--"+k,type=Path,required=True)
    for k in ("java-sha256","javac-sha256"):
        parser.add_argument("--"+k,required=True)
    ns=parser.parse_args()
    java=pin(ns.java,ns.java_sha256)
    javac=pin(ns.javac,ns.javac_sha256)
    require(java.parent==javac.parent and java!=javac,"Use one trusted JDK8 bin directory")
    sdk=ns.sdk.resolve(strict=True)
    require(sdk.is_dir(),"SDK must be a folder")
    spec=json.loads((ROOT/"sdk.json").read_bytes())
    inputs={}
    for key,sha in spec["dependencies"].items():
        require(Path(key).name==key and key not in (".",".."),"Unexpected SDK key")
        inputs[key]=pin(sdk/key,sha)
    libs=[inputs[key] for key in spec["orderedClasspath"]]
    require(set(libs)==set(inputs.values())-{inputs[spec["remapper"]],inputs[spec["mapping"]]},
            "Classpath does not match the offline SDK")
    require(libs[0].name=="client-classes.jar","Wrong target projection")
    work=ns.out.resolve()
    require(not work.exists() and work not in (sdk,ROOT) and sdk not in work.parents,"Use a fresh workspace")
    work.mkdir(parents=True,exist_ok=False)
    record(work/"inputs.json",{"sdk":read_sha(ROOT/"sdk.json"),"jdk8":{"java":read_sha(java),"javac":read_sha(javac)},
                              "builder":read_sha(Path(__file__)),"dependencies":spec["dependencies"]})
    with tempfile.TemporaryDirectory(prefix="verify1165-",dir=work) as tmp:
        root=Path(tmp)
        sources=[]
        resources={}
        for key,expected in spec["sources"].items():
            require(key in ("Placement1165.java","Item1165.java","META-INF/mods.toml","pack.mcmeta"),
                    "Unexpected observer input")
            raw=(ROOT/key).read_bytes().replace(b"\r\n",b"\n")
            require(digest(raw)==expected,"Observer source changed: "+key)
            if key.endswith(".java"):
                dest=root/key
                write(dest,raw)
                sources.append(dest)
            else:
                resources[key]=raw
        # Do not allow javac to follow sibling JARs from the launcher's Class-Path manifest.
        launcher=inputs[spec["launcher"]]
        exploded=root/"launcher-classes"
        exploded.mkdir()
        with zipfile.ZipFile(launcher) as jar:
            for name in jar.namelist():
                if not name.endswith(".class"):
                    continue
                dest=(exploded/name).resolve()
                require(exploded in dest.parents,"Bad entry in pinned launcher")
                dest.parent.mkdir(parents=True,exist_ok=True)
                write(dest,jar.read(name))
        compile_cp=[exploded if entry==launcher else entry for entry in libs]
        require(all(os.pathsep not in str(f) for f in compile_cp),"Ambiguous classpath")
        classes=root/"classes"
        classes.mkdir()
        execute(work,"javac",[javac,"-J-Xmx205m","-J-XX:+UseSerialGC","-J-XX:ActiveProcessorCount=1",
            "-J-XX:-UsePerfData","-J-Djava.io.tmpdir="+tmp,"-encoding","UTF-8","-Xlint:all","-Werror",
            "-proc:none","-classpath",os.pathsep.join(map(str,compile_cp)),"-d",classes,*sources],root)
        for cls in classes.rglob("*.class"):
            resources[cls.relative_to(classes).as_posix()]=cls.read_bytes()
        require({k:digest(v) for k,v in resources.items()}==spec["namedEntries"],
                "JDK8 output differs from the reviewed named observer")
        src=root/"probe-mcp.jar"
        dst=root/"probe.jar"
        with zipfile.ZipFile(src,"x") as z:
            for key,raw in sorted(resources.items()):
                entry=zipfile.ZipInfo(key,(1980,1,1,0,0,0))
                entry.external_attr=0o100644<<16
                z.writestr(entry,raw,zipfile.ZIP_DEFLATED)
        require(read_zip(src)==spec["namedEntries"],"Source JAR mismatch")
        command=[java,"-Xmx210m","-XX:ActiveProcessorCount=1","-XX:+UseSerialGC","-XX:-UsePerfData",
                 "-Djava.io.tmpdir="+tmp,"-jar",inputs[spec["remapper"]],"--input",src,"--output",dst,
                 "--map",inputs[spec["mapping"]],"--reverse","--threads","1"]
        for lib in libs:
            command.extend(("--lib",lib))
        execute(work,"rename",command,root)
        require(read_zip(dst)==spec["productionEntries"],"Unexpected SRG class or resource")
        for key,sha in spec["dependencies"].items():
            pin(inputs[key],sha)
        pin(java,ns.java_sha256)
        pin(javac,ns.javac_sha256)
        artifact=work/"modporter1165observation.jar"
        write(artifact,dst.read_bytes())
        receipt={"name":artifact.name,"sha256":read_sha(artifact),"entries":read_zip(artifact),
                 "mod":"modporter1165observation","scope":"compiled test observer only","gameStarted":False}
        record(work/"observer.json",receipt)
        print(receipt["sha256"],artifact)

if __name__=="__main__":
    main()
