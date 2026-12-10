package com.modporter.rules.backport.effects;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SharedEffectResourcePlanTest {
    private byte[] release() throws Exception {
        String path = System.getenv("MODPORTER_FORGE1192_EFFECT_RUNTIME_JAR");
        if (path != null && !path.isBlank()) return Files.readAllBytes(Path.of(path));
        try (var resource = getClass().getResourceAsStream(
                "/compat/effects/forge1192/effect-runtime-forge1192-1.0.1.jar")) {
            assertNotNull(resource, "Resolve the canonical Forge 1.19.2 runtime for the integration test");
            return resource.readAllBytes();
        }
    }

    @Test
    void twoIndependentNamespaceInputsUseOneCanonicalArtifact() throws Exception {
        byte[] pinned = release();
        String amber = "data/amber/functions/start.mcfunction";
        String cobalt = "data/cobalt/functions/commands/start.mcfunction";
        String inputA = "# no rewrite on this line\r\neffect give @p minecraft:night_vision infinite\r\neffect give @r speed 5";
        String inputB = "execute as @e[tag=\"x, y\"] at @s run effect give @s water_breathing infinite 2 true\n";
        var a = SharedEffectResourcePlan.inspect(Map.of(amber, inputA), () -> pinned);
        var b = SharedEffectResourcePlan.inspect(Map.of(cobalt, inputB), () -> pinned);
        assertEquals(1, a.rewrites().size());
        assertEquals(1, b.rewrites().size());
        assertArrayEquals(a.artifact(), b.artifact());
        var outA = a.rewrites().get(0).content();
        var outB = b.rewrites().get(0).content();
        assertEquals(inputA.replace("effect give @p minecraft:night_vision infinite",
                "modporter_effect give_infinite @p minecraft:night_vision"), outA);
        assertEquals(inputB.replace("run effect give @s water_breathing infinite 2 true",
                "run modporter_effect give_infinite @s water_breathing 2 true"), outB);
        var again = SharedEffectResourcePlan.inspect(Map.of(amber,outA,cobalt,outB), () -> pinned);
        assertTrue(again.required());
        assertTrue(again.rewrites().isEmpty());
        assertTrue(again.errors().isEmpty());
    }

    @Test
    void unsupportedOwnershipAndWrongDigestDoNotPartiallyRewrite() {
        String a = "data/amber/functions/one.mcfunction";
        String b = "data/cobalt/functions/two.mcfunction";
        String good = "effect give @s speed infinite";
        for (String rejected : new String[] {
                "effect give @s another_registry:unverified_effect infinite",
                "effect give @s speed infinite 256",
                "execute if predicate cobalt:unknown run effect give @s speed infinite"
        }) {
            var blocked = SharedEffectResourcePlan.inspect(Map.of(a,good,b,rejected),
                    () -> { throw new AssertionError("unsupported resource must fail before resolution"); });
            assertFalse(blocked.errors().isEmpty());
            assertTrue(blocked.rewrites().isEmpty());
        }
        var bytesMismatch = SharedEffectResourcePlan.inspect(Map.of(a,good), () -> new byte[] {1});
        assertFalse(bytesMismatch.errors().isEmpty());
        assertTrue(bytesMismatch.rewrites().isEmpty());
        var noUse = SharedEffectResourcePlan.inspect(Map.of(a,"effect give @s speed 42"),
                () -> { throw new AssertionError("ordinary finite effect cannot request compatibility"); });
        assertFalse(noUse.required());
    }
}
