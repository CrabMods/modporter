package com.modporter.rules.forge1182to1192;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class PrivateCraftRemainderOptInTest {
 @TempDir Path root;

 @Test void requiresVerifiedNativeOperands() throws Exception {
   var m=Files.write(root.resolve("empty.tsv"),new byte[0]);
   var sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(m)));
   assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitPrivateCraftRemainder(m,sha,true));
 }

 @Test void exactPrivatePairAndInternalCallBindOnBothStockCompilers() throws Exception {
   var o=System.getProperty("modporter.test.craftedResultOldManifest");
   var n=System.getProperty("modporter.test.craftedResultTargetManifest");
   org.junit.jupiter.api.Assumptions.assumeTrue(o!=null&&n!=null);
   var old=admit(Path.of(o),true);
   var target=admit(Path.of(n),false);
   var src=root.resolve("src/main/java/fixture/Module.java");Files.createDirectories(src.getParent());
   var s="""
     package fixture;
     import net.minecraft.world.item.Item;
     import net.minecraft.world.item.ItemStack;
     public final class Module {
       private static final class Token extends Item {
         Token(){super(new Item.Properties());}
         @Override public boolean hasContainerItem(ItemStack input){return input!=null;}
         @Override public ItemStack getContainerItem(ItemStack input){
           return this.hasContainerItem(input)?input:null;
         }
       }
     }
     """;
   for(var negative:List.of(
      s.replace("private static final class Token","public static class Token"),
      s.replace("    @Override public boolean hasContainerItem(ItemStack input){return input!=null;}",""),
      s.replace("this.hasContainerItem(input)","((java.util.function.Predicate<ItemStack>)this::hasContainerItem).test(input)"),
      s.replace("public final class Module {","public final class Module { static ItemStack read(ItemStack foreign){return foreign.getContainerItem();}"),
      s.replace("public final class Module {","public final class Module { static Object external(){return Token.class.getDeclaredMethods();}")
   )){
     Files.writeString(src,negative);
     var a=HistoricJavaAttribution.compile(root,old,HistoricJavaAttribution.freezeAnchored(root),true,"native old negative",u->TypedPrivateCraftRemainderReview.inspect(u,false));
     require(a.edits().isEmpty()&&!a.holds().isEmpty()&&Files.readString(src).equals(negative),a);
   }
   Files.writeString(src,s);
   var graph=HistoricJavaAttribution.freezeAnchored(root);
   var plan=HistoricJavaAttribution.compile(root,old,graph,true,"native old positive",u->TypedPrivateCraftRemainderReview.inspect(u,false));
   require(plan.edits().size()==3&&plan.holds().isEmpty()&&plan.identities().size()==1,plan);
   var out=new StringBuilder(s);for(var edit:plan.edits().stream().sorted(Comparator.comparingInt(TypedPrivateCraftRemainderReview.Edit::start).reversed()).toList())out.replace(edit.start(),edit.end(),edit.after());
   require(out.toString().equals(s.replace("hasContainerItem","hasCraftingRemainingItem").replace("getContainerItem","getCraftingRemainingItem")),out);
   var one=plan.edits().get(0);
   var newer=HistoricJavaAttribution.compilePostimage(root,target,graph,Map.of(one.file(),new HistoricJavaAttribution.Postimage(one.sha(),out.toString())),"native target positive",u->TypedPrivateCraftRemainderReview.inspect(u,true));
   require(newer.edits().isEmpty()&&newer.holds().isEmpty()&&newer.identities().equals(plan.identities()),newer);
 }
 private static List<Path> admit(Path m,boolean old)throws Exception{
   var sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(m)));
   return HistoricRegistryAndTickClasspath.admitPrivateCraftRemainder(m,sha,old);
 }
 private static void require(boolean b,Object detail){assertTrue(b,()->detail.toString());}
}
