package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateCloneIntPersistenceTest {
    @TempDir Path root;
    private static final String COPY="e.getPlayer().getPersistentData().putInt(\"score\",e.getOriginal().getPersistentData().getInt(\"score\"));";
    private static final String GUARD="e.getClass()==PlayerEvent.Clone.class && e.getPlayer() instanceof ServerPlayer";

    @Test void onlyPairedNativeIntegerCopiesAreAdmitted() throws Exception {
        var manifest=manifest();
        var cp=HistoricRegistryAndTickClasspath.admitClone(manifest,sha(manifest),true);
        assertTrue(reduce(cp,"true",GUARD,COPY).closed());
        assertTrue(reduce(cp,"false",GUARD,COPY).reason().contains("receiveCanceled=true"));
        assertTrue(reduce(cp,"true",GUARD+" leaked",COPY).reason().contains("unbound ServerPlayer"));
        assertTrue(reduce(cp,"true",GUARD,COPY.replace("getInt(\"score\")","getInt(\"unpaired\")")).reason().contains("same-literal int"));
        assertTrue(reduce(cp,"true",GUARD,COPY.replace("score","PlayerPersisted")).reason().contains("same-literal int"));
        assertTrue(reduce(cp,"true",GUARD,COPY.replace("putInt(","put(").replace("getInt(","get(")).reason().contains("non-scalar tags"));
        assertTrue(reduce(cp,"true",GUARD,COPY.replaceFirst("getPlayer","getEntity")).reason().contains("event accessor"));
        assertTrue(reduce(cp,"true",GUARD,"System.out.println(e.isWasDeath());").reason().contains("no witnessed"));
    }

    @Test void cloneRequiresTheExactOrderedCompoundRole() throws Exception {
        var manifest=manifest();var rows=Files.readAllLines(manifest);
        var projection=rows.stream().filter(r->r.endsWith("/clone-persistent-named-server-compile.jar")).findFirst().orElseThrow();
        assertTrue(rows.remove(projection));
        Path absent=root.resolve("absent.tsv");Files.write(absent,rows);
        var noRole=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitClone(absent,sha(absent),true));
        assertTrue(noRole.getMessage().contains("missing verified CompoundTag"));
        rows.add(projection);
        Path moved=root.resolve("moved.tsv");Files.write(moved,rows);
        var wrong=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitClone(moved,sha(moved),true));
        assertTrue(wrong.getMessage().contains("CompoundTag projection must follow"));
    }

    private Path manifest() throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.cloneLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 clone compiler manifest");
        return Path.of(configured).toRealPath();
    }
    private String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
    private TypedEntityJoinCallbackReview.Callback reduce(List<Path> cp,String receive,String guard,String body)throws Exception {
        Path dir=Files.createTempDirectory(root,"typed");
        Files.writeString(dir.resolve("Fixture.java"),"""
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.entity.player.PlayerEvent;
            import net.minecraftforge.eventbus.api.EventPriority;
            class Fixture {
               static void init(){
                   MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,RECEIVE,PlayerEvent.Clone.class,Fixture::handle);
               }
               private static void handle(PlayerEvent.Clone e){
                   if(GUARD){ACTION}
               }
            }
            """.replace("RECEIVE",receive).replace("GUARD",guard).replace("ACTION",body));
        return HistoricJavaAttribution.compile(dir,cp,HistoricJavaAttribution.freezeAnchored(dir),true,
            "native stock clone fixture did not attribute",
            units->TypedEntityJoinCallbackReview.review(units,false,TypedEntityJoinCallbackReview.Scope.PLAYER_CLONE)).get(0);
    }
}
