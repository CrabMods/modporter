#!/usr/bin/env python3
"""Build the explicit Forge43.5 shared client compatibility operand from reviewed source.
This does not publish, install, or embed a candidate JAR.
"""
import hashlib, io, os, subprocess, sys, tempfile, zipfile
from pathlib import Path
CLASS="com/modporter/compat/forge1192/client/LegacyClientKeyBindings.class"
CLASS_SHA="f2624119aa1ae1ac6c1fe8fde542264cf591fdb9018a4787b0eb717f4e17ce9c"
SDK="17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
FART="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
MAP="9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7"
COMMONS="d919d904486c037f8d193412da0c92e22a9fa24230b9d67a57855c5c31c7e94e"
MODS="""modLoader="lowcodefml"
loaderVersion="[1,)"
license="MIT"
[[mods]]
modId="modporter_forge1192_client_runtime"
version="0.1.0"
displayName="ModPorter Forge 1.19.2 client compatibility runtime"
displayTest="IGNORE_ALL_VERSION"
[[dependencies.modporter_forge1192_client_runtime]]
modId="forge"
mandatory=true
versionRange="[43.5.0]"
ordering="NONE"
side="BOTH"
"""
MANIFEST="Manifest-Version: 1.0\r\nAutomatic-Module-Name: modporter.forge1192.client.runtime\r\n\r\n"
def digest(x):
    return hashlib.sha256(x).hexdigest()
def file_digest(p):
    with p.open("rb") as file:return hashlib.file_digest(file,"sha256").hexdigest()
def put(z,name,data):
    i=zipfile.ZipInfo(name,(1980,1,1,0,0,0))
    i.compress_type=zipfile.ZIP_STORED
    i.create_system=0
    i.external_attr=0x20
    z.writestr(i,data)
def package(code):
    if digest(code)!=CLASS_SHA:
        raise ValueError("The exact verified SRG bridge class was not reproduced")
    out=io.BytesIO()
    with zipfile.ZipFile(out,"w") as z:
        put(z,"META-INF/MANIFEST.MF",MANIFEST)
        put(z,"META-INF/mods.toml",MODS)
        put(z,CLASS,code)
    return out.getvalue()

def build(java,sdk,fart,mapping,commons,source,out):
    if out.exists() or out.name!="modporter-forge1192-client-runtime-0.1.0.jar":
        raise ValueError("Expected the new fixed runtime artifact filename in an explicit output directory")
    if any(file_digest(path)!=pin for path,pin in [(sdk,SDK),(fart,FART),(mapping,MAP),(commons,COMMONS)]):
        raise ValueError("Unexpected compiler SDK, official mapping, renamer, or commons bytes")
    with tempfile.TemporaryDirectory(prefix="modporter-forge1192-client-producer-",dir=out.parent) as temporary:
        work=Path(temporary); classes=work/"classes"; classes.mkdir()
        subprocess.run([str(java.with_name("javac")),"--release","17","-proc:none","-cp",os.pathsep.join(map(str,(sdk,commons))),
                        "-d",str(classes),str(source)],cwd=work,check=True,timeout=90)
        named=work/"bridge-named.jar"; srg=work/"bridge-srg.jar"
        with zipfile.ZipFile(named,"w") as z:
            put(z,CLASS,(classes/CLASS).read_bytes())
        subprocess.run([str(java),"-jar",str(fart),"--input",str(named),"--output",str(srg),"--map",str(mapping),
                        "--reverse","--threads","1","--lib",str(sdk)],cwd=work,check=True,timeout=100)
        with zipfile.ZipFile(srg) as z:
            if z.namelist().count(CLASS)!=1:raise ValueError("Missing or duplicate reobfuscated bridge class")
            actual=package(z.read(CLASS))
    with out.open("xb") as p:p.write(actual)
    print("SOURCE_DERIVED_FORGE1192_CLIENT_RUNTIME",digest(actual),out)
    print("No game launcher or mods-directory install was attempted.")
if __name__=="__main__":
    if len(sys.argv)!=8:
        raise SystemExit("usage: build.py java sdk.jar FART.jar official-mapping.tsrg commons-lang3.jar bridge.java /absolute/output/modporter-forge1192-client-runtime-0.1.0.jar")
    build(*[Path(x).resolve() for x in sys.argv[1:]])
