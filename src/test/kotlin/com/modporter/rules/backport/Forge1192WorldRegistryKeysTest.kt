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

    private val returned = keys.substringBefore("final class KeyPair") + """
        final class KeyPair {
            static ResourceKey<Biome> at(ResourceLocation id) {
                return ResourceKey.create(Registries.BIOME, id);
            }
        }
    """.trimIndent()
    private val sound = """
        package example;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.tags.TagKey;
        final class KeyPair {
            static TagKey<SoundEvent> at(ResourceLocation id) {
                return TagKey.create(Registries.SOUND_EVENT, id);
            }
        }
    """.trimIndent()

    private fun singleEdit(input: String, expected: String, rule: String = id) {
        put(mapOf(keyFile to input))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(listOf(rule), dry.changes.map { it.ruleId })
        assertEquals(input, keyFile.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(expected, keyFile.readText())
        assertEquals(0, Forge1192RegistryOwners.analyze(root).changeCount)
    }

    @Test fun directReturnRequiresTheMatchingResourceElement() {
        val expected = returned.replace(registry, target).replace("Registries.BIOME", "Registry.BIOME_REGISTRY")
        singleEdit(returned, expected)
        singleEdit(returned.replace("Biome>", "Level>").replace("BIOME,", "DIMENSION,"),
            expected.replace("Biome>", "Level>").replace("BIOME_REGISTRY,", "DIMENSION_REGISTRY,"))
    }

    @Test fun foldedKeyImportsStillHaveTheIdenticalOwnerAndResult() {
        val expected = returned.replace(registry, target).replace("Registries.BIOME", "Registry.BIOME_REGISTRY")
        for (shape in listOf("net.minecraft.core . registries.Registries", "net.minecraft.core.\n    registries.Registries"))
            singleEdit(returned.replace(registry, shape), expected)
    }

    @Test fun qualifiedWorldKeyMayContainWhitespaceWithoutAddingAnImport() {
        val source = returned.replace("import $registry;\n", "")
        singleEdit(source.replace("Registries.BIOME", "net.minecraft . core.registries.Registries.BIOME"),
            source.replace("Registries.BIOME", "$target.BIOME_REGISTRY"))
    }

    @Test fun preservedTheOriginalContractForAnExplicitLocal() {
        val code = returned.replace("return ResourceKey.create", "ResourceKey<Biome> key = ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id); return key;")
        singleEdit(code.replace(registry, "net.minecraft.core. registries .Registries"),
            code.replace(registry, target).replace("Registries.BIOME", "Registry.BIOME_REGISTRY"))
    }

    @Test fun noFallThroughForTagKeysWithSpacedImports() {
        val expected = sound.replace(registry, target).replace("Registries.SOUND_EVENT", "Registry.SOUND_EVENT_REGISTRY")
        singleEdit(sound.replace(registry, "net.minecraft .core.registries . Registries"),
            expected, "forge1192-native-tag-key-owner")
        singleEdit(sound.replace(registry, "net.minecraft.core.\r\n  registries.Registries"),
            expected, "forge1192-native-tag-key-owner")
    }

    @Test fun wildcardDoesNotProveTheRegistryOwner() {
        for (input in listOf(returned, sound))
            hold(keyFile, input.replace(registry, "net.minecraft.core.registries.*"))
    }

    @Test fun holdsCommentsWithinNamesInsteadOfDroppingThem() {
        for (input in listOf(returned, sound)) {
            hold(keyFile, input.replace(registry, "net.minecraft.core./*keep*/registries.Registries"))
            hold(keyFile, input.replace("Registries.", "Registries./*retain*/"))
        }
        hold(keyFile, returned.replace("import $registry;\n", "")
            .replace("Registries.BIOME", "net.minecraft./*here*/core.registries.Registries.BIOME"))
    }

    @Test fun returnInsideALambdaIsNotTheEnclosingMethodResult() {
        hold(keyFile, returned.replace("return ResourceKey.create", "java.util.function.Supplier<Object> next = () -> { return ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id); }; return null;"))
        hold(keyFile, returned.replace("return ResourceKey.create", "if (id != null) { return ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id); } return null;"))
    }

    @Test fun wrongOrErasedReturnAndUnknownLocationAreNotEvidence() {
        for (type in listOf("ResourceKey<Level>", "ResourceKey", "Object", "ResourceKey<?>"))
            hold(keyFile, returned.replace("ResourceKey<Biome>", type))
        hold(keyFile, returned.replace("ResourceLocation id", "Object id"))
        hold(keyFile, returned.replace("ResourceLocation id", "ResourceLocation... id"))
        hold(keyFile, returned.replace("return ResourceKey.create", "return (ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id));"))
    }

    @Test fun directReturnNeverSubstitutesAnUnprovedRegistryLookup() {
        hold(keyFile, returned.replace("return ResourceKey.create", "var key = ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id); return key;"))
        hold(keyFile, returned.replace("at(ResourceLocation id)", "at(ResourceLocation id, Object Registries)"))
        hold(keyFile, returned.replace("class KeyPair", "class KeyPair extends Other"))
        hold(keyFile, returned.replace("ResourceKey.create", "Other.create"))
    }

    @Test fun projectOwnerDoesNotBecomeNativeFromProse() {
        val project = returned.replace(registry, "owned.Registries") + "\n// $registry.BIOME"
        put(mapOf(keyFile to project))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.refusals.isEmpty() && dry.errors.isEmpty() && dry.changes.isEmpty())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(project, keyFile.readText())
    }

    @Test fun sameQualifiedOwnerElsewhereStillInvalidatesTheProof() {
        val local = root.resolve("src/test/java/net/minecraft/core/registries/Registries.java")
        val input = mapOf(keyFile to returned.replace(registry, "net.minecraft.core . registries.Registries"),
            local to "package net.minecraft.core.registries; public class Registries {}")
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    private val directFq = returned.replace("Registries.BIOME", "$registry.BIOME")
    private val soundFq = sound.replace("Registries.SOUND_EVENT", "$registry.SOUND_EVENT")
    private val tagRule = "forge1192-native-tag-key-owner"

    @Test fun dropOnlyTheRedundantSourceImportOnQualifiedWorldReads() {
        val expected = returned.replace("import $registry;\n", "")
            .replace("Registries.BIOME", "$target.BIOME_REGISTRY")
        singleEdit(directFq, expected)
    }

    @Test fun qualifiedWorldLocalKeepsItsOwnTargetImport() {
        fun local(s: String) = s.replace("return ResourceKey.create", "ResourceKey<Biome> value = ResourceKey.create")
            .replace(", id);", ", id); return value;")
        val input = directFq.replace("import $registry;", "import $registry;\nimport $target;")
        singleEdit(local(input), local(input.replace("import $registry;\n", "")
            .replace("$registry.BIOME", "$target.BIOME_REGISTRY")))
    }

    @Test fun removingASourceOnlyImportDoesNotConsumeAnOwnerComment() {
        hold(keyFile, directFq.replace("import $registry;", "import net.minecraft.core./*retain*/registries.Registries;"))
        hold(keyFile, soundFq.replace("import $registry;", "import net.minecraft.core./*retain*/registries.Registries;"))
    }

    @Test fun qualifiedTagOwnerDoesNotRequireOrAddAShortImport() {
        val expected = soundFq.replace("import $registry;\n", "").replace("$registry.SOUND_EVENT", "$target.SOUND_EVENT_REGISTRY")
        singleEdit(soundFq, expected, tagRule)
        singleEdit(soundFq.replace("import $registry;\n", ""), expected, tagRule)
        singleEdit(soundFq.replace("$registry.SOUND_EVENT", "net.minecraft.core.registries . Registries.SOUND_EVENT"),
            expected, tagRule)
    }

    private val pair = soundFq.replace("return TagKey.create",
        "TagKey<SoundEvent> other = TagKey.create(Registries.SOUND_EVENT, id);\n        return TagKey.create")

    @Test fun shortAndQualifiedTagConsumersArePlannedTogether() {
        put(mapOf(keyFile to pair))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(listOf(tagRule, tagRule), dry.changes.map { it.ruleId })
        assertEquals(pair, keyFile.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        val expected = pair.replace("import $registry;", "import $target;")
            .replace("($registry.SOUND_EVENT", "($target.SOUND_EVENT_REGISTRY")
            .replace("(Registries.SOUND_EVENT", "(Registry.SOUND_EVENT_REGISTRY")
        assertEquals(expected, keyFile.readText())
        assertEquals(0, Forge1192RegistryOwners.analyze(root).changeCount)
    }

    @Test fun noPartialRewriteWhenTheDestinationNameIsCaptured() {
        hold(keyFile, pair.replace("class KeyPair {", "class KeyPair { static final class Registry {}"))
        hold(keyFile, pair.replace("class KeyPair {", "class KeyPair { static Object Registry;"))
    }

    @Test fun qualifiedTagOwnerCannotAssumeAnOpenRootOrAProjectCall() {
        hold(keyFile, soundFq.replace("class KeyPair {", "class KeyPair { static Object net;"))
        hold(keyFile, soundFq.replace("import $registry;", "import other.*;"))
        hold(keyFile, soundFq.replace("TagKey.create", "Other.create"))
        hold(keyFile, soundFq.replace("class KeyPair {", "class KeyPair extends Parent {"))
    }

    @Test fun extraClassOrMethodUseCannotBeLeftBehind() {
        hold(keyFile, pair.replace("class KeyPair {", "class KeyPair { Class<?> old = Registries.class;"))
        hold(keyFile, directFq.replace("class KeyPair {", "class KeyPair { Class<?> old = Registries.class;"))
        hold(keyFile, directFq.replace("return ResourceKey.create", "$registry.tagsDirPath(null); return ResourceKey.create"))
    }

    @Test fun unknownFieldOrConstructorCannotSplitTheTagUnit() {
        hold(keyFile, pair.replace("$registry.SOUND_EVENT", "$registry.UNKNOWN"))
        hold(keyFile, pair.replace("return TagKey.create", "return Other.create"))
    }

    @Test fun projectTypeAtTheExactQualifiedTagOwnerIsNotTheSdk() {
        val peerFile = root.resolve("src/main/java/net/minecraft/core/registries/Alias.java")
        val input = mapOf(keyFile to soundFq, peerFile to "package net.minecraft.core.registries; class Registries {}")
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    private fun staticForm(template: String, field: String) =
        template.replace("import $registry;", "import static $registry.$field;")
            .replace("Registries.$field,", "$field,")

    private fun staticTarget(text: String, field: String) =
        text.replace("import static $registry.$field;", "import static $target." + field + "_REGISTRY;")
            .replace("($field,", "(" + field + "_REGISTRY,")

    private val staticWorld = staticForm(returned, "BIOME")
    private val staticTag = staticForm(sound, "SOUND_EVENT")

    @Test fun directStaticKeySharesTheTypedCreationProof() {
        singleEdit(staticWorld, staticTarget(staticWorld, "BIOME"))
        val local = staticWorld.replace("return ResourceKey.create", "ResourceKey<Biome> value = ResourceKey.create")
            .replace("BIOME, id);", "BIOME, id); return value;")
        singleEdit(local, staticTarget(local, "BIOME"))
    }

    @Test fun directStaticTagKeyKeepsTheNativeCall() {
        singleEdit(staticTag, staticTarget(staticTag, "SOUND_EVENT"), tagRule)
        val folded = staticTag.replace("registries.Registries.", "registries . Registries.")
        singleEdit(folded, staticTarget(staticTag, "SOUND_EVENT"), tagRule)
    }

    @Test fun everyStaticReadRetainsItsArgumentAndOrder() {
        val code = staticTag.replace("return TagKey.create",
            "TagKey.create(SOUND_EVENT, first()); return TagKey.create")
            .replace("class KeyPair {", "class KeyPair { static ResourceLocation first() { return null; }")
        put(mapOf(keyFile to code))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertEquals(listOf(tagRule, tagRule), dry.changes.map { it.ruleId })
        assertEquals(code, keyFile.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(staticTarget(code, "SOUND_EVENT"), keyFile.readText())
    }

    @Test fun wildcardImportsCannotBeRetargetedWholesale() {
        hold(keyFile, staticWorld.replace("$registry.BIOME;", "$registry.*;"))
        hold(keyFile, staticTag.replace("$registry.SOUND_EVENT;", "$registry.*;"))
        hold(keyFile, sound.replace("import $registry;", "import net.minecraft.core.registries.*;\nimport $registry;"))
    }

    @Test fun anUnrelatedPackageStarDoesNotMaskTheExplicitTagOwner() {
        val code = sound.replace("import $registry;", "import other.*;\nimport $registry;")
        singleEdit(code, code.replace(registry, target).replace("Registries.SOUND_EVENT", "Registry.SOUND_EVENT_REGISTRY"), tagRule)
    }

    @Test fun staticFieldNamesMustNotBindAParameterMemberOrLocal() {
        hold(keyFile, staticWorld.replace("ResourceLocation id)", "ResourceLocation id, Object BIOME)"))
        hold(keyFile, staticWorld.replace("class KeyPair {", "class KeyPair { static Object BIOME_REGISTRY;"))
        hold(keyFile, staticTag.replace("return TagKey.create", "Object SOUND_EVENT_REGISTRY = null; return TagKey.create"))
        hold(keyFile, staticTag.replace("class KeyPair {", "class KeyPair { static Object SOUND_EVENT;"))
    }

    @Test fun staticKeysCannotAssumeAnInheritedOwnerOrReceiver() {
        hold(keyFile, staticWorld.replace("class KeyPair {", "class KeyPair extends Other {"))
        hold(keyFile, staticTag.replace("class KeyPair {", "class KeyPair implements Other {"))
        hold(keyFile, staticTag.replace("TagKey.create", "Other.create"))
        hold(keyFile, staticWorld.replace("import net.minecraft.resources.ResourceKey", "import other.ResourceKey"))
    }

    @Test fun staticKeysCannotRetypeAnErasedOrMismatchedSink() {
        hold(keyFile, staticWorld.replace("ResourceKey<Biome>", "ResourceKey<Level>"))
        hold(keyFile, staticWorld.replace("ResourceKey<Biome>", "Object"))
        hold(keyFile, staticWorld.replace("ResourceLocation id", "Object id"))
        hold(keyFile, staticWorld.replace("ResourceLocation id", "ResourceLocation... id"))
    }

    @Test fun anotherImportOrReadBlocksTheWholeStaticPlan() {
        hold(keyFile, staticTag.replace("return TagKey.create", "inspect(SOUND_EVENT); return TagKey.create"))
        hold(keyFile, staticWorld.replace("class KeyPair {", "class KeyPair { Object other = BIOME;"))
        hold(keyFile, staticWorld.replace("import static", "import static other.Keys.BIOME_REGISTRY;\nimport static"))
        hold(keyFile, staticTag.replace("import static", "import static other.Keys.*;\nimport static"))
    }

    @Test fun staticImportCommentIsNotDiscarded() {
        hold(keyFile, staticWorld.replace("registries.Registries", "registries./*owner*/Registries"))
    }

    @Test fun foreignStaticOwnerIsNotInferredFromItsConstant() {
        val other = staticTag.replace(registry, "studio.lookup.Keys") + "\n// $registry.SOUND_EVENT"
        put(mapOf(keyFile to other))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty() && dry.changes.isEmpty())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(other, keyFile.readText())
    }

    @Test fun sameQualifiedStaticOwnerStillInvalidatesTheSdkProof() {
        val local = root.resolve("src/test/java/net/minecraft/core/registries/Registries.java")
        val input = mapOf(keyFile to staticWorld, local to "package net.minecraft.core.registries; public class Registries {}")
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    private val builtins = "net.minecraft.core.registries.BuiltInRegistries"
    private val simpleBuiltin = """
        package example;
        import $builtins;
        import java.lang.Object;
        final class KeyPair {
            static Object at() { return BuiltInRegistries.SOUND_EVENT; }
        }
    """.trimIndent()

    private fun annotated(body: String, name: String) =
        body.replace("final class KeyPair", "@$name\nfinal class KeyPair")

    private fun projectMarker() = put(mapOf(main.resolve("Registry.java") to
        "package example; public @interface Registry { @interface Note { String value() default \"\"; } }"))

    @Test fun typedKeyDoesNotCaptureASamePackageMarker() {
        projectMarker()
        val code = annotated(returned, "Registry")
        singleEdit(code, code.replace("import $registry;\n", "")
            .replace("Registries.BIOME", "$target.BIOME_REGISTRY"))
    }

    @Test fun nestedTagMarkerKeepsTheOriginalLexicalReceiver() {
        projectMarker()
        val code = annotated(sound, "Registry.Note(\"echo\")")
        singleEdit(code, code.replace("import $registry;\n", "")
            .replace("Registries.SOUND_EVENT", "$target.SOUND_EVENT_REGISTRY"), tagRule)
    }

    @Test fun rawBuiltinReadKeepsBothNestedAnnotationAndArguments() {
        projectMarker()
        val code = annotated(simpleBuiltin, "Registry.Note(value = \"wind\")")
        singleEdit(code, code.replace("import $builtins;\n", "")
            .replace("BuiltInRegistries.SOUND_EVENT", "$target.SOUND_EVENT"), "forge1192-registry-owner")
    }

    @Test fun typeUseAnnotationIsNotAClassOrInterfaceNode() {
        put(mapOf(main.resolve("Registry.java") to
            "package example; @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE_USE) public @interface Registry {}"))
        val code = returned.replace("ResourceKey<Biome>", "ResourceKey<@Registry Biome>")
        singleEdit(code, code.replace("import $registry;\n", "")
            .replace("Registries.BIOME", "$target.BIOME_REGISTRY"))
    }

    @Test fun unrelatedQualifierDoesNotCauseAQualificationChange() {
        projectMarker()
        val code = annotated(sound, "example.Registry.Note")
        singleEdit(code, code.replace(registry, target)
            .replace("Registries.SOUND_EVENT", "Registry.SOUND_EVENT_REGISTRY"), tagRule)
    }

    @Test fun aLongerAnnotationNameDoesNotCaptureTheImport() {
        put(mapOf(main.resolve("RegistryNote.java") to "package example; public @interface RegistryNote {}"))
        val code = annotated(returned, "RegistryNote")
        singleEdit(code, code.replace(registry, target).replace("Registries.BIOME", "Registry.BIOME_REGISTRY"))
    }

    @Test fun directStaticKeyImportDoesNotIntroduceARegistryType() {
        projectMarker()
        val code = annotated(staticWorld, "Registry.Note")
        singleEdit(code, staticTarget(code, "BIOME"))
    }

    @Test fun anExpressionNamedNetCannotBecomeThePackageRoot() {
        projectMarker()
        hold(keyFile, annotated(returned, "Registry").replace("ResourceLocation id)", "ResourceLocation id, String net)"))
        hold(keyFile, annotated(sound, "Registry.Note").replace("ResourceLocation id)", "ResourceLocation id, String net)"))
        hold(keyFile, annotated(simpleBuiltin, "Registry").replace("at()", "at(String net)"))
    }

    @Test fun aWildcardOrStaticRootCannotJustifyQualification() {
        projectMarker()
        hold(keyFile, annotated(sound, "Registry").replace("import $registry;", "import $registry;\nimport other.*;"))
        hold(keyFile, annotated(simpleBuiltin, "Registry").replace("import $builtins;",
            "import $builtins;\nimport static other.Names.net;"))
    }

    @Test fun commentsInAnImportAreNotRemovedToPreserveAnAnnotation() {
        projectMarker()
        hold(keyFile, annotated(simpleBuiltin, "Registry.Note").replace("registries.BuiltInRegistries",
            "registries./* kept */BuiltInRegistries"))
    }

    @Test fun annotationNamesDoNotLicenseAnUnresolvedParent() {
        projectMarker()
        hold(keyFile, annotated(simpleBuiltin, "Registry").replace("class KeyPair", "class KeyPair extends Other"))
        hold(keyFile, annotated(sound, "Registry").replace("class KeyPair", "class KeyPair implements Other"))
    }

    @Test fun bothFormsOfTheSameFieldKeepOneExplicitOwner() {
        projectMarker()
        val code = annotated(pair, "Registry.Note")
        put(mapOf(keyFile to code))
        val dry = Forge1192RegistryOwners.analyze(root)
        assertEquals(listOf(tagRule, tagRule), dry.changes.map { it.ruleId })
        assertEquals(code, keyFile.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(code.replace("import $registry;\n", "")
            .replace("($registry.SOUND_EVENT", "($target.SOUND_EVENT_REGISTRY")
            .replace("(Registries.SOUND_EVENT", "($target.SOUND_EVENT_REGISTRY"), keyFile.readText())
    }

    private val tagPath = "src/main/java/land/keys/Regions.java"
    private val domainPath = "src/main/java/land/values/Domain.java"
    private val domainCode = """
        package land.values;
        public final class Domain { public static final String ID = "folded_hills"; }
    """.trimIndent()
    private val alpine = """
        package land.keys;
        import $registry;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.tags.TagKey;
        import net.minecraft.world.level.biome.Biome;
        public class Regions {
            public static final TagKey<Biome> ROCK = TagKey.create(Registries.BIOME, new ResourceLocation("north", "hill/stone"));
        }
    """.trimIndent()
    private val regional = alpine.replace("import $registry;", "import land.values.Domain;\nimport $registry;")
        .replace("\"north\"", "Domain.ID")

    private var tagCase = 0
    private fun checkTags(
        declaration: String, edits: Int = 0, others: Map<String, String> = emptyMap(),
    ) {
        val dir = root.resolve("biome-case-${tagCase++}")
        val path = dir.resolve(tagPath)
        val all = others.mapKeys { dir.resolve(it.key) } + (path to declaration)
        put(all)
        val (dry, planned) = Forge1192RegistryOwners.preview(dir)
        all.unchanged()
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192RegistryOwners.analyze(dir))
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        if (edits == 0) {
            assertTrue(dry.changes.isEmpty() && planned.isEmpty(), "partial plan: $dry")
            assertEquals(id, dry.refusals.single().ruleId, "missing proof: $declaration")
            all.unchanged()
        } else {
            assertTrue(dry.refusals.isEmpty(), dry.toString())
            assertEquals(List(edits) { id }, dry.changes.map { it.ruleId })
            val expected = declaration.replace("import $registry;", "import $target;")
                .replace("Registries.BIOME,", "Registry.BIOME_REGISTRY,")
            assertEquals(mapOf(path to expected), planned)
            assertEquals(expected, path.readText())
            all.filterKeys { it != path }.unchanged()
            val again = Forge1192RegistryOwners.apply(dir)
            assertTrue(again.changes.isEmpty() && again.refusals.isEmpty() && again.errors.isEmpty(), again.toString())
            assertEquals(expected, path.readText())
        }
    }

    @Test fun biomeTagFieldKeepsBothNativeArguments() {
        checkTags(alpine, 1)
        checkTags(alpine.replace("\"north\"", "\"a-1.b_c\"").replace("hill/stone", "z_y/01.a-2"), 1)
        checkTags(alpine.replace("public static final", "private static final"), 1)
    }

    @Test fun biomeTagNamespaceCanBeAnExplicitPublicStringConstant() {
        checkTags(regional, 1, mapOf(domainPath to domainCode))
        checkTags(regional.replace("Domain.ID", "Domain.TERRAIN"), 1,
            mapOf(domainPath to domainCode.replace(" ID =", " TERRAIN =")))
    }

    @Test fun biomeTagKeepsTriviaAndInertStrings() {
        val text = alpine.replace("new ResourceLocation", "/* preserve */ new ResourceLocation")
            .replace("class Regions {", "class Regions {\n    static final String NOTE = \"Registries.BIOME\";")
        checkTags(text.replace("\n", "\r\n"), 1)
    }

    @Test fun biomeTagFieldsShareOneImportAndOneNamespaceWitness() {
        val line = regional.lineSequence().single { "TagKey.create" in it }
        checkTags(regional.replace(line, line + "\n" + line.replace("ROCK", "SAND").replace("stone", "sand")),
            2, mapOf(domainPath to domainCode))
    }

    @Test fun biomeTagDeclinesEmptyOrUnvalidatedIdentifiers() {
        for (value in listOf("\"\"", "\"North\"", "\"x:y\"", "null", "\"no\" + \"rth\"", "id()")) {
            checkTags(alpine.replace("\"north\"", value))
            checkTags(alpine.replace("\"hill/stone\"", value))
        }
        checkTags(alpine.replace("\"north\"", "\"north/east\""))
    }

    @Test fun biomeTagCannotTakeAnUnknownLocationOrAFactoryOverload() {
        checkTags(alpine.replace("\"north\", \"hill/stone\"", "\"north:hill/stone\""))
        checkTags(alpine.replace("new ResourceLocation(\"north\", \"hill/stone\")", "stored"))
        checkTags(alpine.replace("new ResourceLocation", "new alias.ResourceLocation"))
        checkTags(alpine.replace("TagKey.create", "TagKey.<Biome>create"))
        checkTags(alpine.replace("TagKey.create", "Factory.create"))
    }

    @Test fun biomeTagRequiresOneDirectStaticFinalDeclaration() {
        for (shape in listOf("static", "final", "", "static volatile")) {
            checkTags(alpine.replace("static final", shape))
        }
        checkTags(alpine.replace("));", ")), OTHER = ROCK;"))
        checkTags(alpine.replace("= TagKey.", "= (TagKey.").replace("));", ")));"))
        checkTags(alpine.replace("public static final TagKey<Biome> ROCK =", "static TagKey<Biome> get() { return")
            .replace("));", ")); }"))
    }

    @Test fun biomeTagCannotBorrowTheGenericResultOfAnotherWorldKey() {
        for (type in listOf("Object", "TagKey<?>", "TagKey<? extends Biome>", "TagKey<Object>", "ResourceKey<Biome>")) {
            checkTags(alpine.replace("TagKey<Biome>", type))
        }
        checkTags(alpine.replace("Registries.BIOME", "Registries.DIMENSION_TYPE"))
    }

    @Test fun biomeTagRequiresAllFourNativeImports() {
        for (owner in listOf("tags.TagKey", "world.level.biome.Biome", "resources.ResourceLocation")) {
            checkTags(alpine.replace("net.minecraft.$owner", "local.${owner.substringAfterLast('.')}"))
        }
        checkTags(alpine.replace("class Regions", "class Regions<T>"))
        checkTags(alpine.replace("class Regions", "class Regions extends Parent"))
        checkTags(alpine.replace("class Regions", "class Regions implements Marker"))
        checkTags(alpine.replace("public class Regions", "@Mixin public class Regions"))
    }

    @Test fun biomeTagDeclinesNamesWithValueOrTypeCapture() {
        for (name in listOf("TagKey", "ResourceLocation", "Biome", "Registries", "Registry", "net")) {
            checkTags(alpine.replace("class Regions {", "class Regions { static Object $name;"))
            checkTags(alpine.replace("class Regions {", "class Regions { static class $name {}"))
        }
        checkTags(regional.replace("class Regions {", "class Regions { static Domain Domain;"),
            others = mapOf(domainPath to domainCode))
    }

    @Test fun biomeTagPreservesPotentialAnnotationResolution() {
        checkTags(alpine.replace("public class Regions", "@Registry public class Regions"))
        checkTags(alpine.replace("public class Regions", "@Registry.Marker public class Regions"))
        checkTags(alpine.replace("Registries.BIOME", "Registries./* keep */BIOME"))
    }

    @Test fun biomeTagRejectsNonliteralMutableOrPrivateNamespaceSources() {
        for (other in listOf(
            domainCode.replace("\"folded_hills\"", "\"\""),
            domainCode.replace("\"folded_hills\"", "\"UPPER\""),
            domainCode.replace("\"folded_hills\"", "System.getProperty(\"owner\")"),
            domainCode.replace("public static", "private static"),
            domainCode.replace("static final String", "static String"),
            domainCode.replace("static final String", "final String"),
            domainCode.replace("String ID", "Object ID"),
            domainCode.replace("class Domain", "class Domain extends Base"),
        )) checkTags(regional, others = mapOf(domainPath to other))
    }

    @Test fun biomeTagCannotResolveAConstantFromAnotherSourceSet() {
        val testCopy = domainPath.replace("/main/", "/test/")
        checkTags(regional)
        checkTags(regional, others = mapOf(testCopy to domainCode))
        checkTags(regional, others = mapOf(domainPath to domainCode, testCopy to domainCode))
        checkTags(regional, others = mapOf(domainPath.replace("Domain.java", "Alias.java") to domainCode))
    }

    @Test fun biomeTagClosesProjectOwnersAndPackageSegments() {
        val peerPath = "src/other/java/elsewhere/Peer.java"
        for (alias in listOf(
            "package land.keys; class Registry {}",
            "package net.minecraft.tags; class TagKey {}",
            "package land; class keys {}",
            "package land.values; class String {}",
            "package land; class values {}",
        )) checkTags(regional, others = mapOf(domainPath to domainCode, peerPath to alias))
        checkTags(regional, 1, mapOf(domainPath to domainCode, peerPath to "package elsewhere; class Peer {}"))
    }

    @Test fun biomeTagDoesNotBorrowAnotherNestedRootOrATypeFromANonJavaPeer() {
        checkTags(alpine, others = mapOf("src/main/kotlin/Peer.kt" to "class Peer"))
        checkTags(alpine, others = mapOf(
            "src/other/settings.gradle" to "",
            "src/other/build.gradle" to "",
            "src/other/src/main/java/elsewhere/Peer.java" to "package elsewhere; class Peer {}",
        ))
    }

    @Test fun oneInvalidTagRetainsTheWholeUnitAndAnyEarlierUnit() {
        val second = alpine.lineSequence().single { "TagKey.create" in it }.replace("ROCK", "OTHER")
        checkTags(alpine.replace("class Regions {", "class Regions {\n" + second.replace("\"north\"", "\"\"")))
        checkTags(alpine.replace("class Regions {", "class Regions {\n" + second.replace("TagKey.create", "Custom.create")))
        checkTags(alpine.replace("\"north\"", "\"\""), others = mapOf(
            "src/main/java/example/KeyPair.java" to keys,
        ))
    }
}
