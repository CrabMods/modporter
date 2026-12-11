#!/usr/bin/env python3
"""Read-only preflight for an explicitly selected Forge shared-runtime install set.

Forge Jar-in-Jar resolves versions, not byte identity. This verifies exact packaged
runtime operands before launching the supplied candidate set. It does not discover
mods directories or guarantee properties of JARs omitted from that set.
"""
import hashlib
import io
import json
import re
import sys
import zipfile
from pathlib import Path, PurePosixPath

METADATA="META-INF/jarjar/metadata.json"
MAX_MOD_BYTES=240_000_000
MAX_NESTED_BYTES=8_000_000
MAX_META_BYTES=1_000_000
MAX_ARCHIVE_ENTRIES=50_000

def sha(b):
    return hashlib.sha256(b).hexdigest()

def physical(text):
    p=Path(text)
    if not p.is_absolute() or p!=p.resolve(strict=True) or not p.is_file():
        raise ValueError(f"not a canonical explicit artifact: {text}")
    return p

def read_exact(path,max_size,expected):
    with path.open("rb") as f:
        b=f.read(max_size+1)
    if len(b)>max_size or sha(b)!=expected:
        raise ValueError(f"private candidate artifact changed or oversized: {path.name}")
    return b

def safe_object(pairs):
    out={}
    for key,value in pairs:
        if key in out:
            raise ValueError("ambiguous duplicate object key in JarJar metadata")
        out[key]=value
    return out

def zip_index(z):
    entries=z.infolist()
    if len(entries)>MAX_ARCHIVE_ENTRIES:
        raise ValueError("oversized candidate archive entry list")
    names={}
    for row in entries:
        if row.filename in names:
            raise ValueError(f"duplicate candidate archive entry: {row.filename}")
        names[row.filename]=row
    return names

def read_entry(z,index,name,budget):
    item=index.get(name)
    if item is None or item.is_dir() or not 0<=item.file_size<=budget:
        raise ValueError(f"missing or oversized required artifact entry: {name}")
    with z.open(item) as f:
        b=f.read(budget+1)
    if len(b)!=item.file_size:
        raise ValueError(f"unexpected actual archive entry size: {name}")
    return b

def declared_path(text):
    if not isinstance(text,str) or not text.startswith("META-INF/jarjar/") or "\\" in text:
        raise ValueError("unapproved runtime metadata entry path")
    path=PurePosixPath(text)
    if path.as_posix()!=text or path.is_absolute() or ".." in path.parts or path.suffix!=".jar":
        raise ValueError("unapproved runtime metadata entry path")
    return text

def verify_nested(b,label,group,artifact,version,runtime_sha):
    with zipfile.ZipFile(io.BytesIO(b)) as z:
        entries=zip_index(z)
        meta=json.loads(read_entry(z,entries,METADATA,MAX_META_BYTES),object_pairs_hook=safe_object)
        owners=[row for row in meta["jars"] if row["identifier"]=={"group":group,"artifact":artifact}]
        if len(owners)!=1:
            raise ValueError(f"expected exactly one approved shared runtime coordinate in {label}")
        owner=owners[0]
        if owner.get("isObfuscated") is not True or owner["version"]!={"range":f"[{version}]","artifactVersion":version}:
            raise ValueError(f"incompatible or nonexact runtime version in {label}")
        nested=read_entry(z,entries,declared_path(owner["path"]),MAX_NESTED_BYTES)
        if sha(nested)!=runtime_sha:
            raise ValueError(f"shared runtime byte conflict for {group}:{artifact}:{version} in {label}")

def verify(records,gav,version,runtime_sha):
    if len(records)==0 or len(records)>64 or any(not re.fullmatch("[a-f0-9]{64}",x) for x in [runtime_sha,*[h for h,p in records]]):
        raise ValueError("missing reviewed expected digest for at least one explicit artifact")
    group,artifact=gav.split(":")
    if not all(re.fullmatch("[a-z][a-z0-9_.-]*",x) for x in (group,artifact)):
        raise ValueError("invalid runtime coordinate")
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+",version):
        raise ValueError("invalid exact runtime version")
    artifact_digests=set()
    identities=set()
    checked=[]
    for supplied_sha,text in records:
        p=physical(text)
        identity=(p.stat().st_dev,p.stat().st_ino)
        if identity in identities or supplied_sha in artifact_digests:
            raise ValueError("the explicit candidate set repeats the same physical artifact")
        identities.add(identity)
        artifact_digests.add(supplied_sha)
        b=read_exact(p,MAX_MOD_BYTES,supplied_sha)
        verify_nested(b,p.name,group,artifact,version,runtime_sha)
        if (p.stat().st_dev,p.stat().st_ino)!=identity:
            raise ValueError(f"candidate artifact path changed while inspected: {p.name}")
        checked.append({"name":p.name,"outerSha256":supplied_sha,"runtimeSha256":runtime_sha})
    return {"coordinate":gav,"version":version,"candidates":checked,"scope":"explicit prepared set only"}

if __name__=="__main__":
    if len(sys.argv)<6 or (len(sys.argv)-4)%2:
        raise SystemExit("usage: preflight.py group:artifact exact-version runtime-SHA256 outer-SHA256 absolute-outer-JAR [more pairs]")
    try:
        print(json.dumps(verify(list(zip(sys.argv[4::2],sys.argv[5::2])),*sys.argv[1:4]),sort_keys=True))
    except (ValueError,KeyError,TypeError,OSError,zipfile.BadZipFile) as error:
        raise SystemExit(str(error))
