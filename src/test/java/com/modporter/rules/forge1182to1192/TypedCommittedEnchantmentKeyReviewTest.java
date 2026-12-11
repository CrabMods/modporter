package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TypedCommittedEnchantmentKeyReviewTest {
    @TempDir Path temp;

    @Test void authoredNativeFqnCannotAuthorizeRegistryReplacement() throws Exception {
        Path root=temp.resolve("sources");
        put(root,"net/minecraft/resources/ResourceLocation.java","""
            package net.minecraft.resources;
            public final class ResourceLocation { public String getNamespace(){return "authored";} }
            """);
        put(root,"net/minecraftforge/registries/ForgeRegistryEntry.java","""
            package net.minecraftforge.registries;
            public class ForgeRegistryEntry {
              public final net.minecraft.resources.ResourceLocation getRegistryName(){return new net.minecraft.resources.ResourceLocation();}
            }
            """);
        put(root,"net/minecraft/world/item/enchantment/Enchantment.java","""
            package net.minecraft.world.item.enchantment;
            public class Enchantment extends net.minecraftforge.registries.ForgeRegistryEntry {}
            """);
        put(root,"Probe.java","""
            import net.minecraft.world.item.enchantment.Enchantment;
            class Probe { boolean has(Enchantment e){return e.getRegistryName().getNamespace().equals("authored");} }
            """);
        Path physical=root.toRealPath();
        var graph=HistoricJavaAttribution.freezeAnchored(physical);
        var findings=HistoricJavaAttribution.compile(physical,List.of(temp.toRealPath()),graph,true,
            "ordinary test sources failed compiler attribution",u->TypedCommittedEnchantmentKeyReview.inspect(u,false));
        assertTrue(findings.isEmpty(),"an authored class must never be treated as the historical FQN role");
    }

    @Test void manifestMustBePreboundAndMustContainAllNativeRoles() throws Exception {
        var manifest=temp.resolve("empty.tsv");
        Files.writeString(manifest,"");
        manifest=manifest.toRealPath();
        var exactPath=manifest;
        var falsePin=assertThrows(IllegalArgumentException.class,()->EnchantmentKeyRoleClasspath.admit(exactPath,"0".repeat(64),true));
        assertTrue(falsePin.getMessage().contains("manifest digest mismatch"));
        String pinnedEmpty=TypedDictionaryProof.textSha("");
        var noRoles=assertThrows(IllegalArgumentException.class,()->EnchantmentKeyRoleClasspath.admit(exactPath,pinnedEmpty,true));
        assertTrue(noRoles.getMessage().contains("Missing enchantment key compile role"));
    }
    private static void put(Path root,String name,String source)throws Exception {
        var p=root.resolve(name);Files.createDirectories(p.getParent());Files.writeString(p,source);
    }
}
