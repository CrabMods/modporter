package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateStartTrackingTest {
    @TempDir Path root;

    @Test void trackingOptInCannotFallThroughToLegacyButDoesNotTurnOffRelatedLoginScope() throws Exception {
        Path changed=root.resolve("src/main/java/Fallback.java");
        Files.createDirectories(changed.getParent());
        String source="""
            import net.minecraftforge.event.entity.player.PlayerEvent;
            class Fallback {
                public void tracking(PlayerEvent.StartTracking p){System.out.println(p.getPlayer());}
                public void login(PlayerEvent.PlayerLoggedInEvent p){System.out.println(p.getPlayer());}
            }
            """;
        Files.writeString(changed,source);
        ForgeEventAccessors.Companion.withVerifiedCallbackProfiles(false,false,null,false,true).apply(root);
        var selected=Files.readString(changed);
        assertTrue(selected.contains("tracking(PlayerEvent.StartTracking p){System.out.println(p.getPlayer());}"));
        assertTrue(selected.contains("login(PlayerEvent.PlayerLoggedInEvent p){System.out.println(p.getEntity());}"));
        Files.writeString(changed,source);
        new ForgeEventAccessors().apply(root);
        assertTrue(Files.readString(changed).contains("tracking(PlayerEvent.StartTracking p){System.out.println(p.getEntity());}"));
    }

    @Test void exactNativeStartTrackingRequiresOriginalTypedActorAndDoesNotRebindOldEntityGetter() throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.startTrackingLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge40.2 compiler manifest");
        Path manifest=Path.of(configured).toRealPath();
        var proof=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifest)));
        var cp=HistoricRegistryAndTickClasspath.admitTracking(manifest,proof,true);
        assertTrue(reduce(cp,"true","e.getClass()==PlayerEvent.StartTracking.class && ","e.getTarget()").closed());
        assertTrue(reduce(cp,"false","e.getClass()==PlayerEvent.StartTracking.class && ","e.getTarget()").reason().contains("receiveCanceled=true"));
        assertTrue(reduce(cp,"true","","e.getTarget()").reason().contains("exact stock class"));
        assertTrue(reduce(cp,"true","e.getClass()==PlayerEvent.StartTracking.class && ","e.getEntity()").reason().contains("accessor"));
    }

    private TypedEntityJoinCallbackReview.Callback reduce(List<Path> cp,String accepted,String exact,String payload) throws Exception {
        Path dir=Files.createTempDirectory(root,"typed");
        Files.writeString(dir.resolve("Fixture.java"),"""
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.event.entity.player.PlayerEvent;
            import net.minecraft.server.level.ServerPlayer;
            class Fixture {
                static void install(){
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,RECEIVE,PlayerEvent.StartTracking.class,Fixture::track);
                }
                private static void track(PlayerEvent.StartTracking e){
                    if(EXACT e.getPlayer() instanceof ServerPlayer actor) System.out.println(PAYLOAD);
                }
            }
            """.replace("RECEIVE",accepted).replace("EXACT",exact).replace("PAYLOAD",payload));
        return HistoricJavaAttribution.compile(dir,cp,HistoricJavaAttribution.freezeAnchored(dir),true,
            "native stock tracking fixture did not attribute",
            units->TypedEntityJoinCallbackReview.review(units,false,TypedEntityJoinCallbackReview.Scope.PLAYER_TRACKING)).get(0);
    }
}
