package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateChunkLifetimeTest {
    @TempDir Path root;

    @Test void scopePinsTheTwoForgeChunkUmbrellas() {
        var s=TypedEntityJoinCallbackReview.Scope.CHUNK_LIFETIME;
        assertEquals("net.minecraftforge.event.world.ChunkEvent",s.oldOwner);
        assertEquals("net.minecraftforge.event.level.ChunkEvent",s.targetOwner);
    }

    @Test void exactStocksRequireTrueListenerAndOnlyTheNativePositionRead() throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.chunkLifetimeLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 chunk compiler manifest");
        Path manifest=Path.of(configured).toRealPath();
        var cp=HistoricRegistryAndTickClasspath.admitChunk(manifest,sha(manifest),true);
        String g="e.getClass()==ChunkEvent.Load.class && e.getWorld() instanceof ServerLevel";
        assertTrue(reduce(cp,"true",g,"ChunkEvent.Load","e.getChunk().getPos()").get(0).closed());
        assertTrue(reduce(cp,"false",g,"ChunkEvent.Load","e.getChunk().getPos()").get(0).reason().contains("receiveCanceled=true"));
        assertTrue(reduce(cp,"true",g+" owner","ChunkEvent.Load","owner").get(0).reason().contains("unbound ServerLevel"));
        assertTrue(reduce(cp,"true",g,"ChunkEvent.Load","e.getChunk()").get(0).reason().contains("live chunk object"));
        assertTrue(reduce(cp,"true",g,"ChunkEvent.Load","e.isCanceled()").get(0).reason().contains("cancellation"));
        assertTrue(reduce(cp,"true","true","ChunkDataEvent.Load","e.getData()").isEmpty());
        assertTrue(reduce(cp,"true","true","ChunkEvent","e.getChunk()").isEmpty());
    }

    @Test void namedChunkProjectionIsMandatoryAndCannotMoveBehindNativeRoles() throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.chunkLifetimeLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 chunk compiler manifest");
        var manifest=Path.of(configured).toRealPath();
        var rows=Files.readAllLines(manifest);
        var paths=HistoricRegistryAndTickClasspath.admitChunk(manifest,sha(manifest),true);
        int position=java.util.stream.IntStream.range(0,paths.size()).filter(i->paths.get(i).getFileName().toString()
            .equals("chunk-lifetime-named-server-compile.jar")).findFirst().orElseThrow();
        String projected=rows.remove(position);
        Path missing=root.resolve("missing.tsv");
        Files.write(missing,rows);
        var a=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitChunk(missing,sha(missing),true));
        assertTrue(a.getMessage().contains("missing verified ChunkAccess/ChunkPos"));
        rows.add(projected);
        Path reordered=root.resolve("reordered.tsv");
        Files.write(reordered,rows);
        var b=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitChunk(reordered,sha(reordered),true));
        assertTrue(b.getMessage().contains("must follow the authorized named projections"));
    }

    private String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }

    private List<TypedEntityJoinCallbackReview.Callback> reduce(List<Path> cp,String receive,String guard,String event,String payload) throws Exception {
        Path dir=Files.createTempDirectory(root,"typed");
        Files.writeString(dir.resolve("Fixture.java"),"""
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.event.world.ChunkEvent;
            import net.minecraftforge.event.world.ChunkDataEvent;
            import net.minecraft.server.level.ServerLevel;
            class Fixture {
                static void install(){
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,RECEIVE,TYPE.class,Fixture::observe);
                }
                private static void observe(TYPE e){
                    if(GUARD) System.out.println(PAYLOAD);
                }
            }
            """.replace("RECEIVE",receive).replace("GUARD",guard).replace("TYPE",event).replace("PAYLOAD",payload));
        return HistoricJavaAttribution.compile(dir,cp,HistoricJavaAttribution.freezeAnchored(dir),true,
            "native stock chunk lifetime fixture did not attribute",
            units->TypedEntityJoinCallbackReview.review(units,false,TypedEntityJoinCallbackReview.Scope.CHUNK_LIFETIME));
    }
}
