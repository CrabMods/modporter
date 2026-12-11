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

class PrivateFinalDamageGetterTest {
    @TempDir Path work;
    private static final String BODY="""
        package fixture;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.event.entity.living.LivingDamageEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        final class Handler {
          private static void install() {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,LivingDamageEvent.class,Handler::modify);
          }
          private static void modify(LivingDamageEvent event) {
            if (event.getClass() != LivingDamageEvent.class) return;
            var actor=event.getEntityLiving();
            if (actor!=null && !event.isCanceled()) event.setAmount(event.getAmount()/2f);
          }
        }
        """;

    @Test void missingVerifiedFinalDamageOwnerRolesEvenWithKnownDigest() throws Exception {
        var m=Files.write(work.resolve("empty.tsv"),new byte[0]);
        var e=assertThrows(IllegalArgumentException.class,()->HistoricRegistryAndTickClasspath.admitFinalDamageActor(m,sha(m),true));
        assertTrue(e.getMessage().contains("Missing"));
    }

    @Test void stockExactGetterOrderAndNativeCancellationNegative() throws Exception {
        var oldPath=System.getProperty("modporter.test.craftedResultOldManifest");
        var newPath=System.getProperty("modporter.test.craftedResultTargetManifest");
        org.junit.jupiter.api.Assumptions.assumeTrue(oldPath!=null&&newPath!=null,
            "Forge stock manifest files were not supplied");
        var old=Path.of(oldPath);var target=Path.of(newPath);
        var historic=HistoricRegistryAndTickClasspath.admitFinalDamageActor(old,sha(old),true);
        var modern=HistoricRegistryAndTickClasspath.admitFinalDamageActor(target,sha(target),false);
        var src=work.resolve("src/main/java/fixture/Handler.java");
        Files.createDirectories(src.getParent());
        for(String input:List.of(
            BODY.replace("if (event.getClass() != LivingDamageEvent.class) return;",""),
            BODY.replace("private static void modify","public static void modify"),
            BODY.replace("var actor=event.getEntityLiving();","LivingDamageEvent alias=event; var actor=alias.getEntityLiving();"),
            BODY.replace("private static void install()", "private static java.util.function.Function<LivingDamageEvent,net.minecraft.world.entity.LivingEntity> ref() { return LivingDamageEvent::getEntityLiving; } private static void install()")
        )){
            Files.writeString(src,input);
            var obs=HistoricJavaAttribution.compile(work,historic,HistoricJavaAttribution.freezeAnchored(work),true,
                "Native historical negative failed to attribute",u->TypedCraftResultGetterReview.inspectFinalDamage(u,false));
            assertTrue(obs.stream().anyMatch(o->!o.admitted() && o.edits().isEmpty()));
            assertEquals(input,Files.readString(src));
        }
        Files.writeString(src,BODY);
        String graph=HistoricJavaAttribution.freezeAnchored(work);
        var originals=HistoricJavaAttribution.compile(work,historic,graph,true,
            "Native historical final damage fixture failed to attribute",u->TypedCraftResultGetterReview.inspectFinalDamage(u,false));
        assertEquals(1,originals.size());
        var before=originals.get(0);
        assertTrue(before.admitted());
        assertEquals(List.of("getEntityLiving"),before.getterKeys());
        assertEquals(1,before.edits().size());
        var post=new StringBuilder(BODY);
        for(var s:before.edits().stream().sorted(Comparator.comparingInt(TypedCraftResultGetterReview.Span::start).reversed()).toList()){
            assertEquals(s.before(),post.substring(s.start(),s.end()));
            post.replace(s.start(),s.end(),s.after());
        }
        assertEquals(BODY.replace("getEntityLiving()","getEntity()"),post.toString());
        var edit=before.edits().get(0);
        var projected=HistoricJavaAttribution.compilePostimage(work,modern,graph,
            Map.of(edit.path(),new HistoricJavaAttribution.Postimage(edit.sha(),post.toString())),
            "Native target final damage failed prospective attribution",u->TypedCraftResultGetterReview.inspectFinalDamage(u,true));
        assertEquals(1,projected.size());
        assertTrue(projected.get(0).admitted());
        assertEquals(before.subscriber(),projected.get(0).subscriber());
        assertEquals(before.getterKeys(),projected.get(0).getterKeys());
        assertEquals(BODY,Files.readString(src));
    }
    private static String sha(Path p)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}
