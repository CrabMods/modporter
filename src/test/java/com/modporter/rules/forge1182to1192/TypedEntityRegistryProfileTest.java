package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TypedEntityRegistryProfileTest {
    @TempDir Path root;

    @Test void attributedSourceDisambiguatesTheInheritedRegistryNameWithoutCrossAuthorization() throws Exception {
        String evidence=System.getProperty("modporter.forge1182.entityRegistryEvidence");
        assumeTrue(evidence!=null,"Verified old and target Forge registry evidence is not configured");
        var fields=evidence.split("\\t",-1);
        assertEquals(3,fields.length);
        var entity=new TypedMenuRegistryProfile(Path.of(fields[1]),fields[0],Path.of(fields[2]),
            TypedMenuRegistryField.Scope.ENTITY_REGISTRIES);
        var menus=new TypedMenuRegistryProfile(Path.of(fields[1]),fields[0],Path.of(fields[2]));
        Files.writeString(root.resolve("Stock.java"),"""
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            class Stock {
                EntityType<?> entity(ResourceLocation id) { return ForgeRegistries.ENTITIES.getValue(id); }
                DeferredRegister<BlockEntityType<?>> blocks() {
                    return DeferredRegister.create(net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES,"check");
                }
                Object menu() { return ForgeRegistries.CONTAINERS; }
            }
            """);
        Files.writeString(root.resolve("ForeignBase.java"),"""
            class ForeignBase {
                static class ForgeRegistries { static final String ENTITIES="author"; }
            }
            """);
        Files.writeString(root.resolve("Shadow.java"),"""
            import net.minecraftforge.registries.ForgeRegistries;
            class Shadow extends ForeignBase {
                String untouched() { return ForgeRegistries.ENTITIES; }
            }
            """);
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var plan=entity.inspect(root,graph);
        assertTrue(plan.holds().isEmpty());
        assertEquals(Set.of("ENTITY_TYPES","BLOCK_ENTITY_TYPES"),plan.edits().stream()
            .map(TypedMenuRegistryField.Edit::after).collect(Collectors.toSet()));
        assertTrue(plan.edits().stream().allMatch(edit->edit.file().equals("Stock.java")));
        assertEquals(2,plan.edits().size());
        var oldMenu=menus.inspect(root,graph);
        assertEquals(1,oldMenu.edits().size());
        assertEquals("MENU_TYPES",oldMenu.edits().get(0).after());
        assertEquals(graph,HistoricJavaAttribution.freezeAnchored(root));
    }
}
