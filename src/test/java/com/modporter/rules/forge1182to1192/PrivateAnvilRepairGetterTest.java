package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PrivateAnvilRepairGetterTest {
    @TempDir Path work;
    private static final String BODY="""
        package fixture;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.event.entity.player.AnvilRepairEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        final class Repair {
          private static void install() {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,AnvilRepairEvent.class,Repair::modify);
          }
          private static void modify(AnvilRepairEvent event) {
            if (event.getClass() != AnvilRepairEvent.class) return;
            var player=event.getPlayer();
            var left=event.getItemInput();
            var right=event.getIngredientInput();
            var output=event.getItemResult();
            if (player!=null && left!=right && output!=null) event.setBreakChance(event.getBreakChance()/2f);
          }
        }
        """;

    @Test void missingVerifiedAnvilOwnerRolesEvenWithKnownDigest() throws Exception {
        var m=Files.write(work.resolve("empty.tsv"),new byte[0]);
        var e=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitAnvilRepair(m,sha(m),true));
        assertTrue(e.getMessage().contains("Missing"));
    }

    @Test void stockExactGetterOrderAndNativeCancellationNegative() throws Exception {
        var oldPath=System.getProperty("modporter.test.craftedResultOldManifest");
        var newPath=System.getProperty("modporter.test.craftedResultTargetManifest");
        org.junit.jupiter.api.Assumptions.assumeTrue(oldPath!=null&&newPath!=null,
            "Forge stock manifest files were not supplied");
        var old=Path.of(oldPath);var target=Path.of(newPath);
        var historic=HistoricRegistryAndTickClasspath.admitAnvilRepair(old,sha(old),true);
        var modern=HistoricRegistryAndTickClasspath.admitAnvilRepair(target,sha(target),false);
        var src=work.resolve("src/main/java/fixture/Repair.java");
        Files.createDirectories(src.getParent());
        for(String input:List.of(
            BODY.replace("EventPriority.NORMAL,true","EventPriority.NORMAL,false"),
            BODY.replace("if (event.getClass() != AnvilRepairEvent.class) return;",""),
            BODY.replace("private static void modify","public static void modify"),
            BODY.replace("event.setBreakChance(event.getBreakChance()/2f);","new Thread(() -> event.setBreakChance(1f)).start();"),
            BODY.replace("player!=null &&","event.isCancelable() && player!=null &&")
        )){
            Files.writeString(src,input);
            var obs=HistoricJavaAttribution.compile(work,historic,HistoricJavaAttribution.freezeAnchored(work),true,
                "Native historical negative failed to attribute",u->TypedCraftResultGetterReview.inspectAnvil(u,false));
            assertEquals(1,obs.size());
            assertFalse(obs.get(0).admitted());
            assertTrue(obs.get(0).edits().isEmpty());
            assertEquals(input,Files.readString(src));
        }
        Files.writeString(src,BODY);
        String graph=HistoricJavaAttribution.freezeAnchored(work);
        var originals=HistoricJavaAttribution.compile(work,historic,graph,true,
            "Native historical Anvil fixture failed to attribute",u->TypedCraftResultGetterReview.inspectAnvil(u,false));
        assertEquals(1,originals.size());
        var before=originals.get(0);
        assertTrue(before.admitted());
        assertEquals(List.of("getPlayer","getItemInput","getIngredientInput","getItemResult"),before.getterKeys());
        assertEquals(4,before.edits().size());
        var post=new StringBuilder(BODY);
        for(var s:before.edits().stream().sorted(Comparator.comparingInt(TypedCraftResultGetterReview.Span::start).reversed()).toList()){
            assertEquals(s.before(),post.substring(s.start(),s.end()));
            post.replace(s.start(),s.end(),s.after());
        }
        assertEquals(BODY.replace("getPlayer()","getEntity()").replace("getItemInput()","getLeft()")
            .replace("getIngredientInput()","getRight()").replace("getItemResult()","getOutput()"),post.toString());
        var edit=before.edits().get(0);
        var projected=HistoricJavaAttribution.compilePostimage(work,modern,graph,
            Map.of(edit.path(),new HistoricJavaAttribution.Postimage(edit.sha(),post.toString())),
            "Native target Anvil failed prospective attribution",u->TypedCraftResultGetterReview.inspectAnvil(u,true));
        assertEquals(1,projected.size());
        assertTrue(projected.get(0).admitted());
        assertEquals(before.subscriber(),projected.get(0).subscriber());
        assertEquals(before.getterKeys(),projected.get(0).getterKeys());
        assertEquals(BODY,Files.readString(src));
    }
    private static String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}
