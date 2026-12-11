package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TypedMenuRegistryProfileTest {
    @TempDir Path root;

    @Test void acceptsActualRegistryAndKeyButNotAuthorLookalikesOrStaticImport() throws Exception {
        String evidence=System.getProperty("modporter.forge1182.menuRegistryEvidence");
        assumeTrue(evidence!=null,"Explicit, verified historical and target registry evidence is not configured");
        var fields=evidence.split("\\t",-1);
        assertEquals(3,fields.length);
        Path manifest=Path.of(fields[1]);
        Path target=Path.of(fields[2]);
        var profile=new TypedMenuRegistryProfile(manifest,fields[0],target);
        var stock=root.resolve("Stock.java");
        var shadow=root.resolve("Shadow.java");
        var held=root.resolve("Held.java");
        var unused=root.resolve("UnusedImport.java");
        Files.writeString(stock,"""
            import net.minecraft.world.inventory.MenuType;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            class Stock {
                DeferredRegister<MenuType<?>> viaRegistry() {
                    return DeferredRegister.create(ForgeRegistries./* keep */CONTAINERS,"check");
                }
                Object viaKey() {return net.minecraftforge.registries.ForgeRegistries.Keys.CONTAINER_TYPES;}
            }
            """);
        Files.writeString(shadow,"""
            class Shadow {
                static class ForgeRegistries {static final int CONTAINERS=1;}
                int untouched(){return ForgeRegistries.CONTAINERS;}
            }
            """);
        Files.writeString(held,"""
            import static net.minecraftforge.registries.ForgeRegistries.CONTAINERS;
            class Held {Object untouched(){return CONTAINERS;}}
            """);
        Files.writeString(unused,"""
            import static net.minecraftforge.registries.ForgeRegistries.Keys.CONTAINER_TYPES;
            class UnusedImport {}
            """);
        String graph=HistoricJavaAttribution.freezeAnchored(root);
        var plan=profile.inspect(root,graph);
        assertEquals(2,plan.edits().size());
        assertFalse(plan.holds().isEmpty());
        assertEquals(java.util.Set.of("Held.java","UnusedImport.java"),
            plan.holds().stream().map(TypedMenuRegistryField.Hold::file).collect(java.util.stream.Collectors.toSet()));
        String source=Files.readString(stock);
        for(var e:plan.edits()){
            assertEquals("Stock.java",e.file());
            assertEquals(e.before(),source.substring(e.start(),e.end()));
            assertEquals("MENU_TYPES",e.after());
        }
        assertEquals(graph,HistoricJavaAttribution.freezeAnchored(root));
        assertThrows(IllegalArgumentException.class,()->new TypedMenuRegistryProfile(manifest,"0".repeat(64),target).inspect(root,graph));
    }
}
