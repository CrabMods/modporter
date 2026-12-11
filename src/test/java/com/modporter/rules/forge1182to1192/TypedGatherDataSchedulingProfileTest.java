package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TypedGatherDataSchedulingProfileTest {
    @TempDir Path tmp;
    private static final String SOURCE = """
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.DataProvider;
        import net.minecraft.data.HashCache;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;

        @Mod.EventBusSubscriber(bus=Mod.EventBusSubscriber.Bus.MOD)
        final class Unit {
            static final class Literal implements DataProvider {
                public void run(HashCache cache) {}
                public String getName() { return "pure"; }
            }
            static final class Observable implements DataProvider {
                public void run(HashCache cache) {}
                public String getName() { System.out.println("a trace"); return "observed"; }
            }
            @SubscribeEvent public static void inferred(GatherDataEvent event) {
                var gen = event.getGenerator();
                if (event.includeServer()) gen.addProvider(new Literal());
            }
            @SubscribeEvent public static void qualified(GatherDataEvent event) {
                final net.minecraft.data.DataGenerator other = event.getGenerator();
                if (event.includeClient()) other.addProvider(new Literal());
            }
            @SubscribeEvent public static void effectful(GatherDataEvent event) {
                var gen = event.getGenerator();
                gen.addProvider(new Observable());
            }
            @SubscribeEvent public static void existingRuleOwns(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                gen.addProvider(new Literal());
            }
            static void rebound(GatherDataEvent event,GatherDataEvent second) {
                var gen = event.getGenerator();
                if (event.includeClient()) gen = second.getGenerator();
                gen.addProvider(new Literal());
            }
        }
        @Mod.EventBusSubscriber(bus=Mod.EventBusSubscriber.Bus.FORGE)
        final class NotMod {
            @SubscribeEvent public static void wrongBus(GatherDataEvent event) {
                var gen = event.getGenerator();
                gen.addProvider(new Unit.Literal());
            }
        }
        """;

    @Test void reviewedRolesOnlyAndExactOldSitesDoNotWrite() throws Exception {
        var v=System.getProperty("modporter.test.forge1182.providerReviewEvidence");
        assumeTrue(v!=null&&!v.isBlank(), "Requires separately attested stock old and target named SDKs");
        var f=v.split("\\t",-1);
        assertEquals(3,f.length);
        var original=tmp.toRealPath();
        var file=original.resolve("Unit.java");
        Files.writeString(file,SOURCE);
        var reviewer=new TypedGatherDataSchedulingProfile(Path.of(f[1]),f[0],Path.of(f[2]));
        var findings=reviewer.inspect(original);
        assertEquals(5, findings.size(), findings::toString);
        var count=findings.stream().collect(Collectors.groupingBy(TypedGatherDataSchedulingProfile.Finding::reason,Collectors.counting()));
        assertEquals(Map.of("HOLD_NATIVE_NAME_TIMING_AND_UNPROVED_GENERATOR_COHORT",2L,
            "HOLD_PROVIDER_NAME_NOT_CLOSED",1L,"HOLD_GENERATOR_REASSIGNED",1L,
            "HOLD_REQUIRE_ACTUAL_STOCK_CALLBACK",1L),count);
        assertEquals(3,findings.stream().filter(r->r.busProof().equals("STATIC_ANNOTATED_MOD_BUS")).count());
        assertEquals(4,findings.stream().filter(r->!r.nameProof().isEmpty()).count());
        assertEquals(SOURCE, Files.readString(file));
        assertThrows(IllegalArgumentException.class, () ->
            new TypedGatherDataSchedulingProfile(Path.of(f[1]),"f".repeat(64),Path.of(f[2])).inspect(original));
        try(var names=Files.list(original)) { assertEquals(List.of(file),names.toList()); }
    }
}
