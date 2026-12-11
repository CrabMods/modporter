package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ForgeRegistryInheritedQualifierTest {
    @TempDir Path project;

    @Test void bothStockHandlesRemainEditableInSharpDefaultScope() throws Exception {
        var file = source("Stock", """
            class Stock {
                Object a = ForgeRegistries.BLOCK_ENTITIES;
                Object b = ForgeRegistries.ENTITIES;
            }
            """);
        var pass = new ForgeRegistryFieldRenames(Set.of("BLOCK_ENTITIES", "ENTITIES"));
        assertEquals(2, pass.analyze(project).getChanges().size());
        assertTrue(Files.readString(file).contains("ForgeRegistries.BLOCK_ENTITIES"));
        var result = pass.apply(project);
        assertEquals(2, result.getChanges().size());
        assertTrue(result.getSkipped().isEmpty());
        assertTrue(Files.readString(file).contains("ForgeRegistries.BLOCK_ENTITY_TYPES"));
        assertTrue(Files.readString(file).contains("ForgeRegistries.ENTITY_TYPES"));
    }

    @Test void noSdkOneEighteenOneSubsetDoesNotRewriteInheritedQualifier() throws Exception {
        var inherited = source("Child", """
            class Child extends foreign.Parent {
                static class Nested { Object a = ForgeRegistries.BLOCK_ENTITIES; }
            }
            """);
        var implemented = source("Implements", """
            class Implements implements foreign.Contract {
                Object a = ForgeRegistries.BLOCK_ENTITIES;
            }
            """);
        var anonymous = source("Anonymous", """
            class Anonymous {
                Object obj = new foreign.Parent() { Object a = ForgeRegistries.BLOCK_ENTITIES; };
            }
            """);
        var pass = new ForgeRegistryFieldRenames(Set.of("BLOCK_ENTITIES"));
        var snapshots = new java.util.LinkedHashMap<Path, byte[]>();
        for (var file : java.util.List.of(inherited, implemented, anonymous)) {
            snapshots.put(file, Files.readAllBytes(file));
        }
        var result = pass.apply(project);
        assertTrue(result.getChanges().isEmpty());
        assertEquals(3, result.getSkipped().size());
        assertTrue(result.getSkipped().stream().allMatch(s -> s.contains("inherited member")));
        for (var entry : snapshots.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
    }

    private Path source(String simpleName, String content) throws Exception {
        var file = project.resolve("src/main/java").resolve(simpleName + ".java");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "import net.minecraftforge.registries.ForgeRegistries;\n" + content);
    }
}
