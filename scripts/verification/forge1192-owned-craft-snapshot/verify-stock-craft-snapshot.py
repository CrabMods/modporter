#!/usr/bin/env python3
"""Run an isolated stock Forge crafting snapshot probe before world/account setup."""
import gzip, hashlib, json, os, re, shutil, subprocess, sys, zipfile
from pathlib import Path
if len(sys.argv)!=6 or sys.argv[1] not in ("original","target") or sys.argv[5]!="--accepted-eula":
 raise SystemExit("usage: verify-stock-craft-snapshot.py original|target STOCK_INSTALL JDK17_BIN FRESH_OUTPUT --accepted-eula")
modern=sys.argv[1]=="original"
stock,bin_dir,dst=[Path(x).resolve() for x in sys.argv[2:5]]
j=bin_dir/'java'
assert not dst.exists() and dst.parent.is_dir()
assert shutil.disk_usage(dst.parent).free>=6_291_456
lib=stock/'libraries'
version,mcp,major=("1.20.1-47.3.0","1.20.1-20230612.114412","47,48") if modern else ("1.19.2-43.5.0","1.19.2-20220805.130853","43,44")
fv=lib/'net/minecraftforge/forge'/version
srg=lib/'net/minecraft/server'/mcp/f'server-{mcp}-srg.jar'
args=fv/'unix_args.txt'
server=fv/f'forge-{version}-server.jar'
univ=fv/f'forge-{version}-universal.jar'

def sha(p):
 with p.open('rb') as o: return hashlib.file_digest(o,'sha256').hexdigest()
