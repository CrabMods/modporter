import os, subprocess, hashlib, re, difflib, sys
from concurrent.futures import ThreadPoolExecutor
from urllib.request import urlopen
pins=['f63635d61a9aaba894275d47e4f58da39d7e8b05','e4afe7db01e2c3ee03c29adeac5fcbd307f89e21']
refs=['common/common-util/src/main/java/com/pg85/otg/util/bo3/Rotation.java','common/common-util/src/main/java/com/pg85/otg/util/helpers/StreamHelper.java','common/common-customobject/src/main/java/com/pg85/otg/customobject/bo4/BO4Config.java','common/common-util/src/main/java/com/pg85/otg/exceptions/InvalidConfigException.java']
def fetch(a):
 pin,path=a
 return urlopen(f'https://raw.githubusercontent.com/PG85/OpenTerrainGenerator/{pin}/{path}',timeout=20).read().decode()
with ThreadPoolExecutor() as e: ro,so,co,io,rt,st,ct,it=list(e.map(fetch,[(p,f) for p in pins for f in refs]))
hashes='''23004756d62e4a2985a5e7729ef0c108dbb7a660a744cd534cef2b3610d1f37a
d559fab9189ec2dae16a97af8708f34d1a681a71088cc7d76e9af0f0a23f36c2
01b83e63323babcedb4b942cc9d4ecab0c5e009740f0cbff8f8446b6beafeb10
8649dceb92eedee7325d1733f1d20742bfe1e7cf89993d9388e0f41527cd886a
e8bd79fcb6825d82b71146202af7ee42781acfb4a32425c20b1af5401476d2cf
d559fab9189ec2dae16a97af8708f34d1a681a71088cc7d76e9af0f0a23f36c2
65e96cc6a520899e6adc3b5e3730e4729415b0fd626989be8f1f09ada974ec4f
8649dceb92eedee7325d1733f1d20742bfe1e7cf89993d9388e0f41527cd886a'''.splitlines()
assert hashes==[hashlib.sha256(t.encode()).hexdigest() for t in (ro,so,co,io,rt,st,ct,it)]
assert so==st and io==it
def get(s,p): r=re.findall(p,s,re.M); assert len(r)==1,r; return r[0].strip()
def strip(s):
 return '\n'.join(l.replace('public enum','enum').replace('public class','class') for l in s.splitlines() if not l.startswith(('package ','import ')))
def join(s): return re.sub(r'\bRotation\b','TargetRotation',s)
ow=get(co,r'^\s*(StreamHelper.writeStringToStream\(stream, this.fixedRotation.*?;)\s*$')
tw=get(ct,r'^\s*(StreamHelper.writeStringToStream\(stream, this.fixedRotation.*?;)\s*$')
assert ow==tw
rot_path,_,config_path,_=refs
original_parse = get(ro,r"(?ms)^(\tpublic static Rotation getRotation\(String string\) throws InvalidConfigException\n\t\{.*?^\t\})$")
donor_parse = get(rt,r"(?ms)^(\tpublic static Rotation getRotation\(String string\) throws InvalidConfigException\n\t\{.*?^\t\})$")
# Only change the original parser contract used by exactly two fixed-rotation callers.
restored_rt=rt.replace(donor_parse,original_parse)
restored_ct=ct.replace('fixedRotation == null || fixedRotation.trim().length() == 0 ? null : Rotation.FromString(fixedRotation)','Rotation.getRotation(fixedRotation)').replace('rotationString == null ? null : Rotation.FromString(rotationString)','Rotation.getRotation(rotationString)')
assert restored_ct.count('Rotation.getRotation(fixedRotation)')==1 and restored_ct.count('Rotation.getRotation(rotationString)')==1
assert restored_rt!=rt
patch=''.join('diff --git a/'+p+' b/'+p+'\n'+''.join(difflib.unified_diff(a.splitlines(keepends=True),b.splitlines(keepends=True),'a/'+p,'b/'+p)) for p,a,b in ((config_path,ct,restored_ct),(rot_path,rt,restored_rt)))
if '--emit-patch' in sys.argv:
 print(patch,end='')
 raise SystemExit(0)
