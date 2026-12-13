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

    private val holders = """
        package example;
        import net.minecraft.core.Holder;
        import net.minecraft.core.Registry;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.level.biome.Biome;
        class KeyPair {
            static Holder<Biome> select(RegistryAccess view, ResourceKey<Biome> key) {
                Registry<Biome> registry = view.registryOrThrow(Registries.BIOME);
                // Keep Holder.Reference<Biome> in this note and the lookup itself untouched.
                final Holder.Reference<Biome> entry = registry.getHolderOrThrow(key);
                return entry;
            }
        }
    """.trimIndent()

    private fun convertHolder(code: String) {
        val input = mapOf(keyFile to code)
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(listOf(id, id), dry.changes.map { it.ruleId })
        val change = dry.changes.single { it.before.startsWith("Holder.Reference<") }
        assertEquals(change.before.replace(".Reference", ""), change.after)
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        val expected = code.replace("import $registry;\n", "")
            .replace("Registries.BIOME", "Registry.BIOME_REGISTRY")
            .replace("Registries.DIMENSION_TYPE", "Registry.DIMENSION_TYPE_REGISTRY")
            .replace("final Holder.Reference<", "final Holder<")
        assertEquals(expected, keyFile.readText())
        val again = Forge1192RegistryOwners.apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty() && again.errors.isEmpty())
        assertEquals(expected, keyFile.readText())
    }

    private val palette = """
        package example;
        import net.minecraft.core.Holder;
        import net.minecraft.core.Registry;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.biome.Biome;
        import net.minecraft.world.level.biome.Biomes;
        import net.minecraft.world.level.chunk.PalettedContainer;
        final class KeyPair {
            static PalettedContainer<Holder<Biome>> make(ServerLevel world, ResourceLocation name) {
                Registry<Biome> map = world.registryAccess().registryOrThrow(Registries.BIOME);
                final Holder.Reference<Biome> seed = map.getHolderOrThrow(Biomes.PLAINS);
                PalettedContainer<Holder<Biome>> data = new PalettedContainer<>(
                    map.asHolderIdMap(), seed, PalettedContainer.Strategy.SECTION_BIOMES);
                // Fallback to the existing value. Keep the two seed reads in their original arms.
                Holder<Biome> result = name == null ? seed :
                    map.getHolder(ResourceKey.create(Registries.BIOME, name)).orElse(seed);
                data.getAndSetUnchecked(0, 0, 0, result);
                return data;
            }
        }
    """.trimIndent()

    @Test fun proveAllThreeBaseConsumersOnTheSameRegistry() {
        val byKey = palette.replace("ResourceLocation name", "ResourceLocation name, ResourceKey<Biome> key")
            .replace("Biomes.PLAINS", "key")
            .replace("name == null ? seed :", "name != null ?")
            .replace("orElse(seed);", "orElse(seed) : seed;")
            .replace("seed", "initial").replace("map.", "catalog.").replace("map =", "catalog =")
        for (code in listOf(palette, byKey)) {
            val input = mapOf(keyFile to code)
            put(input)
            val dry = Forge1192RegistryOwners.analyze(root)
            input.unchanged()
            assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
            assertEquals(listOf(id, id, id), dry.changes.map { it.ruleId })
            assertEquals(dry, Forge1192RegistryOwners.apply(root))
            val expected = code.replace("import $registry;\n", "")
                .replace("Registries.BIOME", "Registry.BIOME_REGISTRY")
                .replace("Holder.Reference<Biome>", "Holder<Biome>")
            assertEquals(expected, keyFile.readText())
            val again = Forge1192RegistryOwners.apply(root)
            assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty())
            assertEquals(expected, keyFile.readText())
        }
    }

    @Test fun refuseIndirectOrAdditionalPaletteConsumers() {
        for (code in listOf(
            palette.replace("return data;", "seed.key(); return data;"),
            palette.replace("return data;", "Object alias = seed; return data;"),
            palette.replace("return data;", "Object extra = seed::key; return data;"),
            palette.replace("return data;", "consume(map); return data;"),
            palette.replace("map.asHolderIdMap()", "other.asHolderIdMap()"),
            palette.replace("map.getHolder(", "other.getHolder("),
            palette.replace("seed, PalettedContainer", "null, PalettedContainer"),
            palette.replace("SECTION_BIOMES", "SECTION_STATES"),
            palette.replace("new PalettedContainer<>", "new PalettedContainer"),
            palette.replace("PalettedContainer<Holder<Biome>> data", "var data"),
            palette.replace("Holder<Biome> result", "Holder.Reference<Biome> result"),
            palette.replace("Holder<Biome> result", "var result"),
            palette.replace("orElse(seed)", "orElseGet(() -> seed)"),
            palette.replace("orElse(seed)", "orElse(null)"),
            palette.replace("ResourceLocation name", "Object name"),
            palette.replace("Biomes.PLAINS", "external()"),
            palette.replace("net.minecraft.world.level.biome.Biomes", "other.Biomes"),
            palette.replace("net.minecraft.world.level.chunk.PalettedContainer", "other.PalettedContainer"),
            palette.replace("class KeyPair {", "class KeyPair { Object Biomes;"),
            palette.replace("class KeyPair {", "class KeyPair extends Owner {"),
            palette.replace("Holder.Reference", "Holder./* retained */Reference"),
            palette.replace("Registries.BIOME, name", "Registries.LEVEL_STEM, name"),
        )) hold(keyFile, code)
    }

    @Test fun mixedLookupStillHoldsTheCompletePaletteFile() {
        val code = palette.replace("return data;", "world.holderLookup(Registries.BLOCK); return data;")
        val input = mapOf(keyFile to code)
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertEquals(1, dry.refusals.size)
        assertTrue(dry.changes.isEmpty() && dry.errors.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    @Test fun censusAdditionalOwnersOnlyForPaletteConsumers() {
        for (name in listOf("net.minecraft.world.level.biome.Biomes",
            "net.minecraft.world.level.chunk.PalettedContainer", "net.minecraft.core.IdMap", "java.util.Optional")) {
            val fake = "package ${name.substringBeforeLast('.')}; class ${name.substringAfterLast('.')} {}"
            val input = mapOf(keyFile to palette, peer to fake)
            put(input)
            val dry = Forge1192RegistryOwners.analyze(root)
            input.unchanged()
            assertTrue(dry.changes.isEmpty() && dry.refusals.isNotEmpty(), dry.toString())
            assertEquals(dry, Forge1192RegistryOwners.apply(root))
            input.unchanged()
            convertHolder(holders)
            assertEquals(fake, peer.readText())
        }
    }

    @Test fun nativeLookupReturningABaseHolderKeepsItsEvaluation() = convertHolder(holders)

    @Test fun typedLocalSinkAndDistinctRegistryUseTheSameRule() {
        val unit = holders.replace("world.level.biome.Biome", "world.level.dimension.DimensionType")
            .replace("Biome", "DimensionType").replace("BIOME", "DIMENSION_TYPE")
            .replace("entry", "result").replace(" = registry.", " =\n            registry.")
            .replace("return result;", "Holder<DimensionType> main = result; return main;")
        convertHolder(unit)
    }

    @Test fun boundMethodReferenceIsAnotherConsumerEvenWhenParsedAsAType() {
        val capture = "java.util.function.Supplier<ResourceKey<Biome>> read = entry::key; "
        hold(keyFile, holders.replace("return entry;", capture + "return entry;"))
        val alias = holders.replace("entry", "selected").replace(
            "return selected;", "Holder<Biome> base = selected; " +
                "java.util.function.Supplier<Biome> read = selected::value; return base;",
        )
        hold(keyFile, alias)
    }

    @Test fun unrelatedMethodReferenceDoesNotHoldTheProvenUse() {
        convertHolder(holders.replace("return entry;",
            "java.util.function.Supplier<String> describe = key::toString; return entry;"))
    }

    @Test fun noWideningAcrossConcreteOrEscapingUses() {
        for (body in listOf(
            "entry.key(); return entry;",
            "return entry.isBound() ? entry : null;",
            "return consume(entry);",
            "Object value = entry; return entry;",
            "Holder.Reference<Biome> alias = entry; return alias;",
            "var alias = entry; return alias;",
            "Holder<Biome> alias; alias = entry; return alias;",
            "java.util.function.Supplier<Holder.Reference<Biome>> later = () -> { return entry; }; return later.get();",
            "if (key != null) { return entry; } return null;",
            "Holder<Biome> saved = null, other = entry; return other;",
            "return (Holder<Biome>)entry;",
            "return null;",
        )) hold(keyFile, holders.replace("return entry;", body))
        hold(keyFile, holders.replace("static Holder<Biome>", "static Holder.Reference<Biome>"))
        hold(keyFile, holders.replace("final Holder.Reference<Biome>", "var"))
        hold(keyFile, holders.replace("final Holder.Reference<Biome>", "Holder.Reference<Biome>")
            .replace("return entry;", "entry = null; return entry;"))
    }

    @Test fun rejectUnprovenOwnersSignaturesOrBindingsWithoutPartialEdits() {
        for (unit in listOf(
            holders.replace("registry.getHolderOrThrow(key)", "registry.getHolderOrThrow(other())"),
            holders.replace("registry.getHolderOrThrow(key)", "other.getHolderOrThrow(key)"),
            holders.replace("registry.getHolderOrThrow(key)", "registry.<Biome>getHolderOrThrow(key)"),
            holders.replace("return entry;", "consume(registry); return entry;"),
            holders.replace("ResourceKey<Biome> key", "ResourceKey<?> key"),
            holders.replace("ResourceKey<Biome> key", "ResourceKey<Biome>... key"),
            holders.replace("net.minecraft.core.Holder", "other.Holder"),
            holders.replace("final Holder.Reference", "final Holder./*retain*/Reference"),
            holders.replace("final Holder.Reference", "final Holder. @Kind Reference"),
            holders.replace("entry = registry", "second = null, entry = registry"),
            holders.replace("registry = view", "a = null, registry = view"),
            holders.replace("class KeyPair", "class KeyPair<Holder>"),
            holders.replace("final Holder.Reference<Biome>", "final Holder.Reference<?>"),
            holders.replace("final Holder.Reference", "final Reference"),
            holders.replace("return entry;", "boolean b = key instanceof Object entry; return entry;"),
        )) hold(keyFile, unit)
    }

    @Test fun alreadyBaseTypedAndDirectNativeConsumptionNeedNoAdditionalChange() {
        val base = holders.replace("final Holder.Reference", "final Holder")
        put(mapOf(keyFile to base))
        val applied = Forge1192RegistryOwners.apply(root)
        assertEquals(listOf(id), applied.changes.map { it.ruleId })
        assertTrue(applied.refusals.isEmpty() && applied.errors.isEmpty())
        assertContains(keyFile.readText(), "final Holder<Biome> entry = registry.getHolderOrThrow(key);")
    }
}
