package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Forge1192WorldRegistryKeysTest {
    @TempDir lateinit var root: Path
    private val main get() = root.resolve("src/main/java/example")
    private val keyFile get() = main.resolve("KeyPair.java")
    private val liveFile get() = main.resolve("Current.java")
    private val peer get() = root.resolve("src/other/java/example/Peer.java")
    private val registry = "net.minecraft.core.registries.Registries"
    private val target = "net.minecraft.core.Registry"
    private val id = "forge1192-world-registry-key"
    private val live = "forge1192-live-level-stem-owner"
    private val keys = """
        package example;
        import $registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.dimension.DimensionType;
        import net.minecraft.world.level.dimension.LevelStem;
        import net.minecraft.world.level.biome.Biome;
        final class KeyPair {
            static void bind(ResourceLocation id) {
                ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, id);
                ResourceKey<LevelStem> stem = ResourceKey.create(Registries.LEVEL_STEM, id);
                ResourceKey<DimensionType> type = ResourceKey.create(Registries.DIMENSION_TYPE, id);
                ResourceKey<Biome> biome = ResourceKey.create(Registries.BIOME, id);
            }
        }
    """.trimIndent()
    private val current = """
        package example;
        import $registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.server.MinecraftServer;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.dimension.LevelStem;
        final class Current {
            static LevelStem find(ServerLevel world, ResourceKey<LevelStem> key) {
                return world.registryAccess().registryOrThrow(Registries.LEVEL_STEM).get(key);
            }
            static LevelStem server(MinecraftServer server, ResourceKey<LevelStem> key) {
                return server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).get(key);
            }
        }
    """.trimIndent()
    private val read = "registryAccess().registryOrThrow(Registries.LEVEL_STEM)"
    private val native = "getWorldData().worldGenSettings().dimensions()"

    private fun seed() = linkedMapOf(
        keyFile to keys, liveFile to current,
        peer to """package example; class Peer { String inert = "getServer()"; }"""
    )
    private fun put(input: Map<Path, String>) = input.forEach { (path, source) ->
        path.parent.createDirectories()
        path.writeText(source)
    }
    private fun Map<Path, String>.unchanged() = forEach { (path, source) -> assertEquals(source, path.readText()) }
    private fun hold(path: Path, code: String) {
        val input = seed()
        assertNotEquals(input[path], code)
        input[path] = code
        put(input)
        try {
            val dry = Forge1192RegistryOwners.analyze(root)
            assertTrue(dry.errors.isNotEmpty() || dry.refusals.isNotEmpty(), "missed $code: $dry")
            assertTrue(dry.changes.isEmpty(), "partial plan $dry")
            input.unchanged()
            assertEquals(dry, Forge1192RegistryOwners.apply(root))
            input.unchanged()
        } finally {
            if (path !in seed()) path.deleteIfExists()
        }
    }

    @Test fun keepDistinctGenericKeysAndUseTheLiveOwnerExactlyOnce() {
        val input = seed()
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(mapOf(id to 4, live to 2), dry.changes.groupingBy { it.ruleId }.eachCount())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        val fields = listOf("DIMENSION_TYPE", "LEVEL_STEM", "DIMENSION", "BIOME")
        assertEquals(fields.fold(keys.replace(registry, target)) { text, field ->
            text.replace("Registries.$field,", "Registry.${field}_REGISTRY,")
        }, keyFile.readText())
        val changed = liveFile.readText()
        assertFalse(changed.contains("Registries"))
        assertFalse(changed.contains("registryAccess()"))
        assertFalse(changed.contains("import $target;"))
        assertContains(changed, "return world.getServer().$native.get(key);")
        assertContains(changed, "return server.$native.get(key);")
        assertEquals(input[peer], peer.readText())
        val again = Forge1192RegistryOwners.apply(root)
        assertTrue(again.errors.isEmpty() && again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    @Test fun noGuessedServerOrEffectfulReceivers() {
        for (mutation in listOf(
            current.replace("net.minecraft.server.level.ServerLevel", "foreign.ServerLevel"),
            current.replace("ServerLevel world", "ServerLevel... world"),
            current.replace("world.$read", "supplier(world).$read"),
            current.replace("world.$read", "world./* note */$read"),
            current.replace("world.$read", "custom.$read"),
            current.replace("world.$read", "world.registryAccess().registry(Registries.LEVEL_STEM)"),
            current.replace("net.minecraft.server.level.ServerLevel", "net.minecraft.core.RegistryAccess")
                .replace("ServerLevel world", "RegistryAccess world").replace("world.registryAccess()", "world"),
            current.replace("class Current", "class Current extends Wrapper"),
            current.replace("final class", "@Mixin(Example.class) final class"),
            current.replace("ResourceKey<LevelStem> key", "ResourceKey<?> key")
        )) hold(liveFile, mutation)
    }

    @Test fun typedCreationCannotConflateAnInternedKeyOrGuessItsContext() {
        for (mutation in listOf(
            keys.replace("ResourceKey<Level> dimension", "ResourceKey<LevelStem> dimension"),
            keys.replace("ResourceKey<LevelStem> stem", "ResourceKey<Level> stem"),
            keys.replace("ResourceKey<Level> dimension", "var dimension"),
            keys.replace("ResourceKey<Level> dimension", "ResourceKey<?> dimension"),
            keys.replace("Registries.BIOME, id", "Registries.BIOME, read(id)"),
            keys.replace("net.minecraft.resources.ResourceLocation", "other.ResourceLocation"),
            keys.replace("bind(ResourceLocation id)", "bind(ResourceLocation id, Object Registries)"),
            keys.replace("class KeyPair", "class KeyPair<ResourceKey>"),
            keys.replace("import $registry;", "import $registry;\nimport other.*;")
        )) hold(keyFile, mutation)
    }

    @Test fun replayTheWholeSourceGraphBeforeAcceptingVirtualReads() {
        for (decl in listOf(
            "package net.minecraft.server; class MinecraftServer {}",
            "package net.minecraft.world.level.storage; interface WorldData {}",
            "package net.minecraft.world.level.levelgen; class WorldGenSettings {}",
            "package example; class Peer { Object registryAccess() {return null;} }",
            "package example; class Peer { Object getServer() {return null;} }",
            "package example; class Peer { Object m_204655_() {return null;} }",
            """package example; @Mixin(Other.class) class Peer { @Inject(method="getWorldData",at=@At("HEAD")) void f() {} }""",
            """package example; @Mixin(Other.class) class Peer { @Inject(method="get"+"Server",at=@At("HEAD")) void f() {} }""",
            "package example; class Peer {"
        )) hold(peer, decl)
        hold(peer.resolveSibling("Other.kt"), "package example; class Other")
    }

    @Test fun holdTheWholeMixedFileRatherThanRetargetAnUnrelatedRegistry() {
        val input = seed()
        input[keyFile] = keys.replace("Registries.BIOME", "Registries.BLOCK")
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertEquals(1, dry.refusals.size, dry.toString())
        assertEquals(listOf(live, live), dry.changes.map { it.ruleId })
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(input[keyFile], keyFile.readText())
        assertContains(liveFile.readText(), "world.getServer().$native")
    }
}