assert sha(server)==('729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287' if modern else '6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2')
assert sha(univ)==('a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c' if modern else 'a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75')
assert sha(args)==('8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a' if modern else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
assert sha(srg)==('cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2' if modern else '18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a')
pk='com.modporter.fixture.craftingsnapshot'

src='''package com.modporter.fixture.craftingsnapshot;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
MODERN_IMPORT
import net.minecraftforge.fml.common.Mod;

@Mod("modporter_crafting_snapshot_probe")
public final class CraftingSnapshotProbe {
    private static final class TrialMenu extends AbstractContainerMenu {
        int notifications;
        TrialMenu(){super(null,0);}
        @Override public ItemStack m_7648_(Player p,int slot){return ItemStack.f_41583_;}
        @Override public boolean m_6875_(Player p){return true;}
        @Override public void m_6199_(Container c){notifications++;}
    }
    private static List<ItemStack> snapshot(CraftingContainer grid){ return SNAPSHOT; }
    private static void check(boolean b,String role){if(!b)throw new AssertionError(role);}
    public static void afterNative(){
        var menu=new TrialMenu();
        CraftingContainer grid=new CONSTRUCTOR(menu,3,2);
        check(grid.m_6643_()==6 && grid.m_39347_()==3 && grid.m_39346_()==2,"constructor dimensions");
        var one=new ItemStack(Items.f_42385_,1);
        var four=new ItemStack(Items.f_41905_,4);
        grid.m_6836_(0,one); grid.m_6836_(5,four);
        var before=snapshot(grid);
        check(before.size()==6 && before.get(0)==one && before.get(5)==four && before.get(1)==ItemStack.f_41583_,"ordered identity");
        check(before.stream().filter(x->!x.m_41619_()).toList().size()==2,"native occupied count");
        System.out.println("NATIVE_CRAFTING_MICRO|ordered_shallow|6|2");
        try {before.set(0,four);throw new AssertionError("modifiable snapshot");}
        catch(UnsupportedOperationException expected){System.out.println("NATIVE_CRAFTING_MICRO|unmodifiable");}
        grid.m_6836_(0,new ItemStack(Items.f_42329_,2));
        one.m_41764_(7);
        check(before.get(0)==one && before.get(0).m_41613_()==7 && snapshot(grid).get(0)!=one,"historical snapshot shallow alias");
        check(menu.notifications==3,"constructor/setItem callback count");
        System.out.println("NATIVE_CRAFTING_MICRO|history_reference|shallow|3");
    }
}
'''
src=src.replace('MODERN_IMPORT','import net.minecraft.world.inventory.TransientCraftingContainer;' if modern else '').replace('CONSTRUCTOR','TransientCraftingContainer' if modern else 'CraftingContainer').replace('SNAPSHOT','grid.m_280657_()' if modern else 'List.copyOf(IntStream.range(0, grid.m_6643_()).mapToObj(grid::m_8020_).toList())')
mixin='''package com.modporter.fixture.craftingsnapshot.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class, remap=false)
public abstract class BeforeLevel {
    @Inject(method="main([Ljava/lang/String;)V",
        at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
    private static void stopBeforeLevel(String[] args, CallbackInfo ci) {
        com.modporter.fixture.craftingsnapshot.CraftingSnapshotProbe.afterNative();
        ci.cancel();
    }
}
'''

cfg={"required":True,"minVersion":"0.8","package":pk+".mixin","compatibilityLevel":"JAVA_17","mixins":["BeforeLevel"],"injectors":{"defaultRequire":1}}
meta='''modLoader="javafml"
loaderVersion="[47,48)"
license="MIT"
[[mods]]
modId="modporter_crafting_snapshot_probe"
version="1"
displayName="ModPorter stock Crafting snapshot scoped fixture"
'''.replace('[47,48)', '['+major+')')
dst.mkdir(mode=0o700)
work=dst/'work'; work.mkdir()
(work/'libraries').symlink_to(lib,target_is_directory=True)
(work/'mods').mkdir()
# The explicit --accepted-eula input is provided by the approving operator.
(work/'eula.txt').write_text('eula=true\n')
(work/'server.properties').write_text('online-mode=true\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\nlevel-name=isolated-crafting-snapshot-phase\n')
sources=dst/'sources';sources.mkdir()
(sources/'CraftingSnapshotProbe.java').write_text(src)
(sources/'BeforeLevel.java').write_text(mixin)
classes=dst/'classes';classes.mkdir()
try:
 jars=[server,univ,srg]+[p for p in sorted(lib.rglob('*.jar')) if p not in (server,univ,srg)]
 cmd=[str(j.with_name('javac')),'--release','17','-proc:none','-cp',os.pathsep.join(map(str,jars)),
      '-d',str(classes),*(str(x) for x in sorted(sources.glob('*.java')))]
 with (dst/'javac.raw').open('xb') as w:
  subprocess.run(cmd,stdout=w,stderr=subprocess.STDOUT,check=True,timeout=90,cwd=work)
 with zipfile.ZipFile(work/'mods/probe.jar','x',zipfile.ZIP_DEFLATED) as z:
  z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMixinConfigs: crafting_snapshot_probe.mixins.json\r\n\r\n')
  z.writestr('META-INF/mods.toml',meta)
  z.writestr('crafting_snapshot_probe.mixins.json',json.dumps(cfg))
  for p in sorted(classes.rglob('*.class')):z.write(p,p.relative_to(classes).as_posix())
 scratch=dst/'scratch'; scratch.mkdir(mode=0o700)
 (work/'config').mkdir(); (work/'config/fml.toml').write_text('versionCheck=false\n')
 cmd=[str(j),'-Djava.io.tmpdir='+str(scratch),'-Xmx640m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','@'+str(args),'nogui']
 (dst/'command.json').write_text(json.dumps(cmd))
 env={k:v for k,v in os.environ.items() if k not in {'CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS'}}
 if os.environ.get('MODPORTER_PREPARE_ONLY')=='1':
  print('NEW_OWNED_CRAFT_STOCK_FIXTURE_PREPARED_NO_LAUNCH',sha(work/'mods/probe.jar')); sys.exit(0)
 run=subprocess.run(cmd,cwd=work,env=env,input=b'',stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=140,check=False)
 raw=run.stdout
 (dst/'native.raw.gz').write_bytes(gzip.compress(raw,mtime=0))

 (dst/'native.receipt.json').write_text(json.dumps({'exit':run.returncode,'rawSha256':hashlib.sha256(raw).hexdigest(),'phase':'stock Forge '+version+' FML after stock Bootstrap and ServerModLoader.load, returned before auth and level setup'},indent=2)+'\n')
 assert run.returncode==0,(run.returncode,raw[-6000:])
 for token in (b'NATIVE_CRAFTING_MICRO|ordered_shallow|6|2',b'NATIVE_CRAFTING_MICRO|unmodifiable',b'NATIVE_CRAFTING_MICRO|history_reference|shallow|3'):
  assert raw.count(token)==1,(token,raw[-6000:])
 assert not re.search(br'Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]',raw)
 assert not list(work.glob('*/region/*.mca'))
 print('TRUE_STOCK_FORGE_CRAFTING_SNAPSHOT_PRE_LEVEL_EXIT0', version,hashlib.sha256(raw).hexdigest(),dst)
finally:
 print('REGENERABLE_CLASS_BYTES_CLEANED',sum(p.stat().st_size for p in classes.rglob('*.class')))
 shutil.rmtree(classes)
