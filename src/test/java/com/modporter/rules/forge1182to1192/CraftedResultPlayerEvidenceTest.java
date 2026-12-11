package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CraftedResultPlayerEvidenceTest {
    @TempDir Path work;
    private static final String CLOSED="""
        package fixture;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.event.entity.player.PlayerEvent.ItemCraftedEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        import net.minecraft.world.entity.player.Player;
        public final class Callback {
            private static void install() {
                MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, true, ItemCraftedEvent.class, Callback::observe);
            }
            private static void observe(ItemCraftedEvent event) {
                if (event.getClass() != ItemCraftedEvent.class) return;
                Player actor = event.getPlayer();
                if (actor == null) throw new AssertionError(event.getCrafting());
            }
        }
        """;

    @Test void rejectsEvenWellFormedEmptyOrMisboundManifest() throws Exception {
        var p=work.resolve("empty.tsv");
        Files.write(p,new byte[0]);
        var exact=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitCraftResult(p,exact,true))
            .getMessage().contains("Missing"));
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitCraftResult(p,"0".repeat(64),true))
            .getMessage().contains("digest"));
    }

    @Test void verifiedHistoricalAndProjectedActorsWhenOperatorSuppliesStockRoles() throws Exception {
        var oldPath=System.getProperty("modporter.test.craftedResultOldManifest");
        var targetPath=System.getProperty("modporter.test.craftedResultTargetManifest");
        org.junit.jupiter.api.Assumptions.assumeTrue(oldPath!=null&&targetPath!=null,
            "Forge native role manifests are not staged by this checkout");
        Path o=Path.of(oldPath), t=Path.of(targetPath);
        var old=HistoricRegistryAndTickClasspath.admitCraftResult(o,hash(o),true);
        var target=HistoricRegistryAndTickClasspath.admitCraftResult(t,hash(t),false);
        Path project=work.resolve("project");
        Path src=project.resolve("src/main/java/fixture/Callback.java");
        Files.createDirectories(src.getParent());
        for(String negative:List.of(
            CLOSED.replace("if (event.getClass() != ItemCraftedEvent.class) return;",""),
            CLOSED.replace("EventPriority.NORMAL, true","EventPriority.NORMAL, false"),
            CLOSED.replace("private static void observe","public static void observe"),
            CLOSED.replace("Player actor = event.getPlayer();","event.isCanceled(); Player actor = event.getPlayer();"),
            CLOSED.replace("Player actor = event.getPlayer();",
                "java.util.function.Supplier<Player> deferred = () -> event.getPlayer(); Player actor = deferred.get();")
        )){
            Files.writeString(src,negative);
            var seen=HistoricJavaAttribution.compile(project,old,HistoricJavaAttribution.freezeAnchored(project),true,
                "Actual Forge old fixture failed to attribute", u->TypedCraftResultGetterReview.inspect(u,false));
            assertEquals(1,seen.size());
            assertFalse(seen.get(0).admitted());
            assertTrue(seen.get(0).edits().isEmpty());
            assertEquals(negative,Files.readString(src));
        }

        Files.writeString(src,CLOSED);
        String fingerprint=HistoricJavaAttribution.freezeAnchored(project);
        var orig=HistoricJavaAttribution.compile(project,old,fingerprint,true,
            "Actual Forge old fixture failed to attribute",u->TypedCraftResultGetterReview.inspect(u,false));
        assertEquals(1,orig.size());
        var proof=orig.get(0);
        assertTrue(proof.admitted());
        assertEquals(1,proof.getterCount());
        assertEquals(1,proof.edits().size());
        var edit=proof.edits().get(0);
        assertEquals("getPlayer",CLOSED.substring(edit.start(),edit.end()));
        String post=CLOSED.substring(0,edit.start())+edit.after()+CLOSED.substring(edit.end());
        var targetProof=HistoricJavaAttribution.compilePostimage(project,target,fingerprint,
            Map.of(edit.path(),new HistoricJavaAttribution.Postimage(edit.sha(),post)),
            "Actual Forge target fixture failed to attribute",u->TypedCraftResultGetterReview.inspect(u,true));
        assertEquals(1,targetProof.size());
        assertTrue(targetProof.get(0).admitted());
        assertEquals(1,targetProof.get(0).getterCount());
        assertEquals(CLOSED,Files.readString(src));
    }

    private static String hash(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}
