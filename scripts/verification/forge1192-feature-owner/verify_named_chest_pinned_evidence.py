"""Verify a deployment-pinned historical native named-chest lane; never issue or launch.

Keep this sibling of managed_exact_native_evidence.py. An input project cannot
choose the owner pin. Passing this command does not grant an Apply or a native
reuse receipt: that still needs a managed registered before/after observation.
"""
import gzip
import hashlib
import io
import json
import os
import re
import stat
import struct
import sys
import zipfile
from pathlib import Path

from managed_exact_native_evidence import _digest_file, _owned_directory, _physical, _read_regular, _require

PIN_SCHEMA = "modporter-owner-named-chest-history-v1"
HEX = re.compile(r"[a-f0-9]{64}")
ASSET = re.compile(r"data/[a-z0-9_.-]+/loot_tables/chests/[a-z0-9_./-]+\.json")
MARKER = b"NATIVE_SCOPED_NAMED_LOOT_WORLD_SEQUENCE_READY"


def sha(val):
    return hashlib.sha256(val).hexdigest()


def pin(path, source, archive):
    path = _physical(path)
    parent = _owned_directory(path.parent)
    st = path.lstat()
    _require(stat.S_IMODE(parent.stat().st_mode) == 0o700
             and st.st_uid == os.geteuid() and stat.S_IMODE(st.st_mode) == 0o600
             and not path.is_relative_to(source) and not path.is_relative_to(archive),
             "Expected a separately selected 0600 deployment pin outside both source and observation")
    data = _read_regular(path, 2048).decode("ascii")
    records = [line.split("\t") for line in data.splitlines()]
    _require(len(records) == 3 and records[0] == ["schema", PIN_SCHEMA]
             and len(records[1]) == len(records[2]) == 2
             and records[1][0] == "manifest" and HEX.fullmatch(records[1][1])
             and records[2][0] == "root-asset" and ASSET.fullmatch(records[2][1])
             and not {".", ".."} & set(records[2][1].split("/")),
             "Unrecognized deployment named-chest history pin")
    return records[1][1], records[2][1]


def get_manifest(path, digest):
    raw = _read_regular(path, 65_536)
    _require(sha(raw) == digest, "Native history manifest differs from the deployment pin")
    result = {}
    for line in raw.decode("ascii").splitlines():
        hash_, relative = line.split("  ", 1)
        _require(HEX.fullmatch(hash_) and re.fullmatch(r"chest-native-final/[a-zA-Z0-9_.\-/]+",relative)
          and not {"", ".", ".."} & set(relative.split("/")) and relative not in result,
          "Unexpected/duplicate archived native role")
        result[relative] = hash_
    return result


def scope_nbt(raw, key, expected_version):
    stream = io.BytesIO(gzip.decompress(raw))
    def read(n):
        data=stream.read(n)
        _require(len(data)==n,"Truncated native saved-data NBT")
        return data
    def val(fmt):return struct.unpack(">"+fmt,read(struct.calcsize(fmt)))[0]
    def string():return read(val("H")).decode("utf8")
    def payload(kind):
        if kind==3:return val("i")
        if kind==10:
            result={}
            while (child:=val("B")):
                name=string()
                _require(name not in result,"Duplicate native compound key")
                result[name]=payload(child)
            return result
        if kind==12:
            _require(val("i")==2,"Not a native two-word sequence")
            return [val("q"),val("q")]
        raise ValueError(f"Unexpected native tag {kind}")
    _require(val("B")==10 and string()=="","Unexpected saved-data root")
    root=payload(10)
    _require(stream.read(1)==b"" and set(root)=={"DataVersion","data"} and root["DataVersion"]==expected_version
             and set(root["data"])=={key} and set(root["data"][key])=={"source"},
             "Unexpected version, wrong RNG root, or nested RNG consumed")
    return root["data"]


def verify(archive, owner, source):
    archive=_owned_directory(archive); source=_physical(source)
    expected, asset=pin(owner, source, archive)
    manifest=get_manifest(archive/"CHEST-NATIVE-FINAL-SHA256SUMS",expected)
    # Reverify the actual archived bytes, never treat a self-reported phase JSON as authority.
    for rel,digest in manifest.items():
        _require(_digest_file(archive/rel)==digest,"Archived native role changed: "+rel)
    def role(suffix, limit):
        rel="chest-native-final/"+suffix
        data=_read_regular(archive/rel,limit)
        _require(rel in manifest and sha(data)==manifest[rel],"Missing or changed named-chest native role")
        return data
    rejected=role("pack-negative/first.raw.log",131_072)
    _require(b"Reviewed resource selected a different pack" in rejected and MARKER not in rejected,
             "The observed independent wrong-pack refusal is absent")
    observations={}
    authored=None
    for platform,version in (("modern",3465),("target",3120)):
        jar=role(platform+"/probe.jar",4_194_304)
        prep=json.loads(role(platform+"/prep.json",131_072))
        _require(prep["mode"]==platform and prep["jar"]==sha(jar),"Wrong prepared native executable")
        with zipfile.ZipFile(io.BytesIO(jar)) as z:
            _require(z.namelist().count(asset)==1,"Reviewed root asset not unique in executable")
            current=z.read(asset)
        _require(prep["root"]==sha(current),"Prepared native executable root asset proof changed")
        if authored is None: authored=current
        else: _require(authored==current,"Authored root asset differs between executable subjects")
        key=json.loads(current)["random_sequence"]
        for stage in ("first","reopen"):
            part=platform+"/"+stage
            receipt=json.loads(role(part+".receipt.json",4096))
            raw=role(part+".raw.log",131_072)
            rows=role(part+".rows",32768)
            state=role(part+".dat",32768)
            _require(receipt["exit"]==0 and receipt["jar"]==sha(jar) and receipt["raw"]==sha(raw)
             and receipt["rows"]==sha(rows) and receipt["saved"]==sha(state)
             and raw.count(MARKER)==1 and b"All dimensions are saved" in raw,
             "The recorded genuine native process or observed files did not complete")
            errs=[line for line in raw.splitlines() if re.search(br"/(?:ERROR|FATAL)\]",line)]
            expected_auth=(platform=="modern" and len(errs)==1 and b"[Yggdrasil Key Fetcher/ERROR]" in errs[0]
                            and b"UnknownHostException: api.minecraftservices.com" in raw)
            _require(bool(errs)==receipt["externalAuthError"] and (not errs or expected_auth),
                     "Wrong or unapproved native launch failure")
            observations[(platform,stage)]=(rows,scope_nbt(state,key,version))
    for stage in ("first","reopen"):
        _require(observations[("modern",stage)]==observations[("target",stage)],
                 "Native stage paths do not produce the same slots and RNG state")
    a,b=(observations[("modern",stage)] for stage in ("first","reopen"))
    _require(a[1]!=b[1] and len(a[0].splitlines())==len(b[0].splitlines())==6
              and a[0].splitlines()[0]==b[0].splitlines()[0] and a[0].splitlines()[1:]!=b[0].splitlines()[1:],
             "No explicit seed parity and named continuation")
    return dict(scope="historical named-chest native evidence only",authorityManifest=expected,
                authoredAssetSha256=sha(authored),first=sha(a[0]),reopen=sha(b[0]),
                freshNativeRun=False,issuesApplyReceipt=False)


if __name__=="__main__":
    _require(len(sys.argv)==4,"usage: verify_named_chest_pinned_evidence.py ARCHIVE OWNER_PIN SOURCE")
    print(json.dumps(verify(*map(Path,sys.argv[1:])),sort_keys=True))
