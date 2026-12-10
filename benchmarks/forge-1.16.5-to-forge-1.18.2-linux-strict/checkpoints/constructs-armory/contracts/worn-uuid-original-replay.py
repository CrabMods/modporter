import hashlib, io, os, re, subprocess, urllib.request, uuid, zipfile
url='https://codeload.github.com/illusivesoulworks/constructsarmory/zip/509d429fa367eee2bdcf288cf68e6f4726dfde31'
with urllib.request.urlopen(url,timeout=20) as f:b=f.read(2_500_000)
assert hashlib.sha256(b).hexdigest()=='43185fa72bb7a78744ccdae490c0bf1739a61eeff178a32b67a712c58c35f28b'
z=zipfile.ZipFile(io.BytesIO(b))
source=z.read(next(x for x in z.namelist() if x.endswith('/EquipmentUtil.java')))
assert hashlib.sha256(source).hexdigest()=='c3e868ab3b915cee09df8d661186cc0633498da73cd72da7698ce29d233ac4a8'
s=source.decode(); exact=s[s.index('  private static final Map<ModifierId'):s.index('  public static void addResistanceTooltip')]
slots=('FEET','LEGS','CHEST','HEAD')
ids=('constructsarmory:acceleration','constructsarmory:aerial')
def jhash(text):
 return uuid.UUID(bytes=hashlib.md5(text.encode('ascii')).digest(),version=3)
def check_lines():
 for mod in ids:
  for slot in slots:
   expected=jhash(mod+slot)
   assert expected!=jhash(mod+slot.lower())
   yield f'  check(EquipmentUtil.getUuid(new ModifierId("{mod}"), EquipmentSlotType.{slot}).toString().equals("{expected}"), "{mod}/{slot}");'
   yield f'  check(EquipmentUtil.getUuid(new ModifierId("{mod}"), EquipmentSlotType.{slot}) == EquipmentUtil.getUuid(new ModifierId("{mod}"), EquipmentSlotType.{slot}), "cache");'
code="""import java.util.*;
record ModifierId(String text) { public String toString() { return text; } }
enum EquipmentSlotType { MAINHAND, OFFHAND, FEET, LEGS, CHEST, HEAD }
class EquipmentUtil {
"""+exact+"""}
void check(boolean yes,String message) { if(!yes) throw new AssertionError(message); }
void tests() {
"""+'\n'.join(check_lines())+"""
  System.out.println("EXACT_ORIGINAL_WORN_UUID_16_PASS");
}
tests();
/exit
"""
r=subprocess.run([os.environ.get('JSHELL17','jshell'),'--execution','local','--no-startup','-'],input=code,text=True,capture_output=True)
print(r.stdout,end='');print(r.stderr,end='')
assert r.returncode==0 and re.search(r'^EXACT_ORIGINAL_WORN_UUID_16_PASS$',r.stdout,re.M)
assert 'Error:' not in r.stdout
