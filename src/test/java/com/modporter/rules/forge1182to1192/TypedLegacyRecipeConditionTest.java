package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TypedLegacyRecipeConditionTest {
    @TempDir Path root;

    @Test void sourceOwnedForgeFqnDoesNotAuthorizeAContextBridge() throws Exception {
        put("net/minecraftforge/common/crafting/conditions/ICondition.java", """
            package net.minecraftforge.common.crafting.conditions;
            public interface ICondition {
                interface IContext {}
                boolean test();
                default boolean test(IContext context) { return test(); }
            }
            """);
        put("fixtures/Producer.java", """
            package fixtures;
            import net.minecraftforge.common.crafting.conditions.ICondition;
            public final class Producer {
                private static final class Filter implements ICondition {
                    @Override public boolean test() { return true; }
                }
            }
            """);
        var empty = root.getParent().resolve("empty.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(empty))) {}
        String before = HistoricJavaAttribution.freezeAnchored(root);
        List<TypedLegacyRecipeCondition.Plan> planned = HistoricJavaAttribution.compile(root,List.of(empty),before,true,
            "Authored same-FQN check did not compile",units -> TypedLegacyRecipeCondition.inspect(units,null));
        assertTrue(planned.isEmpty());
        assertEquals(before,HistoricJavaAttribution.freezeAnchored(root));
    }

    private void put(String name, String source) throws Exception {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file,source);
    }
}

