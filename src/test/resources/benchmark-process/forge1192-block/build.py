"""Build a standalone Forge 43.5.0 test mod from an owner-pinned named SDK, then use the real FG5 reobf tool."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile

BASE = Path(__file__).resolve().parent
SDK = BASE / 'compile-lock.json'
TOOL = '1551cebac79de89602ab26ee1a7036c3831cdfaeaf3d981f5192c90181c9d03a'
MAPPING = 'e4336b2728652d187d932fa84e8be099ece29d5700839e95a8663e09fb1388a8'


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(path):
    with Path(path).open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def compile_gate(local, out):
    """No downloads, candidate artifact, or installed game are needed for this build."""
    require(sys.version_info >= (3, 11), 'Python 3.11 or newer required')
    require(not any(os.environ.get(v) for v in ('_JAVA_OPTIONS','JDK_JAVA_OPTIONS','JAVA_TOOL_OPTIONS','CLASSPATH')),
            'Unset ambient JVM and classpath overrides before building')
    lock = json.loads(SDK.read_bytes())
    inputs = json.loads(local.read_bytes())
    tool, mapping = (Path(inputs[k]).resolve(strict=True) for k in ('specialSource','mcpToSrg'))
    java, javac = (Path(inputs[k]).resolve(strict=True) for k in ('java','javac'))
    modules = java.parent.parent / 'lib/modules'
    require(java.parent == javac.parent and java.name in {'java','java.exe'} and
            javac.name in {'javac','javac.exe'}, 'use one JDK 17')
    require(sha(tool) == TOOL and sha(mapping) == MAPPING, 'unexpected remapper or MCP-to-SRG map')
    cp = [Path(entry).resolve(strict=True) for entry in inputs['classpath']]
    require(len(cp) == len(set(cp)) == len(lock['classpath']) and
            [sha(x) for x in cp] == lock['classpath'], 'wrong or out-of-order named SDK inputs')
    require(all(os.pathsep not in str(p) for p in [tool, *cp]), 'ambiguous classpath entry')
    out = out.absolute()
    out.mkdir(mode=0o700, parents=True, exist_ok=False)
    raw = out / 'named.jar'
    result = out / 'block-gate-43.5.0.jar'
    source = BASE / 'ClientPlacement.java'
    toml = BASE / 'mods.toml'
    pack = BASE / 'pack.mcmeta'
    tracked = [Path(__file__).resolve(), SDK, local.resolve(), tool, mapping, java, javac, modules,
               source, toml, pack, *cp]

    def run(name, argv):
        def snapshot():
            return dict(argv=list(map(str, argv)), cwd=str(out),
                        pins={str(path): sha(path) for path in tracked})
        record = snapshot()
        before = json.dumps(record,sort_keys=True,indent=2).encode() + b'\n'
        (out/(name+'.inputs')).write_bytes(before)
        with (out/(name+'.raw')).open('xb') as stdout:
            code = subprocess.run(record['argv'], cwd=out, stdout=stdout,
                                  stderr=subprocess.STDOUT, timeout=50, check=False).returncode
        (out/(name+'.exit')).write_text(f'{code}\n', encoding='ascii')
        after = json.dumps(snapshot(),sort_keys=True,indent=2).encode() + b'\n'
        (out/(name+'.after')).write_bytes(after)
        print(name, code, 'raw', sha(out/(name+'.raw')), 'inputs', sha(out/(name+'.inputs')), flush=True)
        require(before == after and code == 0, name+' failed or read moving inputs')

    classes = out / 'classes'
    run('javac',[javac,'-J-Xmx194m','-J-XX:-UsePerfData','-J-XX:+UseSerialGC','-J-XX:ActiveProcessorCount=1',
                 '-J-Djava.io.tmpdir='+str(out),'-proc:none','-encoding','UTF-8','--release','17',
                 '-Xlint:all','-Werror','-classpath',os.pathsep.join(map(str,cp)),'-d',classes,source])
    files = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
    prefix = 'com/modporter/validation/forge1192/ClientPlacement'
    require(prefix+'.class' in files and all(k.startswith(prefix) and b'java/lang/reflect/' not in b
                                              for k,b in files.items()), 'unexpected generated class')
    files.update({'META-INF/mods.toml':toml.read_bytes(),'pack.mcmeta':pack.read_bytes(),
                  'META-INF/MANIFEST.MF':b'Manifest-Version: 1.0\r\n\r\n'})
    with zipfile.ZipFile(raw,'x') as jar:
        for name, payload in sorted(files.items()):
            zi = zipfile.ZipInfo(name, (2024,1,1,0,0,0))
            zi.create_system = 3
            zi.external_attr = 0o100644 << 16
            jar.writestr(zi, payload, compress_type=zipfile.ZIP_DEFLATED)
    tracked.append(raw)
    run('reobf',[java,'-Xmx278m','-XX:-UsePerfData','-XX:+UseSerialGC','-XX:ActiveProcessorCount=1','-Djava.io.tmpdir='+str(out),
                 '-cp',os.pathsep.join(map(str,[tool,*cp])),'net.md_5.specialsource.SpecialSource',
                 '--in-jar',raw,'--out-jar',result,'--srg-in',mapping,'--live'])
    with zipfile.ZipFile(result) as jar:
        require(jar.testzip() is None and sorted(k for k in jar.namelist() if not k.endswith('/')) == sorted(files),
                'observer class/resource inventory differs after mapping')
        require(all(jar.read(k) == v for k,v in files.items() if not k.endswith('.class')),
                'observer resources differ')
        code = jar.read(prefix+'.class')
        for n in (b'getSingleplayerServer', b'getBlockState', b'getMainHandItem', b'createWorldOpenFlows'):
            require(n in files[prefix+'.class'] and n not in code, 'failed to remap '+str(n))
        require(b'java/lang/reflect/' not in code and b'net/minecraftforge/common/util/FakePlayer' in code,
                'unexpected observer API')
    # SpecialSource assigns local timestamps. Canonicalize the ZIP only; no bytecode or
    # metadata transformation. Keep the original and compare every emitted entry.
    final = out / 'modporter-block-gate-43.5.0.jar'
    with zipfile.ZipFile(result) as src, zipfile.ZipFile(final,'x') as dst:
        for name in sorted(files):
            zi=zipfile.ZipInfo(name,(2024,1,1,0,0,0))
            zi.create_system=3
            zi.external_attr=0o100644 << 16
            dst.writestr(zi, src.read(name), compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(result) as src, zipfile.ZipFile(final) as dst:
        require(dst.testzip() is None and sorted(dst.namelist()) == sorted(files) and
                all(dst.read(n)==src.read(n) for n in files), 'Observer repack changed an entry')
    print('SRG',sha(result),result)
    print('OBSERVER',sha(final),final)
    return final


if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('usage: build.py owner-sdk-paths.json NEW_OUTPUT')
    compile_gate(Path(sys.argv[1]), Path(sys.argv[2]))
