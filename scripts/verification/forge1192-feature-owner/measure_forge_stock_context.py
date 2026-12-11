"""Measure the configured stock runtime dependency closure, not an operator's JSON fingerprint."""
import os
from pathlib import Path
import platform
import stat

from managed_exact_native_evidence import MeasuredRun, _digest_file, _hash, _json, _physical, _require

_RUNTIME_ENV=("JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","JAVA_OPTS","PATH","CLASSPATH","LD_LIBRARY_PATH","LD_PRELOAD","TZ","LANG","LC_ALL")


def _measured_tree(root, *, jdk_legal_links=False):
    root=_physical(root)
    _require(root.is_dir(),"Missing measured runtime input directory")
    env={}
    for parent,folders,files in os.walk(root,followlinks=False):
        p=_physical(Path(parent))
        for x in sorted(folders):
            _require(stat.S_ISDIR(_physical(p/x).lstat().st_mode),"Nonphysical measured runtime directory")
        for x in sorted(files):
            name=p/x
            rel=name.relative_to(root)
            if jdk_legal_links and rel.parts[0]=="legal" and name.is_symlink():
                dest=name.resolve(strict=True)
                link=os.readlink(name)
                _require(not Path(link).is_absolute() and dest.is_relative_to(root/"legal"),"JDK legal record points outside its own legal tree")
                env[rel.as_posix()]={"declaredLink":link,"exactCanonicalTarget":_digest_file(dest)}
            else:
                env[rel.as_posix()]=_digest_file(name)
    _require(env,"Empty stock dependency closure")
    return _hash(_json(env))


def measure_stock_scope(*, route, lane, original_files, staged_files, target_sdk, runtime,
                        executable_artifacts, java_home, stock_install, managed_verifier_files, approved_argv):
    """All paths/argv come from the route-owned admission, not an untrusted workspace or report."""
    def inputs(tagged):
        return tuple((role,_digest_file(p)) for role,p in tagged)

    java_home=_physical(java_home)
    stock_install=_physical(stock_install)
    exe=java_home/"bin/java"
    argv=tuple(approved_argv)
    _require(argv and Path(argv[0])==exe,"Native command uses an unapproved Java executable")
    _require(tuple(x for x in argv if isinstance(x,str))==argv,"Noncanonical JVM arguments")
    expected_argfiles=[Path(x[1:]) for x in argv if x.startswith("@")]
    _require(len(expected_argfiles)==1 and _physical(expected_argfiles[0]).is_relative_to(stock_install/"libraries"),
             "Native launcher arguments are not the approved installed distribution")
    # A new launcher, JVM distribution, runtime dependency, platform, locale or environment cannot hit a cached lane.
    env=_hash(_json(dict(platform=list(platform.uname()),argv=list(argv),
                         namedEnvironment={k:os.environ.get(k) for k in _RUNTIME_ENV})))
    closure=(("stock-libraries",_measured_tree(stock_install/"libraries")),("java-distribution",_measured_tree(java_home,jdk_legal_links=True)),
             ("installed-launcher-args",_digest_file(expected_argfiles[0])))
    item=MeasuredRun(route,lane,_hash(_json(inputs(original_files))),_hash(_json(inputs(staged_files))),_digest_file(target_sdk),
                     _digest_file(runtime),inputs(executable_artifacts),closure+inputs(managed_verifier_files),env)
    item.canonical()
    return item
