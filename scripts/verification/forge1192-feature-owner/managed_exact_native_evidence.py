"""Route-neutral scoped runtime evidence store used inside a trusted runner.

Mode/owner validation is not an isolation boundary against arbitrary code with the
same UID. The separately configured owner must keep untrusted build processes out of
this directory (or use a separate authority process/signature). A per-project manifest
cannot choose the store, approval policy, verifier implementation, or launch command.
"""
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import tempfile


SCHEMA="modporter-managed-exact-native-evidence-v1"
HEX=re.compile("[a-f0-9]{64}")
ID=re.compile("[a-z0-9][a-z0-9_.+-]{0,95}")


def _require(good,reason):
    if not good:
        raise ValueError(reason)


def _json(value):
    return json.dumps(value,ensure_ascii=True,sort_keys=True,separators=(",",":")).encode("ascii")


def _hash(value):
    return hashlib.sha256(value).hexdigest()


def _physical(path):
    path=Path(path)
    _require(path.is_absolute() and path.resolve(strict=True)==path,"Expected a physical absolute authority/input path")
    return path


def _read_regular(path, limit):
    path=_physical(path)
    st=path.lstat()
    _require(stat.S_ISREG(st.st_mode) and 0<st.st_size<=limit,"Expected a bounded regular receipt")
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW)
    try:
        actual=os.fstat(fd)
        _require((st.st_dev,st.st_ino)==(actual.st_dev,actual.st_ino),"Receipt changed while opening")
        with os.fdopen(fd,"rb",closefd=False) as source:
            data=source.read(limit+1)
        _require(len(data)<=limit,"Oversize receipt")
        return data
    finally:
        os.close(fd)


def _digest_file(path):
    path=_physical(path)
    st=path.lstat()
    _require(stat.S_ISREG(st.st_mode),"Nonregular measured native file")
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW)
    try:
        before=os.fstat(fd)
        _require((st.st_dev,st.st_ino)==(before.st_dev,before.st_ino),"Input changed while opening")
        with os.fdopen(fd,"rb",closefd=False) as handle:
            digest=hashlib.file_digest(handle,"sha256").hexdigest()
        after=os.fstat(fd)
        _require((before.st_size,before.st_ctime_ns,before.st_mtime_ns)==(after.st_size,after.st_ctime_ns,after.st_mtime_ns),
                 "Measured file changed while reading")
        return digest
    finally:
        os.close(fd)


def _owned_directory(path):
    path=_physical(path)
    st=path.lstat()
    _require(stat.S_ISDIR(st.st_mode) and st.st_uid==os.geteuid() and not (st.st_mode&0o077),
             "Managed evidence directory is not private and owned")
    return path


def _entries(rows):
    _require(isinstance(rows,(tuple,list)) and all(isinstance(x,(tuple,list)) and len(x)==2 for x in rows),
             "Invalid ordered native roles")
    keys=set()
    for key,digest in rows:
        _require(ID.fullmatch(key) and key not in keys and HEX.fullmatch(digest),"Invalid/duplicate native identity role")
        keys.add(key)
    return [[k,v] for k,v in rows]


@dataclass(frozen=True)
class MeasuredRun:
    """Built by a registered runner from actual reviewed inputs, not deserialized from a workspace."""
    route:str
    lane:str
    original_source:str
    staged_source:str
    sdk:str
    runtime:str
    # Includes the exact outer JAR byte hashes in launch/load order, not merely ZIP payload equivalence.
    artifact_roles:tuple
    # Installer, approved launcher, fixture/harness, immutable test input and verifier.
    tool_and_input_roles:tuple
    # Normalized environment/runtime arguments managed by the route (no injected argv/env from input).
    environment_sha:str

    def canonical(self):
        _require(ID.fullmatch(self.route) and ID.fullmatch(self.lane),"Invalid route or native lane")
        for v in (self.original_source,self.staged_source,self.sdk,self.runtime,self.environment_sha):
            _require(HEX.fullmatch(v),"Invalid compiler, runtime or environment identity")
        return dict(route=self.route,lane=self.lane,original=self.original_source,staged=self.staged_source,
                    sdk=self.sdk,runtime=self.runtime,artifacts=_entries(self.artifact_roles),
                    managedToolsAndInputs=_entries(self.tool_and_input_roles),environment=self.environment_sha)


