package com.modporter.rules.forge1182to1192;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class FreshModelDataOptInTest {
 @TempDir Path root;

 @Test void demandsVerifiedModelContainerRoles() throws Exception {
   var m=Files.write(root.resolve("empty.tsv"),new byte[0]);
   assertThrows(IllegalArgumentException.class,()->admit(m,true));
 }

 @Test void preservesFreshLocalIdentityUsingTheTwoNativeModelContainers() throws Exception {
   var oldManifest=System.getProperty("modporter.test.craftedResultOldManifest");
   var targetManifest=System.getProperty("modporter.test.craftedResultTargetManifest");
   org.junit.jupiter.api.Assumptions.assumeTrue(oldManifest!=null&&targetManifest!=null);
   var old=admit(Path.of(oldManifest),true);
   var target=admit(Path.of(targetManifest),false);
   var f=root.resolve("src/main/java/fixture/LocalModel.java");Files.createDirectories(f.getParent());
   var s="""
     package fixture;
     import net.minecraftforge.client.model.data.IModelData;
     import net.minecraftforge.client.model.data.ModelDataMap;
     import net.minecraftforge.client.model.data.ModelProperty;
     public final class LocalModel {
       public static String calculate(String before,String after) {
         final ModelProperty<String> slot=new ModelProperty<>();
         IModelData data=new ModelDataMap.Builder().withInitial(slot,before).withInitial(slot,after).build();
         return data.hasProperty(slot)?data.getData(slot):"missing";
       }
     }
     """;
   for(var n:List.of(
     s.replace("new ModelProperty<>()","new ModelProperty<>(x->x!=null)"),
     s.replace("return data.hasProperty", "System.out.println(data); return data.hasProperty"),
     s.replace("return data.hasProperty", "System.out.println(slot); return data.hasProperty"),
     s.replace("IModelData data=new ModelDataMap.Builder().withInitial(slot,before).withInitial(slot,after).build();","var prior=new ModelDataMap.Builder().withInitial(slot,before); IModelData data=prior.build(); prior.withInitial(slot,after);"),
     s.replace("return data.hasProperty(slot)?data.getData(slot):\"missing\";", "return ((java.util.function.Supplier<String>)()->data.getData(slot)).get();"),
     s.replace("final ModelProperty<String> slot=new ModelProperty<>();","").replace("public final class LocalModel {","public final class LocalModel { private static final ModelProperty<String> slot=new ModelProperty<>();")
   )){
     Files.writeString(f,n);
     var a=HistoricJavaAttribution.compile(root,old,HistoricJavaAttribution.freezeAnchored(root),true,"legacy negative model data",u->TypedFreshModelDataReview.inspect(u,false));
     need(a.edits().isEmpty()&&!a.holds().isEmpty(),a);
   }
   Files.writeString(f,s);
   var g=HistoricJavaAttribution.freezeAnchored(root);
   var o=HistoricJavaAttribution.compile(root,old,g,true,"legacy positive model data",u->TypedFreshModelDataReview.inspect(u,false));
   need(o.edits().size()==8&&o.holds().isEmpty()&&o.identities().size()==1,o);
   var out=new StringBuilder(s);
   for(var e:o.edits().stream().sorted(Comparator.comparingInt(TypedFreshModelDataReview.Edit::start).reversed()).toList())out.replace(e.start(),e.end(),e.after());
   var one=o.edits().get(0);
   var m=HistoricJavaAttribution.compilePostimage(root,target,g,Map.of(one.file(),new HistoricJavaAttribution.Postimage(one.sha(),out.toString())),"native target model data",u->TypedFreshModelDataReview.inspect(u,true));
   need(m.edits().isEmpty()&&m.holds().isEmpty()&&o.identities().equals(m.identities()),m);
 }
 private static List<Path> admit(Path m,boolean old)throws Exception{
   var sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(m)));
   return HistoricRegistryAndTickClasspath.admitFreshModelData(m,sha,old);
 }
 private static void need(boolean b,Object detail){assertTrue(b,()->detail.toString());}
}
