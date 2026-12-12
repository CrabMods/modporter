package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Forge1192RegistryReadContextTest {
    @TempDir lateinit var root: Path
    private val main get() = root.resolve("src/main/java/example")
    private val peer get() = root.resolve("src/check/java/example/Peer.java")
    private val name = "net.minecraft.core.registries.BuiltInRegistries"
    private val scoped = "forge1192-lexical-registry-read"
    private val status = """
        package example;
        import $name;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.effect.MobEffect;
        public record Status(ResourceLocation id) {
            record Flag(ResourceLocation id) {
                MobEffect lookup() { return BuiltInRegistries.MOB_EFFECT.get(id); }
            }
            boolean known() { return BuiltInRegistries.MOB_EFFECT.containsKey(id); }
        }
    """.trimIndent()
    private val catalog = """
        package example;
        import java.util.*;
        import com.google.gson.*;
        import net.minecraft.server.packs.resources.*;
        import net.minecraft.resources.ResourceLocation;
        import $name;
        public abstract class Catalog extends SimpleJsonResourceReloadListener {
            Catalog() { super(new Gson(), "ids"); }
            boolean known(ResourceLocation id) { return BuiltInRegistries.MOB_EFFECT.containsKey(id); }
        }
    """.trimIndent()
    private val batch = """
        package example;
        import net.minecraft.network.FriendlyByteBuf;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.crafting.*;
        import net.minecraft.resources.ResourceLocation;
        import $name;
        public abstract class Batch implements CraftingRecipe {
            public abstract static class Codec implements RecipeSerializer<Batch> {
                static Item fromKey(ResourceLocation id) { return BuiltInRegistries.ITEM.get(id); }
                static Item read(FriendlyByteBuf source) { return source.readById(BuiltInRegistries.ITEM); }
                static void write(FriendlyByteBuf sink, Item value) { sink.writeId(BuiltInRegistries.ITEM, value); }
            }
        }
    """.trimIndent()

    private fun seed() = linkedMapOf(
        main.resolve("Status.java") to status,
        main.resolve("Catalog.java") to catalog,
        main.resolve("Batch.java") to batch,
        peer to "package example; final class Peer {}"
    )
    private fun put(all: Map<Path, String>) = all.forEach { (file, text) ->
        file.parent.createDirectories()
        file.writeText(text)
    }
    private fun Map<Path, String>.unchanged() = forEach { (file, text) -> assertEquals(text, file.readText()) }
    private fun hold(file: Path, mutation: String) {
        val input = seed()
        assertNotEquals(input[file], mutation)
        input[file] = mutation
        put(input)
        try {
            val result = Forge1192RegistryOwners.apply(root)
            assertTrue(result.errors.isNotEmpty() || result.refusals.isNotEmpty(), "unexpected $result: $mutation")
            assertTrue(result.changes.isEmpty(), result.toString())
            input.unchanged()
        } finally {
            if (file !in seed()) file.deleteIfExists()
        }
    }

    @Test fun scopedReadsKeepExpressionOrderAndReadOnlyPeers() {
        val input = seed()
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertEquals(6, dry.changes.size, dry.toString())
        assertTrue(dry.changes.all { it.ruleId == scoped })
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty())
        input.unchanged()
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.forEach { (path, source) ->
            assertEquals(source.replace(name, "net.minecraft.core.Registry")
                .replace("BuiltInRegistries.", "Registry."), path.readText())
        }
        val second = Forge1192RegistryOwners.apply(root)
        assertTrue(second.changes.isEmpty() && second.refusals.isEmpty() && second.errors.isEmpty())
    }

    @Test fun noOpenListenerOrRecordParents() {
        for (mutation in listOf(
            catalog.replace("resources.*", "resources.Other"),
            catalog.replace("java.util.*", "unknown.*"),
            catalog.replace("com.google.gson.*", "static com.google.gson.G.host"),
            catalog.replace("Catalog extends", "Catalog<T> extends"),
            catalog.replace("extends SimpleJsonResourceReloadListener", "extends ListBase"),
            catalog.replace("abstract class", "@outside.Mixin abstract class"),
            catalog.replace("containsKey(id)", "containsKey(null)"),
            catalog.replace("containsKey(id)", "getOptional(id).isPresent()"),
            catalog.replace("containsKey(id)", "<String>containsKey(id)")
        )) hold(main.resolve("Catalog.java"), mutation)
        for (mutation in listOf(
            status.replace("Status(ResourceLocation id)", "Status(ResourceLocation id) implements Marker"),
            status.replace("Flag(ResourceLocation id)", "Flag(ResourceLocation id) implements Marker"),
            status.replace("Flag(ResourceLocation id)", "Flag(ResourceLocation id, Object Registry)"),
            status.replace("get(id)", "getOrThrow(id)"),
            status.replace("MOB_EFFECT", "ITEM"),
            status.replace("MOB_EFFECT", "REGISTRY")
        )) hold(main.resolve("Status.java"), mutation)
    }

    @Test fun noAmbiguousCodecAndNoReorderedBufferUse() {
        for (mutation in listOf(
            batch.replace("item.crafting.*", "item.crafting.CraftingRecipe"),
            batch.replace("network.FriendlyByteBuf", "network.other.FriendlyByteBuf"),
            batch.replace("static class Codec", "class Codec"),
            batch.replace("implements CraftingRecipe", "implements Other"),
            batch.replace("RecipeSerializer<Batch>", "RecipeSerializer<Other>"),
            batch.replace("RecipeSerializer<Batch>", "RecipeSerializer<Batch>, Extra"),
            batch.replace("FriendlyByteBuf source", "Object source"),
            batch.replace("source.readById", "sideEffect(source).readById"),
            batch.replace("source.readById", "source.readEnum"),
            batch.replace("sink.writeId(BuiltInRegistries.ITEM, value)", "sink.writeId(value, BuiltInRegistries.ITEM)"),
            batch.replace("value);", "value, value);"),
            batch.replace("return source", "int source = 0; return source"),
            batch.replace("public abstract class Batch", "public abstract class Batch<FriendlyByteBuf>")
        )) hold(main.resolve("Batch.java"), mutation)
    }

    @Test fun noUnknownProjectDeclarationsOrForeignSourceRoots() {
        for (source in listOf(
            "package example; class RecipeSerializer {}",
            "package example; record CraftingRecipe() {}",
            "package example; class Peer { interface SimpleJsonResourceReloadListener {} }",
            "package example; enum FriendlyByteBuf {}",
            "package net.minecraft.core; public class Registry {}",
            "package net.minecraft.core.registries; public class BuiltInRegistries {}",
            "package example; class Peer { void readById() {} }",
            "package example; class Peer { void writeId() {} }",
            "package example; class Peer {"
        )) hold(peer, source)
        hold(root.resolve("src/check/other/Foreign.java"), "class Foreign {}")
        hold(root.resolve("src/check/java/Alien.kt"), "class Alien")
    }
}
