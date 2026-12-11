"""Narrow output/native verifier adapter; not a Forge CLI entry point or strict whole-mod gate."""
import gzip
import json
from pathlib import Path
import re
import zipfile
import io

from managed_exact_native_evidence import Outcome, _digest_file, _hash, _json, _physical, _read_regular, _require

MARKER=b"NATIVE_DUAL_FEATURE_RUNTIME_TWO_REAL_DATA_PROVIDERS_PASS"
PHASE="stock Forge 43.5 FML after stock Bootstrap and ServerModLoader.load, returned before auth and level setup"


def forge_feature_verifier(*, expected_arguments, consumers, runtime_coordinate, expected_outputs, native_module_id):
    """Owner registers all values before a run. No workspace lives in this configuration path."""
    expected_arguments=tuple(expected_arguments)
    consumers=tuple(consumers)
    expected_outputs=tuple((logical,dict(expected_files)) for logical,expected_files in expected_outputs)
    _require(len(consumers)==len(expected_outputs)==2,"Missing the managed consumer/output contract")

    _require(all(not Path(x[0]).is_absolute() and '..' not in Path(x[0]).parts for x in consumers) and
             all(re.fullmatch("[a-z0-9_.-]+",x[0]) and x[0] not in {".",".."} for x in expected_outputs) and
             re.fullmatch("[a-z0-9_]+",native_module_id),"Invalid owner-managed fixture namespace")
    def check(directory, measured):
        directory=_physical(directory)
        _require(measured.route=="forge1201-forge1192" and measured.lane=="pre-world-feature-datagen",
                 "Native scope is not Forge feature datagen")
        work=_physical(directory/"work")
        run_record=_physical(directory/"native.receipt.json")
        receipt=json.loads(_read_regular(run_record,8192))
        _require(receipt["phase"]==PHASE and receipt["exit"]==0,"Not a completed real Forge 43.5 scoped lane")
        launch=json.loads(_read_regular(directory/"command.json",8192))
        _require(isinstance(launch,list) and tuple(launch)==expected_arguments,"Actual Forge launcher command changed")
        with gzip.GzipFile(fileobj=io.BytesIO(_read_regular(directory/"native.raw.gz",262144))) as compressed:
            raw=compressed.read(524289)
        _require(len(raw)<=524288 and _hash(raw)==receipt["rawSha256"],"Native stdout changed")
        complete=MARKER+b" "+native_module_id.encode("ascii")
        _require(raw.count(complete)==1 and raw.count(b"Found 1 dependencies adding them to mods collection")==1,
                 "Missing native shared-module proof")
        _require(not re.search(br"Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]",raw) and
                 b"Exception in thread" not in raw,"Forge actual process did not cleanly stop at the approved phase")
        _require(not list(work.glob("*/region/*.mca")),"Unexpected world written in pre-world scope")
        group,artifact,version=runtime_coordinate
        normalized=[]
        for slot,(consumer,folder) in enumerate(zip(consumers,expected_outputs)):
            relative,role_key=consumer
            jar=_physical(work/relative)
            artifact_roles=dict(measured.artifact_roles)
            _require(_digest_file(jar)==artifact_roles[role_key],"Stock run did not use the exact measured consumer binary")
            with zipfile.ZipFile(jar) as outer:
                names=outer.namelist()
                _require(len(names)==len(set(names)) and outer.testzip() is None,"Invalid native outer ZIP")
                rows=json.loads(outer.read("META-INF/jarjar/metadata.json"))["jars"]
                hits=[x for x in rows if x["identifier"]=={"group":group,"artifact":artifact}]
                _require(len(hits)==1,"Native consumer lacks one canonical shared runtime")
                dep=hits[0]
                _require(dep.get("isObfuscated") is True and dep["version"]=={"range":"["+version+"]","artifactVersion":version}
                         and _hash(outer.read(dep["path"]))==measured.runtime,"Incorrect nested native artifact or byte identity")
            logical,expected=folder
            data=_physical(work/logical/"data")
            observed={}
            def without_duplicates(pairs):
                result={}
                for k,v in pairs:
                    _require(k not in result,"Duplicate generated JSON member")
                    result[k]=v
                return result
            for source in data.rglob("*.json"):
                source=_physical(source)
                key=source.relative_to(data).as_posix()
                _require(key in expected,"Unapproved generated Forge feature path")
                desired=expected[key]
                actual=_read_regular(source,65536)
                if isinstance(desired,str):
                    _require(_hash(actual)==desired,"Actual Forge JSON bytes differ from the approved scope")
                else:
                    _require(_json(json.loads(actual,object_pairs_hook=without_duplicates))==_json(desired),
                             "Actual native Forge codec JSON differs from the approved value")
                observed[key]=_hash(actual)
            _require(set(observed)==set(expected),"Actual Forge generated feature paths differ from the approved scope")
            normalized.append((slot,observed))
        return Outcome(run_record,_hash(raw),_hash(_json(normalized)))

    return check
