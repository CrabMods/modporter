package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedNativeCallbackBatchTest {
    @TempDir Path root;

    @Test void sharedGraphsStillCheckBothCohortsAndRejectChangedOriginal() throws Exception {
        var old=manifest("Old");
        var target=manifest("Target");
        seed();
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var requests=profiles(old,target,old,target);
        var inspected=TypedEntityJoinCallbackOptIn.Companion.inspectPeers(root,graph,requests);
        assertEquals(1,inspected.getOriginalCompilations());
        assertEquals(2,inspected.getPlans().size());
        var post=new TreeMap<String,HistoricJavaAttribution.Postimage>();
        for(var plan:inspected.getPlans().values()){
            var callbacks=plan.getCallbacks();
            assertEquals(1,callbacks.size());
            assertTrue(callbacks.get(0).closed());
            var spans=new ArrayList<>(callbacks.get(0).shapeSpans());
            assertFalse(spans.isEmpty());
            spans.sort(Comparator.comparingInt(TypedEntityJoinCallbackReview.Span::start).reversed());
            var path=spans.get(0).path();
            var text=new StringBuilder(Files.readString(root.resolve(path)));
            for(var edit:spans){
                assertEquals(path,edit.path());
                assertEquals(edit.before(),text.substring(edit.start(),edit.end()));
                text.replace(edit.start(),edit.end(),edit.after());
            }
            post.put(path,new HistoricJavaAttribution.Postimage(spans.get(0).digest(),text.toString()));
        }
        assertEquals(1,TypedEntityJoinCallbackOptIn.Companion.verifyPeers(root,graph,requests,inspected.getPlans(),post));
        Files.writeString(root.resolve("EffectProof.java"),Files.readString(root.resolve("EffectProof.java"))+"// unrelated edit\n");
        assertThrows(IllegalArgumentException.class,()->TypedEntityJoinCallbackOptIn.Companion.verifyPeers(root,graph,requests,inspected.getPlans(),post));
    }

    @Test void independentlyAdmittedOrderDifferencesAndWrongAuthorityNeverShare() throws Exception {
        var old=manifest("Old");
        var target=manifest("Target");
        seed();
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var changed=Files.readAllLines(old);
        assertTrue(changed.size()>8);
        java.util.Collections.swap(changed,changed.size()-1,changed.size()-2);
        var alternative=root.resolve("alternate-order.tsv");
        Files.write(alternative,changed);
        var distinct=TypedEntityJoinCallbackOptIn.Companion.inspectPeers(root,graph,profiles(old,target,alternative,target));
        assertEquals(2,distinct.getOriginalCompilations());
        var broken=profiles(old,target,old,target).get(0);
        var scope=TypedEntityJoinCallbackReview.Scope.EFFECT_ADDED;
        var wrong=new TypedEntityJoinCallbackOptIn("0".repeat(64)+"\t"+old+"\t"+sha(target)+"\t"+target,scope);
        var requests=List.of(broken,new TypedEntityJoinCallbackOptIn.Request("effect","effect proof",wrong));
        var rejected=assertThrows(IllegalArgumentException.class,()->TypedEntityJoinCallbackOptIn.Companion.inspectPeers(root,graph,requests));
        assertTrue(rejected.getMessage().contains("effect proof"));
        assertTrue(rejected.getMessage().contains("manifest digest mismatch"));
        assertEquals(graph,HistoricJavaAttribution.freezeAnchored(root));
    }

    private List<TypedEntityJoinCallbackOptIn.Request> profiles(Path first,Path firstTarget,Path second,Path secondTarget)throws Exception {
        return List.of(request("tracking",first,firstTarget,TypedEntityJoinCallbackReview.Scope.PLAYER_TRACKING),
            request("effect",second,secondTarget,TypedEntityJoinCallbackReview.Scope.EFFECT_ADDED));
    }
    private TypedEntityJoinCallbackOptIn.Request request(String id,Path o,Path t,TypedEntityJoinCallbackReview.Scope scope)throws Exception {
        var profile=new TypedEntityJoinCallbackOptIn(sha(o)+"\t"+o+"\t"+sha(t)+"\t"+t,scope);
        return new TypedEntityJoinCallbackOptIn.Request(id,id+" proof",profile);
    }
    private Path manifest(String side)throws Exception {
        String configured=System.getProperty("modporter.test.forge1192.callbackBatch"+side);
        assumeTrue(configured!=null,"optional exact released Forge callback compiler manifest");
        return Path.of(configured).toRealPath();
    }
    private String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
    private void seed()throws Exception {
        Files.writeString(root.resolve("TrackingProof.java"),"""
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.entity.player.PlayerEvent.StartTracking;
            import net.minecraftforge.eventbus.api.EventPriority;
            final class TrackingProof {
                static void register(){
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,StartTracking.class,TrackingProof::on);
                }
                private static void on(StartTracking e){
                    if(e.getClass()==StartTracking.class && e.getPlayer() instanceof ServerPlayer)
                        System.out.println(e.getTarget());
                }
            }
            """);
        Files.writeString(root.resolve("EffectProof.java"),"""
            import net.minecraft.server.level.ServerLevel;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.event.entity.living.PotionEvent.PotionAddedEvent;
            import net.minecraftforge.eventbus.api.EventPriority;
            final class EffectProof {
                static void register(){
                    MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,PotionAddedEvent.class,EffectProof::on);
                }
                private static void on(PotionAddedEvent e){
                    if(e.getClass()==PotionAddedEvent.class && e.getEntityLiving().level instanceof ServerLevel)
                        System.out.println(e.getPotionEffect().getDuration());
                }
            }
            """);
    }
}
