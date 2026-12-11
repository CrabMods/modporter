package com.modporter.rules.forge1182to1192;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class BlockPathHookOptInTest {
 @TempDir Path root;

 @Test void demandsVerifiedNativeBlockRoles() throws Exception {
   var m=Files.write(root.resolve("empty.tsv"),new byte[0]);
   assertThrows(IllegalArgumentException.class,()->admit(m,true));
 }

 @Test void finalClosedLegacySignatureAndExactForwardingBindOnBothStockCompilers() throws Exception {
   var oldManifest=System.getProperty("modporter.test.craftedResultOldManifest");
   var targetManifest=System.getProperty("modporter.test.craftedResultTargetManifest");
   org.junit.jupiter.api.Assumptions.assumeTrue(oldManifest!=null&&targetManifest!=null);
   var old=admit(Path.of(oldManifest),true);
   var target=admit(Path.of(targetManifest),false);
   var f=root.resolve("src/main/java/fixture/Hazard.java");Files.createDirectories(f.getParent());
   var s="""
     package fixture;
     import net.minecraft.world.level.block.Block;
     import net.minecraft.world.level.block.state.BlockState;
     import net.minecraft.world.entity.Mob;
     import net.minecraft.world.level.BlockGetter;
     import net.minecraft.core.BlockPos;
     import net.minecraft.world.level.pathfinder.BlockPathTypes;
     public final class Hazard extends Block {
       public Hazard(Properties props){super(props);}
       @Override public BlockPathTypes getAiPathNodeType(BlockState state,BlockGetter world,BlockPos pos,Mob mob) {
         return mob == null ? BlockPathTypes.DAMAGE_CACTUS : BlockPathTypes.STICKY_HONEY;
       }
     }
     """;
   for(var n:List.of(
     s.replace("public final class Hazard","public class Hazard"),
     s.replace("return mob == null ?", "System.out.println(mob); return mob == null ?"),
     s.replace("public Hazard(Properties props)", "public BlockPathTypes getBlockPathType(BlockState state,BlockGetter world,BlockPos pos,Mob mob){ return BlockPathTypes.BLOCKED; } public Hazard(Properties props)")
   )){
     Files.writeString(f,n);
     var a=HistoricJavaAttribution.compile(root,old,HistoricJavaAttribution.freezeAnchored(root),true,"legacy path negative",u->TypedBlockPathHookReview.inspect(u,false));
     need(a.edits().isEmpty()&&!a.refusals().isEmpty(),a);
   }
   Files.writeString(f,s);
   var g=HistoricJavaAttribution.freezeAnchored(root);
   var o=HistoricJavaAttribution.compile(root,old,g,true,"legacy path positive",u->TypedBlockPathHookReview.inspect(u,false));
   need(o.edits().size()==2&&o.refusals().isEmpty()&&o.identities().size()==1,o);
   var out=new StringBuilder(s);
   for(var e:o.edits().stream().sorted(Comparator.comparingInt(TypedBlockPathHookReview.Edit::start).reversed()).toList())out.replace(e.start(),e.end(),e.after());
   var one=o.edits().get(0);
   var m=HistoricJavaAttribution.compilePostimage(root,target,g,Map.of(one.path(),new HistoricJavaAttribution.Postimage(one.sha(),out.toString())),"native target path positive",u->TypedBlockPathHookReview.inspect(u,true));
   need(m.edits().isEmpty()&&m.refusals().isEmpty()&&o.identities().equals(m.identities()),m);
   need(out.toString().contains("getAiPathNodeType(BlockState state,BlockGetter world,BlockPos pos,Mob mob)"),out);
 }
 private static List<Path> admit(Path m,boolean old)throws Exception{
   var sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(m)));
   return HistoricRegistryAndTickClasspath.admitBlockPathBridge(m,sha,old);
 }
 private static void need(boolean b,Object detail){assertTrue(b,()->detail.toString());}
}