wire=lambda c:get(c,r'^\s*this.fixedRotation = (.*rotationString.*?);\s*$')
source='''import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.*;
class Probe {
  interface Checked { Object run() throws Exception; }
  static String result(Checked f) {try {return String.valueOf(f.run());} catch(Exception e) {return e.getClass().getSimpleName();}}
  static Object readOld(ByteBuffer b) throws Exception {
   int version=b.getInt();
   String rotationString=version>2?StreamHelper.readStringFromBuffer(b):null;
   Object r=version>2?OLD:null;
   if(b.getInt()!=4242||b.hasRemaining()) throw new AssertionError("original offset");
   return r;
  }
  static Object readTarget(ByteBuffer b) throws Exception {
   int version=b.getInt();
   String rotationString=version>2?StreamHelper.readStringFromBuffer(b):null;
   Object r=version>2?TARGET:null;
   if(b.getInt()!=4242||b.hasRemaining()) throw new AssertionError("target offset");
   return r;
  }
  static Object readRepair(ByteBuffer b) throws Exception {
   int version=b.getInt();
   String rotationString=version>2?StreamHelper.readStringFromBuffer(b):null;
   Object r=version>2?REPAIR:null;
   if(b.getInt()!=4242||b.hasRemaining()) throw new AssertionError("repair offset");
   return r;
  }
  static Object oldConfig(String fixedRotation) throws Exception {return OLD_CONFIG;}
  static Object targetConfig(String fixedRotation) throws Exception {return DONOR_CONFIG;}
  static Object repairConfig(String fixedRotation) throws Exception {return REPAIR_CONFIG;}
  static byte[] bytes(int version,String rotation) throws Exception {
   var b=new ByteArrayOutputStream(); var d=new DataOutputStream(b); d.writeInt(version);
   if(version>2) StreamHelper.writeStringToStream(d,rotation);
   d.writeInt(4242);
   return b.toByteArray();
  }
  public static void main(String[] args) throws Exception {
    String[] canon={null,"NORTH","EAST","SOUTH","WEST"};
    for(String s:canon) {
      String old=result(()->readOld(ByteBuffer.wrap(bytes(3,s))));
      String target=result(()->readTarget(ByteBuffer.wrap(bytes(3,s))));
      String repair=result(()->readRepair(ByteBuffer.wrap(bytes(3,s))));
      if(!Objects.equals(old,repair)||!Objects.equals(old,target)||!Objects.equals(old,String.valueOf(s)))throw new AssertionError("canonical");
      System.out.printf("v3 canonical %s => %s%n",s,target);
    }
    if(readOld(ByteBuffer.wrap(bytes(2,null)))!=null || readTarget(ByteBuffer.wrap(bytes(2,null)))!=null || readRepair(ByteBuffer.wrap(bytes(2,null)))!=null) throw new AssertionError("v2");
    String[] extra={"", "  ", "0", "1", "2", "3", " north ", "wAsT", "bogus"};
    String[] oldExp={"null","null","NORTH","WEST","SOUTH","EAST","NORTH","InvalidConfigException","InvalidConfigException"};
    for(int i=0;i<extra.length;i++) {
      String s=extra[i];
      String old=result(()->readOld(ByteBuffer.wrap(bytes(3,s))));
      String target=result(()->readTarget(ByteBuffer.wrap(bytes(3,s))));
      String repair=result(()->readRepair(ByteBuffer.wrap(bytes(3,s))));
      String oc=result(()->oldConfig(s)), dc=result(()->targetConfig(s)), rc=result(()->repairConfig(s));
      if(!Objects.equals(oc,rc)||!Objects.equals(oc,oldExp[i])||!Objects.equals(dc,s.trim().isEmpty()?"null":"WEST")||!Objects.equals(old,repair)||!Objects.equals(old,oldExp[i])||!Objects.equals(target,"WEST"))throw new AssertionError(s+" "+old+" "+target);
      System.out.printf("v3 noncanonical [%s] => original=%s donor=%s%n",s,old,target);
    }
    if(TargetRotation.FromString("unknown")!=TargetRotation.WEST || RepairRotation.FromString("unknown")!=RepairRotation.WEST) throw new AssertionError("unrelated donor parser changed");
    if(!Objects.equals(result(()->repairConfig(null)),"null")) throw new AssertionError("repair null");
    System.out.println("source-backed component differential + exact repair PASS (not native Forge)");
  }
}
'''.replace('OLD_CONFIG', get(co,r"^\s*this.fixedRotation = (.*\(fixedRotation\).*?);\s*$")).replace('DONOR_CONFIG',join(get(ct,r"^\s*this.fixedRotation = (.*\(fixedRotation\).*?);\s*$"))).replace('REPAIR_CONFIG',re.sub(r'\bRotation\b','RepairRotation',get(restored_ct,r"^\s*this.fixedRotation = (.*\(fixedRotation\).*?);\s*$"))).replace('OLD',wire(co)).replace('TARGET',join(wire(ct))).replace('REPAIR',re.sub(r'\bRotation\b','RepairRotation',wire(restored_ct)))+'\n'+strip(ro)+'\n'+join(strip(rt))+'\n'+re.sub(r'\bRotation\b','RepairRotation',strip(restored_rt))+'\n'+strip(so)+'\n'+strip(io)
for x in [ro,so,co,io,rt,st,ct,it,restored_rt,restored_ct,patch,source]:print(hashlib.sha256(x.encode()).hexdigest())
fd=os.memfd_create("OTGProbe.java",0)
os.write(fd,source.encode());os.lseek(fd,0,0)
r=subprocess.run([os.environ.get('JAVA17', 'java'),'--source','17',f'/proc/self/fd/{fd}'],pass_fds=[fd],text=True,capture_output=True)
print(r.stdout,end='');print(r.stderr,end='');raise SystemExit(r.returncode)
