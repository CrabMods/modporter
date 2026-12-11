package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TypedRegistrateClassKeyProofTest {
    @TempDir Path scratch;
    @Test void mapsCanonicalNativeClassesButNotSimilarOrUnreviewedOwners() {
        assertEquals(Optional.of("net.minecraft.core.Registry.ATTRIBUTE_REGISTRY"),
            TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass("net.minecraft.world.entity.ai.attributes.Attribute"));
        assertEquals(Optional.of("net.minecraft.core.Registry.POTION_REGISTRY"),
            TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass("net.minecraft.world.item.alchemy.Potion"));
        for(var candidate:List.of("third.party.Attribute","net.minecraft.world.effect.MobEffect",
            "net.minecraft.world.level.levelgen.feature.StructureFeature","Potion")){
            assertTrue(TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass(candidate).isEmpty(),candidate);
        }
    }
    @Test void wrongManifestAndUnreviewedBinaryCannotReachAttribution()throws Exception {
        var w=scratch.toRealPath();
        var source=Files.createDirectory(w.resolve("src"));
        var original=Files.writeString(source.resolve("Keep.java"),"class Keep {}");
        var manifest=Files.writeString(w.resolve("original.tsv"),"unused because header cannot be approved");
        var mockForge=Files.writeString(w.resolve("forge.jar"),"not publisher bytes");
        var mockRegistrate=Files.writeString(w.resolve("registrate.jar"),"not publisher bytes");
        var wrong=assertThrows(IllegalArgumentException.class,()->TypedRegistrateClassKeyProof.inspect(
            source,manifest,"0".repeat(64),mockForge,mockRegistrate));
        assertTrue(wrong.getMessage().contains("unverified original manifest"));
        var actual=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifest)));
        var extra=assertThrows(IllegalArgumentException.class,()->TypedRegistrateClassKeyProof.inspect(
            source,manifest,actual,mockForge,mockRegistrate));
        assertTrue(extra.getMessage().contains("unreviewed target native consumer pair"));
        assertEquals("class Keep {}",Files.readString(original));
    }
}
