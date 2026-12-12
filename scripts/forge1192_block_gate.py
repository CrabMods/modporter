"""Stage/read a private disposable Forge 1.19.2 integrated BLOCK trial.

Manual mode never starts a game, reads account files, changes profiles, or accepts an EULA.
Each owner evidence root is append-only: a hit replays both verifiers, not Minecraft.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import stat

import verify_forge1192_block_gate as gate

require = gate.require
SCRIPTS = Path(__file__).resolve().parent


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def document(value):
    return (json.dumps(value, sort_keys=True, ensure_ascii=False, indent=2, allow_nan=False)+'\n').encode()


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'), object_pairs_hook=gate.strict_object)


def put(path, data):
    with path.open('xb') as f:
        f.write(data)


def require_native(path):
    info = path.lstat()
    require(not path.is_symlink() and not getattr(info,'st_file_attributes',0) & stat.FILE_ATTRIBUTE_REPARSE_POINT,
            'Links and junctions cannot be used in a probe: '+str(path))
    require(stat.S_ISREG(info.st_mode) or stat.S_ISDIR(info.st_mode), 'Special file in disposable world')


def tree(root):
    require_native(root)
    require(root.is_dir(), 'Missing directory: '+str(root))
    rows = {}
    for child in sorted(root.rglob('*')):
        require_native(child)
        if child.is_file():
            rows[child.relative_to(root).as_posix()] = sha(child)
    return rows


def installed_digest(installed):
    rows = ''.join(installed[k]+'  '+k+'\n' for k in sorted(installed))
    return hashlib.sha256(rows.encode('ascii')).hexdigest()


def lock_args(args):
    manifest = read(args.manifest)
    ns = manifest['targetModId']
    require(re.fullmatch('[a-z][a-z0-9_]{1,63}',ns) and ns not in {'minecraft','forge','modporter_block_gate'},
            'Invalid target namespace')
    expected = manifest['expectedRegisteredItemIds']
    require(expected and expected == sorted(set(expected)) and all(
        gate.content.ID.fullmatch(name) and name.split(':')[0] == ns for name in expected),
        'Need a separately audited, complete source item inventory')
    require(manifest['minecraft']=='1.19.2' and manifest['forge']=='43.5.0', 'Wrong client profile')
    require(not manifest.get('sourceDropTrials'), 'Drop replacements require a different trial')
    jars = {}
    for pair in [dict(file=manifest[k+'File'],sha256=manifest[k+'Sha256'])
                 for k in ('candidate','observer')] + manifest['dependencies']:
        name = pair['file']
        require(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.+-]*\.jar',name) and
                name.lower() not in {n.lower() for n in jars}, 'Duplicate or unsafe installed JAR')
        jars[name] = pair['sha256']
        require_native(args.jars/name)
        require(sha(args.jars/name)==jars[name], 'Installed input differs: '+name)
    require(jars[manifest['candidateFile']] != jars[manifest['observerFile']], 'Observer cannot be the candidate')
    for path in (args.manifest,args.runtime_lock):
        require_native(path)
    for path in (args.world,args.source,args.jars):
        root=path.resolve(strict=True)
        out=args.evidence.resolve()
        require(not out.is_relative_to(root) and not root.is_relative_to(out), 'Evidence and input directories overlap')
    profile_lock=read(args.runtime_lock)
    require(set(profile_lock)=={'javaMajor','modulesSha256'} and profile_lock['javaMajor']==17 and
            re.fullmatch('[0-9a-f]{64}', profile_lock['modulesSha256']), 'Pin the client JDK 17 lib/modules')
    world=tree(args.world)
    require('level.dat' in world and not any(k.startswith('datapacks/') for k in world),
            'Supply a closed, clean disposable world, not a custom datapack trial')
    sources=tree(args.source)
    require(sources and not gate.dimensions.dimension_ids([args.source,args.jars/manifest['candidateFile']]),
            'Dimension visits need a different trial')
    contract=gate.dimensions.live_contract()
    contract.update({p.name:sha(p) for p in (Path(__file__).resolve(),Path(gate.__file__).resolve(),
                     SCRIPTS/'Invoke-ModporterRuntimeSession.ps1', SCRIPTS/'runtime_process_inventory.ps1')})
    return dict(manifest=manifest,installed=jars,source=sources,world=world,
                contract=contract,profile=sha(args.runtime_lock),manifestSha256=sha(args.manifest),
                modules=profile_lock['modulesSha256'])


def binding(inputs, nonce):
    manifest = inputs['manifest']
    return dict(target=manifest['targetModId'],sha256=manifest['candidateSha256'],
                observer=manifest['observerSha256'],loader='forge-43.5.0',nonce=nonce,world='mp-'+nonce,
                mode='client',modules=inputs['modules'],installed=installed_digest(inputs['installed']))


def profile(home, bound):
    props = dict(bound, root=str(home))
    del props['loader']
    return dict(gameDirectory=str(home), minecraft='1.19.2', forge='43.5.0',
                jvmArguments=['-Dmodporter.probe.'+k+'='+v for k,v in sorted(props.items())])


def stage(args, folder, inputs):
    folder.mkdir(parents=True,exist_ok=False)
    home=folder/'game'
    bound=binding(inputs,secrets.token_hex(16))
    world=home/'saves'/bound['world']
    mods=home/'mods'
    mods.mkdir(parents=True)
    shutil.copytree(args.world,world)
    for name in inputs['installed']:
        shutil.copyfile(args.jars/name,mods/name)
    require(tree(world)==inputs['world'] and tree(mods)==inputs['installed'], 'Copy integrity failure')
    put(home/'.modporter-disposable',bound['nonce'].encode())
    put(folder/'launch.json',document(profile(home,bound)))
    require(inputs == lock_args(args),'Input changed during staging')
    put(folder/'before.json',document(dict(inputs=inputs,binding=bound)))
    print('STAGED; no game was started. Use only this isolated owner-approved profile:')
    print(folder/'launch.json')


def verify(args, folder, inputs):
    home=folder/'game'
    before=folder/'before.json'
    for path in (folder,home,before,folder/'launch.json',home/'.modporter-disposable',home/'.probe-started',
                 folder/'console.log',home/'logs',home/'logs/latest.log'):
        require_native(path)
    bound=binding(inputs,(home/'.modporter-disposable').read_text(encoding='ascii'))
    require((home/'.probe-started').read_bytes()==b'', 'Missing observer start token')
    require(before.read_bytes()==document(dict(inputs=inputs,binding=bound)) and
            (folder/'launch.json').read_bytes()==document(profile(home,bound)), 'Trial input changed')
    require(tree(home/'mods')==inputs['installed'], 'Runtime mods changed')
    logs=[folder/'console.log',home/'logs/latest.log']
    candidate=home/'mods'/inputs['manifest']['candidateFile']
    logged={log.relative_to(folder).as_posix():sha(log) for log in logs}
    result=gate.verify(*logs,bound,args.source,candidate,inputs['manifest'])
    require(inputs==lock_args(args) and tree(home/'mods')==inputs['installed'] and
            logged=={log.relative_to(folder).as_posix():sha(log) for log in logs}, 'Moving evidence')
    issues={name:[n for n,line in enumerate((folder/name).read_text(encoding='utf-8-sig').splitlines(),1)
                  if gate.dimensions.FAILURE.search(gate.content.ANSI.sub('',line))] for name in logged}
    report=dict(schema='modporter.forge1192.integrated-block-observation.v1',
                scope='integrated-block-only',strict=False,sessionLeaseVerified=False,
                beforeSha256=sha(before),logs=logged,binding=bound,observed=result,
                runtimeDiagnostics=issues)
    output=folder/'observed.json'
    if output.exists():
        require_native(output)
        require(output.read_bytes()==document(report),'Sealed receipt changed')
        print('REVALIDATED: stable artifacts and both logs; do not rerun the game')
    else:
        put(output,document(report))
        print('OBSERVED: isolated block gate only; not full Strict')
    print(output)
    if any(issues.values()):
        raise SystemExit('Runtime diagnostics require a separate audit; original logs and line numbers retained')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=('prepare','verify'))
    for role in ['manifest','jars','world','source','runtime-lock','evidence']:
        parser.add_argument('--'+role,type=Path,required=True)
    args=parser.parse_args()
    inputs=lock_args(args)
    key=hashlib.sha256(document(inputs)).hexdigest()
    args.evidence.mkdir(parents=True,exist_ok=True)
    require_native(args.evidence)
    folder=args.evidence.resolve()/key
    if args.action=='prepare' and not folder.exists():
        stage(args,folder,inputs)
    else:
        verify(args,folder,inputs)


if __name__=='__main__':
    main()
