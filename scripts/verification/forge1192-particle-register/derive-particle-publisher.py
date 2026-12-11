#!/usr/bin/env python3
"""Fetch one official artifact sequentially, retaining only explicitly selected bytes."""
from hashlib import sha1, sha256
import argparse, io, json, pathlib, re, urllib.request, zipfile
PIN = {
    'client_mappings': ('6c48521eed01fe2e8ecdadbd5ae348415f3c47da', 8001795, 'client.txt'),
    'client': ('0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838', 23028853, 'client.jar'),
}
ROLE = {
    'net.minecraft.client.particle.ParticleEngine',
    'net.minecraft.client.particle.ParticleEngine$SpriteParticleRegistration',
    'net.minecraft.client.particle.ParticleProvider',
    'net.minecraft.client.particle.ParticleProvider$Sprite',
    'net.minecraft.client.particle.SpriteSet',
}
def fetch(kind, headers={}):
    known,size,base=PIN[kind]
    url=f'https://piston-data.mojang.com/v1/objects/{known}/{base}'
    return urllib.request.urlopen(urllib.request.Request(url,headers={'Accept-Encoding':'identity', **headers}),timeout=35)

def scanned(kind, consume):
    a,b=sha1(),sha256();count=0
    with fetch(kind) as source:
        assert source.status==200
        while data:=source.read(8192):
            a.update(data);b.update(data)
            consume(count,data)
            count+=len(data)
            assert count <= PIN[kind][1]
    assert (a.hexdigest(),count)==PIN[kind][:2]
    return b.hexdigest()

class SparseOfficial(io.RawIOBase):
    def __init__(self):
        self.position=0;self.chunks=[]
    def seekable(self): return True
    def readable(self): return True
    def tell(self): return self.position
    def seek(self,n,whence=0):
        self.position=(0,self.position,PIN['client'][1])[whence]+n
        assert self.position>=0
        return self.position
    def read(self,n=-1):
        begin=self.position
        count=min(n if n!=-1 else PIN['client'][1]-begin,PIN['client'][1]-begin)
        if count<=0:return b''
        assert count<=3_000_000
        end=begin+count-1
        with fetch('client',{'Range':f'bytes={begin}-{end}'}) as r:
            assert r.status==206 and r.headers['Content-Range']==f'bytes {begin}-{end}/{PIN["client"][1]}', (r.status,r.headers.get("Content-Range"))
            data=r.read(count+1)
        assert len(data)==count
        self.chunks.append((begin,data))
        self.position+=count
        return data

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('out',type=pathlib.Path,help='fresh output directory')
    cli=ap.parse_args()
    out=cli.out
    assert not out.exists()
    blocks={}; class_map={}; leftover=b''; active=None
    def maps(_,data):
        nonlocal leftover,active
        parts=(leftover+data).split(b'\n');leftover=parts.pop()
        for x in parts:
            line=x.decode('utf-8')
            if line and not line.startswith((' ', '#')):
                name,sep,ob=line.partition(' -> ')
                active=name if sep and name in ROLE else None
                if sep:
                    assert ob.endswith(':')
                    before,after=ob[:-1].replace('.','/'),name.replace('.','/')
                    assert before not in class_map or class_map[before]==after
                    class_map[before]=after
                if active:
                    assert re.fullmatch(r'[a-z]+(?:\$[a-z]+)*:',ob)
                    blocks[active]=[ob[:-1],line]
            elif active:
                blocks[active].append(line)
    mapping_hash=scanned('client_mappings',maps)
    assert set(blocks)==ROLE and len(class_map)==7436
    assert mapping_hash=='67bfc33ef0c7103f002d6ac134f8eddd3d67e2ce45d266e83816d1a2e2c9b01d'
    print('OFFICIAL_EXACT_MAPPING',mapping_hash,{k:v[0] for k,v in sorted(blocks.items())},flush=True)
    archive=SparseOfficial()
    members={}
    with zipfile.ZipFile(archive) as jar:
        for k,v in sorted(blocks.items()):
            name=v[0]+'.class'
            matches=[i for i in jar.infolist() if i.filename==name]
            assert len(matches)==1
            i=matches[0]
            assert 0<i.file_size<180_000 and 0<i.compress_size<180_000 and not (i.flag_bits&1)
            members[name]=jar.read(i)
    pending={(a,len(b)):b for a,b in archive.chunks}
    checked={p:0 for p in pending}
    def compare(offset,data):
        right=offset+len(data)
        for (a,n), raw in pending.items():
            x=max(a,offset);y=min(a+n,right)
            if x < y:
                assert raw[x-a:y-a]==data[x-offset:y-offset]
                checked[a,n]+=y-x
    client_hash=scanned('client',compare)
    assert all(consumed==p[1] for p,consumed in checked.items())
    assert client_hash=='56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f'
    out.mkdir(exist_ok=False)
    with zipfile.ZipFile(out/'official-obf-particle-projection.jar','w',zipfile.ZIP_STORED) as jar:
        for k,v in members.items():
            jar.writestr(zipfile.ZipInfo(k),v)
    (out/'obf-to-official-class-only.tsrg').write_text('tsrg2 left right\n'+''.join(f'{k} {v}\n' for k,v in sorted(class_map.items())),encoding='utf-8')
    (out/'selected-client-mappings.txt').write_text('\n'.join(x for k,v in sorted(blocks.items()) for x in v[1:])+'\n')
    (out/'closure.json').write_text(json.dumps({'clientArchiveSHA1':PIN['client'][0],'clientArchiveSHA256':client_hash,'mappingsSHA1':PIN['client_mappings'][0],'mappingsSHA256':mapping_hash,'members':{k:sha256(v).hexdigest() for k,v in members.items()}},sort_keys=True,indent=2)+'\n')
    print('OFFICIAL_STREAM_VERIFIED',client_hash,sum(map(len,members.values())),len(members))
if __name__=='__main__':main()
