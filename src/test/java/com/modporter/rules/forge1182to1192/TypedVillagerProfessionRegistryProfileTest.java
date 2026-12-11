package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class TypedVillagerProfessionRegistryProfileTest {
    @TempDir Path root;

    @Test void sharedAdmissionDoesNotCrossAuthorizeProfessionAndMenuFields() throws Exception {
        String evidence=System.getProperty("modporter.forge1182.villagerProfessionRegistryEvidence");
        assumeTrue(evidence!=null,"Verified historical and target registry evidence is not configured");
        var fields=evidence.split("\\t",-1);
        assertEquals(3,fields.length);
        Path manifest=Path.of(fields[1]);
        Path target=Path.of(fields[2]);
        var standard=new TypedMenuRegistryProfile(manifest,fields[0],target);
        var professions=new TypedMenuRegistryProfile(manifest,fields[0],target,
            TypedMenuRegistryField.Scope.VILLAGER_PROFESSION);
        Path stock=root.resolve("Stock.java"), hold=root.resolve("Hold.java");
        Files.writeString(stock,"""
            import net.minecraft.world.entity.npc.VillagerProfession;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            class Stock {
                DeferredRegister<VillagerProfession> actual() {
                    return DeferredRegister.create(ForgeRegistries./* keep */PROFESSIONS,"check");
                }
                Object raw(){return ForgeRegistries.CONTAINERS;}
            }
            """);
        Files.writeString(hold,"""
            import static net.minecraftforge.registries.ForgeRegistries.PROFESSIONS;
            class Hold {}
            """);
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var onlyMenu=standard.inspect(root,graph);
        assertEquals(1,onlyMenu.edits().size());
        assertEquals("MENU_TYPES",onlyMenu.edits().get(0).after());
        assertTrue(onlyMenu.holds().isEmpty());
        var onlyProfessions=professions.inspect(root,graph);
        assertEquals(1,onlyProfessions.edits().size());
        var e=onlyProfessions.edits().get(0);
        assertEquals("PROFESSIONS",Files.readString(stock).substring(e.start(),e.end()));
        assertEquals("VILLAGER_PROFESSIONS",e.after());
        assertEquals(1,onlyProfessions.holds().size());
        assertEquals("Hold.java",onlyProfessions.holds().get(0).file());
        assertEquals(graph,HistoricJavaAttribution.freezeAnchored(root));
    }
}