@dataclass(frozen=True)
class Outcome:
    """Returned by a registered verifier after inspecting actual artifacts and native outcomes."""
    native_receipt:Path
    raw_stdout_sha:str
    output_manifest_sha:str


@dataclass(frozen=True)
class VerifiedReuse:
    root:Path
    fingerprint:str
    receipt_sha:str
    raw_stdout_sha:str
    output_manifest_sha:str


@dataclass(frozen=True)
class OwnerAdmission:
    owned_store:Path
    route:str
    lane:str
    # These callables are supplied by the managed route, not looked up from input data.
    measure:object=field(repr=False)
    verify_bound_lane:object=field(repr=False)
    launch:object=field(repr=False)

    def __post_init__(self):
        _owned_directory(self.owned_store)
        _require(ID.fullmatch(self.route) and ID.fullmatch(self.lane)
                 and callable(self.measure) and callable(self.verify_bound_lane) and callable(self.launch),"Missing managed native authority")


class ManagedNativeEvidence:
    """A local capability; callers cannot obtain a hit from a fresh receipt claiming hashes."""
    def __init__(self, authority):
        _require(isinstance(authority,OwnerAdmission),"Missing deployment approval")
        self._admission=authority

    def _measure(self):
        measured=self._admission.measure()
        _require(isinstance(measured,MeasuredRun) and measured.route==self._admission.route and measured.lane==self._admission.lane,
                 "Route-managed measurement does not match approval")
        return measured, _hash(_json(measured.canonical()))

    def _bound(self,directory,measured,fingerprint):
        a=self._admission
        store=_owned_directory(a.owned_store)
        directory=_owned_directory(directory)
        _require(directory.parent==store and directory.name.startswith(a.lane+"-"),"Evidence is outside the approved route-owned store")
        verdict=a.verify_bound_lane(directory,measured)
        _require(isinstance(verdict,Outcome) and HEX.fullmatch(verdict.raw_stdout_sha) and HEX.fullmatch(verdict.output_manifest_sha),
                 "The managed scope did not return an audited pass")
        native=_physical(verdict.native_receipt)
        _require(native.parent==directory,"Native receipt escaped the managed observation")
        return dict(schema=SCHEMA,fingerprint=fingerprint,route=measured.route,lane=measured.lane,
                    receiptSha256=_digest_file(native),rawSha256=verdict.raw_stdout_sha,outputsSha256=verdict.output_manifest_sha)

    def run_and_remember(self):
        """Run a registered native callback in a new private path; failed runs never gain a reuse binding."""
        measured,fingerprint=self._measure()
        root=_owned_directory(self._admission.owned_store)
        observation=Path(tempfile.mkdtemp(prefix=self._admission.lane+"-",dir=root))
        self._admission.launch(observation,measured)
        after,post=self._measure()
        _require(post==fingerprint and after==measured,"Managed inputs changed while the lane ran")
        binding=self._bound(observation,measured,fingerprint)
        candidate=observation/"exact-native-binding.json"
        fd=os.open(candidate,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
        with os.fdopen(fd,"wb") as out:
            out.write(_json(binding)+b"\n")
        return self._result(observation,binding)

    def find(self):
        """Fresh input measurement and substantive route verifier are mandatory for a hit."""
        measured,fingerprint=self._measure()
        root=_owned_directory(self._admission.owned_store)
        for p in sorted(root.glob(self._admission.lane+"-*"),reverse=True):
            try:
                _owned_directory(p)
                content=_read_regular(p/"exact-native-binding.json",8192)
                binding=json.loads(content)
                if not isinstance(binding,dict) or binding.get("fingerprint")!=fingerprint:
                    continue
                current=self._bound(p,measured,fingerprint)
                if content!=_json(current)+b"\n":
                    continue
                after,post=self._measure()
                if post!=fingerprint or after!=measured:
                    return None
                return self._result(p,current)
            except (OSError,ValueError,TypeError,KeyError):
                continue
        return None

    @staticmethod
    def _result(p,row):
        return VerifiedReuse(p,row["fingerprint"],row["receiptSha256"],row["rawSha256"],row["outputsSha256"])
