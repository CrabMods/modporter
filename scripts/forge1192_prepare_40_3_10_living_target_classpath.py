#!/usr/bin/env python3
"""Emit a reviewed Forge 40.3.10-classpath manifest for the LivingChangeTarget getter profile."""
from pathlib import Path
import hashlib,re,sys
if len(sys.argv)!=3:
    raise SystemExit("usage: <authenticated 40.3.10 dedicated server root> <new UTF-8 output TSV>")
root,out=(Path(p).resolve() for p in sys.argv[1:])
lib=root/'libraries'
forge=lib/'net/minecraftforge/forge/1.18.2-40.3.10'
unix=forge/'unix_args.txt'
def sha(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(unix)=='a5c285aafec0ea10370a87813ad839c24f41949f8cffa86f736cf7d779589592'
inputs=[
    (forge/'forge-1.18.2-40.3.10-server.jar','92de04b82205209189d6e501516d0cb1ec72a97e9779a4f11d058940de04c3c1'),
    (lib/'net/minecraft/server/1.18.2-20220404.173914/server-1.18.2-20220404.173914-srg.jar',
     '483126784d3736fc9863135f9409b5497b3a5c89f73f590a82875202bc148d29'),
    (forge/'forge-1.18.2-40.3.10-universal.jar','8a355283d1b35c994a2176ffef03e8b59ec9be3bfeb641ee31fcede17e249f17')]
assert all(p.resolve()==p and sha(p)==h for p,h in inputs)
paths=[p for p,_ in inputs]
for line in unix.read_text().splitlines():
    if line.startswith('-p '): operand=line.removeprefix('-p ')
    elif line.startswith('-DlegacyClassPath='):operand=line.partition('=')[2]
    else:continue
    for rel in operand.split(':'):
        p=root/rel
        assert p.resolve()==p and p.is_file() and p.is_relative_to(lib)
        if p not in paths:paths.append(p)
for libName in ('javafmllanguage','mclanguage','lowcodelanguage','fmlcore','fmlloader'):
    entries=sorted((lib/'net/minecraftforge'/libName/'1.18.2-40.3.10').glob('*.jar'))
    for p in entries:
        assert p.resolve()==p and p.is_file()
        if p not in paths:paths.append(p)
assert all(re.fullmatch(r'[^\t\r\n]+',str(p)) for p in paths)
assert len(paths)<100
with out.open('x',encoding='utf-8') as w:
    for p in paths: print(sha(p),p,sep='\t',file=w)
print('FORGE_40_3_10_REVIEWED_LIVING_TARGET_CLASSPATH',len(paths),sha(out))
