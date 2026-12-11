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

class PrivateDamageStageGetterTest {
    @TempDir Path work;
    private static final String ORIGINAL="""
        package fixture;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.event.entity.living.LivingAttackEvent;
        import net.minecraftforge.event.entity.living.LivingHurtEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        import net.minecraft.world.entity.LivingEntity;
        final class Callbacks {
          private static void install() {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH, false, LivingAttackEvent.class, Callbacks::attack);
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, true, LivingHurtEvent.class, Callbacks::hurt);
          }
          private static void attack(LivingAttackEvent event) {
            if (event.getClass() != LivingAttackEvent.class) return;
            LivingEntity actor=event.getEntityLiving();
            if (actor==null || event.getSource()==null) event.setCanceled(true);
          }
          private static void hurt(LivingHurtEvent event) {
            if (event.getClass() != LivingHurtEvent.class) return;
            LivingEntity actor=event.getEntityLiving();
            if (actor!=null && !event.isCanceled()) event.setAmount(event.getAmount()*0.5f);
          }
        }
        """;

    @Test void rejectsNotEnoughOwnerRolesEvenWithMatchingChecksum() throws Exception {
        var manifest=Files.write(work.resolve("empty.tsv"),new byte[0]);
        var err=assertThrows(IllegalArgumentException.class,
            ()->HistoricRegistryAndTickClasspath.admitDamageActor(manifest,sha(manifest),true));
        assertTrue(err.getMessage().contains("Missing"));
    }

    @Test void actualNativeActorStageIdentitiesAndAtomicReadOnlyPlanning() throws Exception {
        var oldPath=System.getProperty("modporter.test.craftedResultOldManifest");
        var targetPath=System.getProperty("modporter.test.craftedResultTargetManifest");
        org.junit.jupiter.api.Assumptions.assumeTrue(oldPath!=null&&targetPath!=null,
            "Forge physical owner manifests are not staged by this checkout");
        var o=Path.of(oldPath);var t=Path.of(targetPath);
        var old=HistoricRegistryAndTickClasspath.admitDamageActor(o,sha(o),true);
        var target=HistoricRegistryAndTickClasspath.admitDamageActor(t,sha(t),false);
        var source=work.resolve("src/main/java/fixture/Callbacks.java");Files.createDirectories(source.getParent());
        for(var negative:List.of(
            ORIGINAL.replace("private static void attack","public static void attack"),
            ORIGINAL.replace("if (event.getClass() != LivingHurtEvent.class) return;",""),
            ORIGINAL.replace("event.setAmount(event.getAmount()*0.5f);","new Thread(() -> event.setAmount(3f)).start();"),
            ORIGINAL.replace("Callbacks::hurt);","Callbacks::hurt);\n    MinecraftForge.EVENT_BUS.addListener(EventPriority.LOW, false, LivingHurtEvent.class, Callbacks::hurt);")
        )){
            Files.writeString(source,negative);
            var rows=HistoricJavaAttribution.compile(work,old,HistoricJavaAttribution.freezeAnchored(work),true,
                "Cannot attribute actual legacy negative",u->TypedCraftResultGetterReview.inspectDamage(u,false));
            assertTrue(rows.stream().anyMatch(r->!r.admitted()&&r.edits().isEmpty()));
            assertEquals(negative,Files.readString(source));
        }
        Files.writeString(source,ORIGINAL);
        var graph=HistoricJavaAttribution.freezeAnchored(work);
        var rows=HistoricJavaAttribution.compile(work,old,graph,true,"Cannot attribute actual legacy positives",
            u->TypedCraftResultGetterReview.inspectDamage(u,false));
        assertEquals(2,rows.size());
        assertTrue(rows.stream().allMatch(r->r.admitted()&&r.getterCount()==1&&r.edits().size()==1));
        var spots=rows.stream().flatMap(r->r.edits().stream()).sorted(
            Comparator.comparingInt(TypedCraftResultGetterReview.Span::start).reversed()).toList();
        var next=new StringBuilder(ORIGINAL);
        for(var s:spots){
            assertEquals(s.before(),next.substring(s.start(),s.end()));
            next.replace(s.start(),s.end(),s.after());
        }
        assertEquals(ORIGINAL.replace(".getEntityLiving()",".getEntity()"),next.toString());
        var first=spots.get(0);
        var post=HistoricJavaAttribution.compilePostimage(work,target,graph,
            Map.of(first.path(),new HistoricJavaAttribution.Postimage(first.sha(),next.toString())),
            "Cannot attribute actual target positives",u->TypedCraftResultGetterReview.inspectDamage(u,true));
        assertEquals(rows.stream().map(TypedCraftResultGetterReview.Observation::subscriber).toList(),
                     post.stream().map(TypedCraftResultGetterReview.Observation::subscriber).toList());
        assertTrue(post.stream().allMatch(r->r.admitted()&&r.getterCount()==1&&r.edits().isEmpty()));
        assertEquals(ORIGINAL,Files.readString(source));
    }
    private static String sha(Path p)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}
