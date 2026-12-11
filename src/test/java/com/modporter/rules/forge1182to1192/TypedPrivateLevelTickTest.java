package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateLevelTickTest {
    private static final TypedEntityJoinCallbackReview.Scope MODE=TypedEntityJoinCallbackReview.Scope.LEVEL_TICK;
    @TempDir Path temporary;

    @Test void aDigestCannotAuthorizeMissingOrUnknownRoles() throws Exception {
        Path proof=temporary.resolve("manifest.tsv");
        Files.writeString(proof,"");
        var pinned=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(proof)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->LevelTickRoleClasspath.admit(proof,"0".repeat(64),true))
            .getMessage().contains("manifest digest mismatch"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->LevelTickRoleClasspath.admit(proof,pinned,true))
            .getMessage().contains("Missing private level tick compile role"));
    }

    @Test void complementaryAuthoritiesCanonicalizeOnlyTheReviewedNamedPairOrder() {
        Path a=temporary.resolve("enchantment"), b=temporary.resolve("tick");
        Path patch=temporary.resolve("patch"), vanilla=temporary.resolve("base");
        Path forge=temporary.resolve("forge"), bus=temporary.resolve("bus");
        var first=List.of(a,b,patch,vanilla,forge,bus);
        assertTrue(HistoricRegistryAndTickClasspath.complementary(first,List.of(b,a,patch,vanilla,forge,bus)));
        assertFalse(HistoricRegistryAndTickClasspath.complementary(first,List.of(b,a,patch,vanilla,bus,forge)));
        assertFalse(HistoricRegistryAndTickClasspath.complementary(first,List.of(b,b,patch,vanilla,forge,bus)));
        assertFalse(HistoricRegistryAndTickClasspath.complementary(first,List.of(b,a,patch,vanilla,forge)));
    }

    @Test void nativeTypedOnlyKeepsExistingReceiveCanceledAndServerGuardWhenSdkSupplied() throws Exception {
        String property=System.getProperty("modporter.test.forge1192.levelTickLegacySdk");
        assumeTrue(property!=null,"optional exact approved Forge 40.2 compiler manifest");
        Path descriptor=Path.of(property).toRealPath();
        String pinned=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(descriptor)));
        List<Path> cp=LevelTickRoleClasspath.admit(descriptor,pinned,true);
        assertTrue(classify(cp,body("true","event.world instanceof ServerLevel world")).get(0).closed());
        assertTrue(classify(cp,body("false","event.world instanceof ServerLevel world")).get(0).reason().contains("receiveCanceled=true"));
        assertTrue(classify(cp,body("true","event.phase==TickEvent.Phase.START")).get(0).reason().contains("initial ServerLevel"));
    }

    private List<TypedEntityJoinCallbackReview.Callback> classify(List<Path> cp,String source) throws Exception {
        Path root=Files.createTempDirectory(temporary,"case");
        Files.writeString(root.resolve("Harness.java"),source);
        return HistoricJavaAttribution.compile(root,cp,HistoricJavaAttribution.freezeAnchored(root),true,
            "native test source must compile before classification",u->TypedEntityJoinCallbackReview.review(u,false,MODE));
    }

    private static String body(String accept,String guard) {
        return """
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.TickEvent;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraft.server.level.ServerLevel;
            class Harness {
                static void add(){
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, RECEPTION, TickEvent.WorldTickEvent.class, Harness::tick);
                }
                private static void tick(TickEvent.WorldTickEvent event) {
                    if(GUARD)System.out.println(event.world);
                }
            }
            """.replace("RECEPTION",accept).replace("GUARD",guard);
    }
}
