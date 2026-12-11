package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateEntityLeaveTest {
    @TempDir Path root;
    @Test void checkedRoleMustIncludeEntityAndRemovalReason() throws Exception {
        Path p=root.resolve("empty.tsv");
        Files.writeString(p,"");
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitLeave(p,digest(p),true))
            .getMessage().contains("missing verified Entity/RemovalReason"));
    }

    @Test void oldNativeReasonAndPayloadOnlyWhenStockRoleIsClosed() throws Exception {
        String option=System.getProperty("modporter.test.forge1192.entityLeaveLegacySdk");
        assumeTrue(option!=null,"optional Forge 40.2.0 named level and entity manifest");
        Path path=Path.of(option).toRealPath();
        var cp=HistoricRegistryAndTickClasspath.admitLeave(path,digest(path),true);
        assertTrue(classify(cp,"true","e.getClass()==EntityLeaveWorldEvent.class && ","").closed());
        assertTrue(classify(cp,"false","e.getClass()==EntityLeaveWorldEvent.class && ","").reason().contains("receiveCanceled=true"));
        assertTrue(classify(cp,"true","","").reason().contains("existing exact stock class check"));
        assertTrue(classify(cp,"true","e.getClass()==EntityLeaveWorldEvent.class && ",
            "CompletableFuture.runAsync(()->System.out.println(e.getEntity()));").reason().contains("event handle escapes"));
    }

    private TypedEntityJoinCallbackReview.Callback classify(List<Path> cp,String accepts,String guard,String extra) throws Exception {
        Path dir=Files.createTempDirectory(root,"case");
        Files.writeString(dir.resolve("Observe.java"),"""
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity.RemovalReason;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.event.entity.EntityLeaveWorldEvent;
            class Observe {
                static void add() {
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,ACCEPTS,EntityLeaveWorldEvent.class,Observe::left);
                }
                private static void left(EntityLeaveWorldEvent e) {
                    if(CHECK e.getWorld() instanceof ServerLevel server &&
                       e.getEntity().getRemovalReason()==RemovalReason.CHANGED_DIMENSION) {
                        System.out.println(e.getEntity());
                        OPTIONAL
                    }
                }
            }
            """.replace("ACCEPTS",accepts).replace("CHECK",guard).replace("OPTIONAL",extra));
        return HistoricJavaAttribution.compile(dir,cp,HistoricJavaAttribution.freezeAnchored(dir),true,
            "actual native leave fixture did not attribute",
            u->TypedEntityJoinCallbackReview.review(u,false,TypedEntityJoinCallbackReview.Scope.ENTITY_LEAVE)).get(0);
    }

    private static String digest(Path p) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}
