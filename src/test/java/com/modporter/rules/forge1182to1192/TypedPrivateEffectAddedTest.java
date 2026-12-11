package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedPrivateEffectAddedTest {
    @TempDir Path root;
    private static final String GUARD="e.getClass()==PotionEvent.PotionAddedEvent.class && e.getEntityLiving().level instanceof ServerLevel";
    private static final String OBSERVE="System.out.println(e.getOldPotionEffect()==null ? e.getPotionEffect().getAmplifier() : e.getOldPotionEffect().getDuration());";

    @Test void ordinaryAddedNativeScalarAndNullableEvidence() throws Exception {
        var manifest=manifest();
        var cp=HistoricRegistryAndTickClasspath.admitEffectAdded(manifest,sha(manifest),true);
        assertTrue(reduce(cp,"true",GUARD,OBSERVE).closed());
        assertTrue(reduce(cp,"true",GUARD,"System.out.println(e.getPotionSource()==null);").closed());
        assertTrue(reduce(cp,"false",GUARD,OBSERVE).reason().contains("receiveCanceled=true"));
        assertTrue(reduce(cp,"true",GUARD+" level",OBSERVE).reason().contains("unbound ServerLevel"));
        assertTrue(reduce(cp,"true",GUARD,"System.out.println(e.getPotionEffect());").reason().contains("native duration/amplifier"));
        assertTrue(reduce(cp,"true",GUARD,"System.out.println(e.getPotionSource());").reason().contains("native duration/amplifier"));
        assertTrue(reduce(cp,"true",GUARD,"System.out.println(PotionEvent.PotionApplicableEvent.class);"+OBSERVE).reason().contains("Whole-source"));
    }

    @Test void effectProjectionCannotBeAbsentOrReordered() throws Exception {
        var manifest=manifest();var rows=Files.readAllLines(manifest);
        var named=rows.stream().filter(r->r.endsWith("/effect-added-named-server-compile.jar")).findFirst().orElseThrow();
        assertTrue(rows.remove(named));
        var omitted=root.resolve("omitted.tsv");Files.write(omitted,rows);
        var missing=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitEffectAdded(omitted,sha(omitted),true));
        assertTrue(missing.getMessage().contains("missing verified MobEffectInstance"));
        rows.add(named);var moved=root.resolve("moved.tsv");Files.write(moved,rows);
        var ordered=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitEffectAdded(moved,sha(moved),true));
        assertTrue(ordered.getMessage().contains("effect projection must follow"));
    }

    private Path manifest() throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.effectAddedLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 Added compiler manifest");
        return Path.of(configured).toRealPath();
    }
    private String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
    private TypedEntityJoinCallbackReview.Callback reduce(List<Path> cp,String receive,String guard,String body)throws Exception {
        Path dir=Files.createTempDirectory(root,"typed");
        Files.writeString(dir.resolve("Fixture.java"),"""
            import net.minecraft.server.level.ServerLevel;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.entity.living.PotionEvent;
            import net.minecraftforge.eventbus.api.EventPriority;
            class Fixture {
               static void load(){
                   MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,RECEIVE,PotionEvent.PotionAddedEvent.class,Fixture::observe);
               }
               private static void observe(PotionEvent.PotionAddedEvent e){
                   if(GUARD){ACTION}
               }
            }
            """.replace("RECEIVE",receive).replace("GUARD",guard).replace("ACTION",body));
        return HistoricJavaAttribution.compile(dir,cp,HistoricJavaAttribution.freezeAnchored(dir),true,
            "native stock Added observer did not attribute",
            units->TypedEntityJoinCallbackReview.review(units,false,TypedEntityJoinCallbackReview.Scope.EFFECT_ADDED)).get(0);
    }
}
