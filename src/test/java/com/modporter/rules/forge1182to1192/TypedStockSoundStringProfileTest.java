package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TypedStockSoundStringProfileTest {
    @TempDir Path root;

    @Test void exactStockStringUseLeavesIdentityCastForeignAndQualifierCasesAlone() throws Exception {
        String option=System.getProperty("modporter.forge1182.stockSoundStringEvidence");
        assumeTrue(option!=null,"The Linux verified Forge old/target stock sound classpath is not configured");
        var cfg=option.split("\\t",-1);
        assertEquals(3,cfg.length);
        Files.writeString(root.resolve("Caller.java"), """
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.resources.ResourceLocation;

            final class Caller {
                String first() { return SoundEvents.AMBIENT_CAVE.getRegistryName().toString(); }
                String another() { return net.minecraft.sounds.SoundEvents.ANVIL_LAND
                    .getRegistryName /* keep comment */ ().toString(); }
                ResourceLocation identity() { return SoundEvents.AMBIENT_CAVE.getRegistryName(); }
                String cast() { return ((SoundEvent) SoundEvents.AMBIENT_CAVE).getRegistryName().toString(); }
                String custom(SoundEvent event) { return event.getRegistryName().toString(); }
                String viaObject(SoundEvents qualifier) { return qualifier.AMBIENT_CAVE.getRegistryName().toString(); }
            }
            """);
        Files.writeString(root.resolve("Foreign.java"),"""
            final class Foreign {
                static class SoundEvents { static final Impostor AMBIENT_CAVE = new Impostor(); }
                static class Impostor { net.minecraft.resources.ResourceLocation getRegistryName(){ return null; } }
                String another() { return SoundEvents.AMBIENT_CAVE.getRegistryName().toString(); }
            }
            """);
        String snapshot=HistoricJavaAttribution.freezeAnchored(root);
        var profile=new TypedStockSoundStringProfile(Path.of(cfg[1]),cfg[0],Path.of(cfg[2]));
        var plan=profile.inspect(root,snapshot);
        assertTrue(plan.holds().isEmpty());
        assertEquals(2,plan.candidates().size());
        String source=Files.readString(root.resolve("Caller.java"));
        for(var item:plan.candidates()){
            assertEquals("Caller.java",item.relativePath());
            assertEquals("getRegistryName",source.substring(item.start(),item.end()));
            assertEquals("getLocation",item.projectedName());
        }
        assertEquals(snapshot,HistoricJavaAttribution.freezeAnchored(root));
        assertThrows(IllegalArgumentException.class,()->new TypedStockSoundStringProfile(Path.of(cfg[1]),"0".repeat(64),
            Path.of(cfg[2])).inspect(root,snapshot));
    }
}
