"""Benchmark-only publisher→SRG bytecode behavior diff; no native gameplay claim."""
import hashlib,io,struct,sys,urllib.request,zipfile
old_url='https://mediafilez.forgecdn.net/files/3901/389/managear-1.18.2-2.2.4.jar'
with urllib.request.urlopen(old_url,timeout=20) as r: old=r.read(100001)
target=open(sys.argv[1],'rb').read()
assert hashlib.sha256(old).hexdigest()=='efdd83019ce6ec2efe2d0a95622ce1460c64d39f20cd21e99998742734c50306'
assert hashlib.sha256(target).hexdigest()=='7a81c44614fea27488bbf7a6c4d06c3ebc31e9a92d5ce8956a50892e60219015'
old,target=(zipfile.ZipFile(io.BytesIO(x)) for x in (old,target))
def methods(b):
 f=io.BytesIO(b)
 u1=lambda:f.read(1)[0]; u2=lambda:struct.unpack('>H',f.read(2))[0];u4=lambda:struct.unpack('>I',f.read(4))[0]
 assert u4()==0xcafebabe; f.read(4)
 c=[None]*u2();i=1
 while i<len(c):
  t=u1()
  if t==1:c[i]=f.read(u2()).decode('utf8','replace')
  elif t==3:c[i]=(t,struct.unpack('>i',f.read(4))[0])
  elif t==4:c[i]=(t,struct.unpack('>f',f.read(4))[0])
  elif t in (5,6):c[i]=(t,f.read(8).hex());i+=1
  elif t in (7,8,16,19,20):c[i]=(t,u2())
  elif t in (9,10,11,12,17,18):c[i]=(t,u2(),u2())
  elif t==15:c[i]=(t,u1(),u2())
  else:raise ValueError(t)
  i+=1
 def sym(i):
  x=c[i]
  if isinstance(x,str):return x
  t,*a=x
  if t in (3,4,5,6):return x
  if t in (7,8,16,19,20):return (t,sym(a[0]))
  if t in (9,10,11,12):return (t,*(sym(v) for v in a))
  if t in (17,18):return (t,a[0],sym(a[1]))
  if t==15:return (t,a[0],sym(a[1]))
  raise ValueError(x)
 f.read(6); f.read(2*u2())
 def attributes():
  return [(sym(u2()),f.read(u4())) for _ in range(u2())]
 for _ in range(u2()): f.read(6); attributes()
 results={}
 for _ in range(u2()):
  access,n,d=u2(),sym(u2()),sym(u2())
  for a,b in attributes():
   if a=='Code':
    _,_,nbytes=struct.unpack_from('>HHI',b)
    size=struct.unpack_from('>H',b,8+nbytes)[0]
    assert size==0
    results[(n,d)]=code(b[8:8+nbytes],sym)
 dynamic={}
 for a,data in attributes():
  if a!='BootstrapMethods': continue
  g=io.BytesIO(data)
  n2=lambda:struct.unpack('>H',g.read(2))[0]
  for i in range(n2()):
   ref=sym(n2()); args=tuple(sym(n2()) for _ in range(n2()))
   dynamic[i]=(ref,args)
 def resolve(s):
  if isinstance(s,tuple):
   if len(s)==3 and s[0] in (17,18) and isinstance(s[2],tuple) and s[2][0]==12:
    return (s[0],dynamic[s[1]],s[2])
   return tuple(resolve(x) for x in s)
  return s
 return {k:[(op,resolve(v)) for op,v in seq] for k,seq in results.items()}
def code(b,sym):
 i=0;out=[];pcs=[]
 while i<len(b):
  p=i;op=b[i];i+=1; a=None
  if op in (0x10,0x15,0x16,0x17,0x18,0x19,0x36,0x37,0x38,0x39,0x3a,0xbc):
   a=b[i];i+=1
  elif op==0x11 or op==0x84:
   a=tuple(b[i:i+2]);i+=2
  elif op==0x12:
   a=sym(b[i]);i+=1;op=0x13
  elif op in (0x13,0x14,*range(0xb2,0xb9),0xbb,0xbd,0xc0,0xc1):
   a=sym(int.from_bytes(b[i:i+2],'big'));i+=2
  elif op in (0xb9,0xba):
   a=(sym(int.from_bytes(b[i:i+2],'big')),tuple(b[i+2:i+4]));i+=4
  elif op in (*range(0x99,0xa8),0xc6,0xc7):
   a=('branch',p+int.from_bytes(b[i:i+2],'big',signed=True));i+=2
  elif op in (0xaa,0xab,0xc4,0xc5,0xc8,0xc9,0xa8,0xa9):raise ValueError(hex(op))
  pcs.append(p);out.append((op,a))
 pc={p:n for n,p in enumerate(pcs)}
 return [(o,('branch',pc[a[1]]) if isinstance(a,tuple) and a[0]=='branch' else a) for o,a in out]
mapping={
'm_183503_':'m_9236_',
'vazkii/botania/common/entity/EntityManaBurst':'vazkii/botania/common/entity/ManaBurstEntity',
'vazkii/botania/common/handler/ModSounds':'vazkii/botania/common/handler/BotaniaSounds',
'vazkii/botania/common/item/ModItems':'vazkii/botania/common/item/BotaniaItems',
'vazkii/botania/common/item/equipment/tool/terrasteel/ItemTerraSword':'vazkii/botania/common/item/equipment/tool/terrasteel/TerraBladeItem'}
def canon(a):
 if isinstance(a,str):
  for old,new in mapping.items():a=a.replace(old,new)
 elif isinstance(a,tuple):return tuple(canon(v) for v in a)
 return a
differences=[]
for c,m in [('ManaTrait','onUpdate'),('ManaBurstTrait','onItemSwing'),('ManaBurstTrait','lambda$onItemSwing$0')]:
 path=f'info/partonetrain/managear/trait/{c}.class'
 left,right=methods(old.read(path)),methods(target.read(path))
 ms=[k for k in left if k[0]==m];assert len(ms)==1
 k=ms[0];a,b=[(op,canon(v)) for op,v in left[k]],right[k]
 print(c,m,'length',len(a),len(b))
 for i,(before,after) in enumerate(zip(a,b)):
  if before!=after:print('DIFF',i,before,after)
 for op,v in b:
  if op in (0x10,0x11,0x13,0x14,*range(0xb2,0xbb),*range(0x99,0xa8)):print(hex(op),v)
 if a!=b: differences.append((c,m))
assert not differences,differences
print('PUBLISHER_CALLBACK_CONTROL_FLOW_AND_OPERANDS_MATCH 3/3')
