package com.modporter.rules.forge1182to1192;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class ItemStackLimitHookOptInTest {
 @TempDir Path root;

 @Test void demandsVerifiedNativeItemRoles() throws Exception {
   var m=Files.write(root.resolve("empty.tsv"),new byte[0]);
   assertThrows(IllegalArgumentException.class,()->admit(m,true));
 }

 @Test void finalClosedLegacySignatureAndExactForwardingBindOnBothStockCompilers() throws Exception {
   var oldManifest=System.getProperty("modporter.test.craftedResultOldManifest");
   var targetManifest=System.getProperty("modporter.test.craftedResultTargetManifest");
   org.junit.jupiter.api.Assumptions.assumeTrue(oldManifest!=null&&targetManifest!=null);
   var old=admit(Path.of(oldManifest),true);
   var target=admit(Path.of(targetManifest),false);
   var f=root.resolve("src/main/java/fixture/Limited.java");Files.createDirectories(f.getParent());
   var s="""
     package fixture;
     import net.minecraft.world.item.Item;
     import net.minecraft.world.item.ItemStack;
     public final class Limited extends Item {
       public Limited(){super(new Item.Properties());}
       @Override public int getItemStackLimit(ItemStack stack) {
         return stack.m_41782_() ? 1 : 8;
       }
     }
     """;
   for(var n:List.of(
     s.replace("public final class Limited","public class Limited"),
     s.replace("? 1 : 8","? 1 : 256"),
     s.replace("return stack", "System.out.println(stack); return stack"),
     s.replace("public Limited()", "public int getMaxStackSize(ItemStack s){return 64;} public Limited()")
   )){
     Files.writeString(f,n);
     var a=HistoricJavaAttribution.compile(root,old,HistoricJavaAttribution.freezeAnchored(root),true,"legacy stack limit negative",u->TypedItemStackLimitHookReview.inspect(u,false));
     need(a.edits().isEmpty()&&!a.refusals().isEmpty(),a);
   }
   Files.writeString(f,s);
   var g=HistoricJavaAttribution.freezeAnchored(root);
   var o=HistoricJavaAttribution.compile(root,old,g,true,"legacy stack limit positive",u->TypedItemStackLimitHookReview.inspect(u,false));
   need(o.edits().size()==2&&o.refusals().isEmpty()&&o.identities().size()==1,o);
   var out=new StringBuilder(s);
   for(var e:o.edits().stream().sorted(Comparator.comparingInt(TypedItemStackLimitHookReview.Edit::start).reversed()).toList())out.replace(e.start(),e.end(),e.after());
   var one=o.edits().get(0);
   var m=HistoricJavaAttribution.compilePostimage(root,target,g,Map.of(one.path(),new HistoricJavaAttribution.Postimage(one.sha(),out.toString())),"native target stack limit positive",u->TypedItemStackLimitHookReview.inspect(u,true));
   need(m.edits().isEmpty()&&m.refusals().isEmpty()&&o.identities().equals(m.identities()),m);
   need(out.toString().contains("getItemStackLimit(ItemStack stack)"),out);
 }
 private static List<Path> admit(Path m,boolean old)throws Exception{
   var sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(m)));
   return HistoricRegistryAndTickClasspath.admitItemStackLimitBridge(m,sha,old);
 }
 private static void need(boolean b,Object detail){assertTrue(b,()->detail.toString());}
}
