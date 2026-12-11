package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateLevelLifetimeTest {
    @TempDir Path root;

    @Test void approvedDigestAloneCannotApproveMissingLifecycleOwners() throws Exception {
        Path manifest=root.resolve("empty.tsv");
        Files.writeString(manifest,"");
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitLifetime(manifest,digest(manifest),true))
            .getMessage().contains("Missing private level lifetime compile role"));
    }

    @Test void lifecycleBothExactGuardsAndEagerWorldCaptureWithRealOptionalSdk() throws Exception {
        String option=System.getProperty("modporter.test.forge1192.levelLifetimeLegacySdk");
        assumeTrue(option!=null,"real Forge 40.2.0 ordered SDK manifest optional");
        Path manifest=Path.of(option).toRealPath();
        var cp=HistoricRegistryAndTickClasspath.admitLifetime(manifest,digest(manifest),true);
        var load=classify(cp,source("Load"));
        var unload=classify(cp,source("Unload"));
        assertTrue(load.closed()&&unload.closed());
        assertTrue(load.shapeSpans().stream().anyMatch(x->x.before().equals("getWorld")&&x.after().equals("getLevel")));
        var noExact=classify(cp,source("Load").replace("e.getClass()==WorldEvent.Load.class && ",""));
        assertFalse(noExact.closed());
        assertTrue(noExact.reason().contains("existing exact stock class check"));
        var escape=classify(cp,source("Unload").replace("()->consume(payload)","()->consume(e.getWorld())"));
        assertFalse(escape.closed());
        assertTrue(escape.reason().contains("event handle escapes"));
        var cancel=classify(cp,source("Load").replace("NORMAL,true,","NORMAL,false,"));
        assertFalse(cancel.closed());
        assertTrue(cancel.reason().contains("receiveCanceled=true"));
    }

    private TypedEntityJoinCallbackReview.Callback classify(List<Path> cp,String source)throws Exception {
        Path r=Files.createTempDirectory(root,"typed");
        Files.writeString(r.resolve("Harness.java"),source);
        return HistoricJavaAttribution.compile(r,cp,HistoricJavaAttribution.freezeAnchored(r),true,
            "native lifetime source must compile before classification",
            units->TypedEntityJoinCallbackReview.review(units,false,TypedEntityJoinCallbackReview.Scope.LEVEL_LIFETIME)).get(0);
    }

    private static String digest(Path path)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static String source(String event) {
        return """
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.event.world.WorldEvent;

            class Harness {
                static void init() {
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,WorldEvent.PLACEHOLDER.class,Harness::tick);
                }
                private static void tick(WorldEvent.PLACEHOLDER e) {
                    if (e.getClass()==WorldEvent.PLACEHOLDER.class && e.getWorld() instanceof ServerLevel world) {
                        LevelAccessor payload=e.getWorld();
                        CompletableFuture.runAsync(()->consume(payload));
                    }
                }
                private static void consume(LevelAccessor value){}
            }
            """.replace("PLACEHOLDER",event);
    }
}
