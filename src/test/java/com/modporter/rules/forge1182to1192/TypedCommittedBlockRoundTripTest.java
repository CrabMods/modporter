package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TypedCommittedBlockRoundTripTest {
    @TempDir Path root;

    @Test void matchingFullyQualifiedSourceOwnersNeverBecomeNativeEvidence() throws Exception {
        java("net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {}
            """);
        java("net/minecraftforge/registries/ForgeRegistryEntry.java", """
            package net.minecraftforge.registries;
            public class ForgeRegistryEntry {
                public final net.minecraft.resources.ResourceLocation getRegistryName() { return null; }
            }
            """);
        java("net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            public class Block extends net.minecraftforge.registries.ForgeRegistryEntry {}
            """);
        java("net/minecraftforge/registries/IForgeRegistry.java", """
            package net.minecraftforge.registries;
            public interface IForgeRegistry<T> {
                T getValue(net.minecraft.resources.ResourceLocation id);
            }
            """);
        java("net/minecraftforge/registries/ForgeRegistries.java", """
            package net.minecraftforge.registries;
            public class ForgeRegistries {
                public static final IForgeRegistry<net.minecraft.world.level.block.Block> BLOCKS = id -> null;
            }
            """);
        java("independent/Use.java", """
            package independent;
            import java.util.Objects;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.registries.ForgeRegistries;
            public class Use {
                static ResourceLocation inspect(ResourceLocation id) {
                    var block = Objects.requireNonNull(ForgeRegistries.BLOCKS.getValue(id));
                    if (block.getClass() != Block.class) return null;
                    ResourceLocation key=block.getRegistryName();
                    return key;
                }
            }
            """);
        Path unused=root.resolve("unrelated-empty-classpath.jar");
        try (var ignored = new java.util.jar.JarOutputStream(Files.newOutputStream(unused))) {
            // No native types are present on this classpath.
        }
        String graph=HistoricJavaAttribution.freezeAnchored(root);
        var result=HistoricJavaAttribution.compile(root,List.of(unused),graph,true,
            "The unrelated same-FQN fixture should compile",TypedCommittedBlockRoundTrip::inspect);
        assertTrue(result.isEmpty());
        assertEquals(graph,HistoricJavaAttribution.freezeAnchored(root));
    }

    private void java(String relative, String text) throws Exception {
        Path file=root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}

