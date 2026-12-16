package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192FixedBiomeGeneratorTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192FixedBiomeGenerator
    private val file get() = root.resolve("src/main/java/trial/QuietGenerator.java")
    private val use get() = root.resolve("src/main/java/factory/HabitatFactory.java")
    private val source = """
        package trial;

        import com.mojang.serialization.Codec;
        import com.mojang.serialization.codecs.RecordCodecBuilder;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Holder;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.server.level.WorldGenRegion;
        import net.minecraft.world.level.LevelHeightAccessor;
        import net.minecraft.world.level.NoiseColumn;
        import net.minecraft.world.level.StructureManager;
        import net.minecraft.world.level.WorldGenLevel;
        import net.minecraft.world.level.biome.Biome;
        import net.minecraft.world.level.biome.BiomeManager;
        import net.minecraft.world.level.biome.FixedBiomeSource;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.chunk.ChunkAccess;
        import net.minecraft.world.level.chunk.ChunkGenerator;
        import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
        import net.minecraft.world.level.levelgen.GenerationStep;
        import net.minecraft.world.level.levelgen.Heightmap;
        import net.minecraft.world.level.levelgen.RandomState;
        import net.minecraft.world.level.levelgen.blending.Blender;
        import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
        import java.util.List;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.Executor;

        public final class QuietGenerator extends ChunkGenerator {
            public static final Codec<QuietGenerator> FORMAT = RecordCodecBuilder.create(row ->
                    row.group(Biome.CODEC.fieldOf("habitat").forGetter(it -> it.habitat))
                            .apply(row, QuietGenerator::new));
            private final Holder<Biome> habitat;
            public QuietGenerator(Holder<Biome> habitat) {
                super(new FixedBiomeSource(habitat));
                this.habitat = habitat;
            }
            @Override protected Codec<? extends ChunkGenerator> codec() { return FORMAT; }
            @Override public void createStructures(RegistryAccess access, ChunkGeneratorStructureState state,
                    StructureManager structures, ChunkAccess chunk, StructureTemplateManager templates) {
                // Keep empty: no structure starts.
            }
            @Override public void createReferences(WorldGenLevel world, StructureManager starts, ChunkAccess chunk) {}
            @Override public void applyCarvers(WorldGenRegion region, long seed, RandomState random,
                    BiomeManager biomes, StructureManager manager, ChunkAccess chunk, GenerationStep.Carving step) {}
            @Override public void applyBiomeDecoration(WorldGenLevel world, ChunkAccess chunk, StructureManager manager) {}
            @Override public void buildSurface(WorldGenRegion region, StructureManager manager, RandomState state, ChunkAccess chunk) {}
            @Override public void spawnOriginalMobs(WorldGenRegion world) {}
            @Override public int getGenDepth() { return 256; }
            @Override public int getSeaLevel() { return 64; }
            @Override public int getMinY() { return 0; }
            @Override public CompletableFuture<ChunkAccess> fillFromNoise(Executor jobs, Blender blend,
                    RandomState random, StructureManager manager, ChunkAccess target) {
                return CompletableFuture.completedFuture(target);
            }
            @Override public int getBaseHeight(int x, int z, Heightmap.Types mode, LevelHeightAccessor world,
                    RandomState random) { return world.getMinBuildHeight(); }
            @Override public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor world, RandomState random) {
                return new NoiseColumn(world.getMinBuildHeight(), new BlockState[0]);
            }
            @Override public void addDebugScreenInfo(List<String> lines, RandomState random, BlockPos pos) {
                lines.add("EMPTY " + getGenDepth());
            }
        }
    """.trimIndent()
    // Shape after the existing world registry-key pass.
    private val caller = """
        package factory;

        import trial.QuietGenerator;
        import net.minecraft.core.Holder;
        import net.minecraft.core.Registry;
        import net.minecraft.server.MinecraftServer;
        import net.minecraft.world.level.biome.Biome;
        import net.minecraft.world.level.biome.Biomes;
        import net.minecraft.world.level.dimension.LevelStem;
        import net.minecraft.world.level.dimension.DimensionType;

        public final class HabitatFactory {
            public static LevelStem make(MinecraftServer host, Holder<DimensionType> type) {
                Holder<Biome> desired = host.registryAccess()
                        .registryOrThrow(Registry.BIOME_REGISTRY)
                        .getHolderOrThrow(Biomes.DESERT);
                LevelStem stem = new LevelStem(type, new QuietGenerator(desired));
                return stem;
            }
        }
    """.trimIndent()

    private fun setup(a: String = source, b: String = caller) {
        file.parent.createDirectories()
        use.parent.createDirectories()
        file.writeText(a)
        use.writeText(b)
    }

    private fun unchanged(a: String = source, b: String = caller) {
        setup(a, b)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = pass.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), a + b)
        assertEquals(dry.refusals, pass.apply(root).refusals)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun carriesContextIntoBothCodecAndExplicitFactory() {
        setup()
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = pass.analyze(root)
        assertEquals(9, dry.changes.size, dry.refusals.toString())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        val wet = pass.apply(root)
        assertEquals(dry.changes, wet.changes)
        val want = source.replace("chunk.ChunkGeneratorStructureState;", "levelgen.structure.StructureSet;")
            .replace("ChunkGeneratorStructureState state", "RandomState state")
            .replace("Manager templates)", "Manager templates, long mpSeed)")
            .replace("row.group", "commonCodec(row).and")
            .replace("Generator(Holder", "Generator(net.minecraft.core.Registry<StructureSet> mpStructures, Holder")
            .replace("super(new", "super(mpStructures, java.util.Optional.empty(), new")
        assertEquals(want, file.readText())
        val factory = caller.replace("Holder<Biome> desired = host.registryAccess()",
            "final var mpAccess = host.registryAccess();\n        Holder<Biome> desired = mpAccess")
            .replace("QuietGenerator(desired)", "QuietGenerator(mpAccess.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), desired)")
        assertEquals(factory, use.readText())
        val repeat = pass.apply(root)
        assertTrue(repeat.changes.isEmpty() && repeat.refusals.isEmpty())
    }

    @Test fun keepsEmptyBodiesCommentsAndExactLineEndings() {
        val raw = source.replace("    ", "\t").replace("\n", "\r\n")
        setup(raw)
        use.deleteIfExists()
        assertEquals(6, pass.apply(root).changes.size)
        val after = file.readText()
        assertTrue(after.contains("// Keep empty: no structure starts."))
        assertEquals(raw.substringAfter("templates)"), after.substringAfter("mpSeed)"))
        assertEquals(raw.count { it == '\r' }, after.count { it == '\r' })
    }

    @Test fun holdsAnyUnprovedStateConsumerOrConstructor() {
        for ((old, new) in listOf(
            "// Keep" to "generate(chunk); // Keep",
            "starts, ChunkAccess chunk) {}" to "starts, ChunkAccess chunk) { log(); }",
            "state," to "mpSeed,",
            "RecordCodecBuilder.create" to "Other.create",
            "it.habitat" to "it.other",
            "FixedBiomeSource(habitat)" to "FixedBiomeSource(pick())",
            "this.habitat = habitat" to "this.habitat = get()",
            "core.RegistryAccess" to "foreign.RegistryAccess",
            "levelgen.RandomState" to "levelgen.RandomStateWrong",
            "@Override public void createStructures" to "public void createStructures",
            "import java.util.List;" to "import static trial.Any.*; import java.util.List;"
        )) {
            assertTrue(old in source)
            unchanged(a = source.replace(old, new))
        }
    }

    @Test fun holdsUnknownCallerWithoutEditingTheCodec() {
        for ((old, new) in listOf(
            "QuietGenerator(desired)" to "QuietGenerator(select())",
            "MinecraftServer host" to "Object host",
            "LevelStem stem" to "log(); LevelStem stem",
            "host.registryAccess()" to "load().registryAccess()",
            "Registry.BIOME_REGISTRY" to "Registry.DIMENSION_TYPE_REGISTRY",
            "Biomes.DESERT" to "choose()",
            "return stem;" to "var mpAccess = 1; return stem;",
            "LevelStem(type," to "LevelStem(find(),"
        )) {
            assertTrue(old in caller)
            unchanged(b = caller.replace(old, new))
        }
    }

    @Test fun deniesPeerFactoryEscapesAndShadowedOwners() {
        val peer = root.resolve("src/test/java/peer/Extra.java")
        peer.parent.createDirectories()
        for (text in listOf(
            "class Shadow extends QuietGenerator {}",
            "class Extra { Object f = QuietGenerator::new; }",
            "class Extra { Object f = new QuietGenerator(holder); }",
            "class Extra { Object f = QuietGenerator.class; }",
            "class Extra { void generate() { world.createStructures(); } }",
            "package net.minecraft.world.level.chunk; class ChunkGenerator {}",
            "@Mixin(QuietGenerator.class) class Test {}",
            "class Broken {"
        )) {
            peer.writeText(text)
            unchanged()
            peer.deleteIfExists()
        }
    }

    @Test fun acceptsOnlyARegistryBackedCodecSupplier() {
        val list = root.resolve("src/main/java/support/Catalogue.java")
        list.parent.createDirectories()
        val registration = catalogue
        list.writeText(registration)
        setup()
        assertEquals(9, pass.analyze(root).changes.size)
        assertEquals(9, pass.apply(root).changes.size)
        assertEquals(registration, list.readText())

        list.writeText(registration.replace("CHUNK_GENERATOR_REGISTRY", "BIOME_REGISTRY"))
        unchanged()
        list.writeText(registration.replace("WORLD.register", "external.register"))
        unchanged()
        list.writeText(registration)
        unchanged(b = caller.replace("return stem;", "support.Catalogue.QUIET.get(); return stem;"))
        val access = root.resolve("src/main/java/support/Access.java")
        for (use in listOf(
            "Object capture = Catalogue.WORLD;",
            "Object all = Catalogue.WORLD.getEntries();",
            "Object other = Catalogue.WORLD.register(\"else\", () -> external());",
            "void leak() { Catalogue.WORLD.getEntries().forEach(e -> e.get().parse(ops, value)); }",
            "Object reader = Catalogue.WORLD::getEntries;",
            "Object registry = net.minecraft.core.Registry.CHUNK_GENERATOR_REGISTRY;",
            "Object current = net.minecraft.core.registries.Registries.CHUNK_GENERATOR;"
        )) {
            access.writeText("package support; import support.Catalogue; class Access { $use }")
            unchanged()
        }
        access.writeText("package support; import support.Catalogue; class Access { " +
            "void attach(net.minecraftforge.eventbus.api.IEventBus bus) { Catalogue.WORLD.register(bus); } }")
        setup()
        assertEquals(9, pass.analyze(root).changes.size)
        assertEquals(9, pass.apply(root).changes.size)
    }

    @Test fun holdsRawOpsAndCodecEscapesOutsideTheRegistry() {
        val peer = root.resolve("src/test/java/peer/Peer.java")
        peer.parent.createDirectories()
        for (body in listOf(
            "import trial.QuietGenerator; class Peer { Object codec = QuietGenerator.FORMAT; }",
            "class Peer { Object codec = trial.QuietGenerator.FORMAT; }",
            "import static trial.QuietGenerator.FORMAT; class Peer { Object codec = FORMAT; }",
            "import trial.QuietGenerator; import com.mojang.serialization.Codec; class Peer { Codec<QuietGenerator> v; }"
        )) {
            peer.writeText("package peer; " + body)
            unchanged()
        }
        peer.deleteIfExists()
        unchanged(a = source.replace("return FORMAT;", "FORMAT.parse(ops, raw); return FORMAT;"))
        unchanged(a = source.replace("private final Holder<Biome>", "private static final Codec<?> B = FORMAT; private final Holder<Biome>"))
        unchanged(a = source.replace("private final Holder<Biome>", "private static final Codec<?> B = QuietGenerator.FORMAT; private final Holder<Biome>"))
    }

    private val catalogue = """
        package support;

        import trial.QuietGenerator;
        import com.mojang.serialization.Codec;
        import net.minecraft.core.Registry;
        import net.minecraft.world.level.chunk.ChunkGenerator;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.RegistryObject;

        public final class Catalogue {
            public static final DeferredRegister<Codec<? extends ChunkGenerator>> WORLD =
                DeferredRegister.create(Registry.CHUNK_GENERATOR_REGISTRY, "sample");
            public static final RegistryObject<Codec<QuietGenerator>> QUIET =
                WORLD.register("quiet", () -> QuietGenerator.FORMAT);
        }
    """.trimIndent()

    @Test fun rejectsPublicCodecDispatchEvenWhenNobodyNamesTheRegisteredGenerator() {
        val list = root.resolve("src/main/java/support/Catalogue.java")
        val consumer = root.resolve("src/main/java/consumer/Reader.java")
        list.parent.createDirectories()
        consumer.parent.createDirectories()
        list.writeText(catalogue)
        val header = "package consumer;\n"
        for (reader in listOf(
            "import net.minecraft.world.level.chunk.ChunkGenerator; class Reader {Object via = ChunkGenerator.CODEC;}",
            "class Reader {Object via = net.minecraft.world.level.dimension.LevelStem.CODEC;}",
            "class Reader {Object via = net.minecraft.world.level.levelgen.WorldGenSettings.CODEC;}",
            "class Reader {Object via = net.minecraft.world.level.levelgen.presets.WorldPreset.DIRECT_CODEC;}",
            "import static net.minecraft.world.level.chunk.ChunkGenerator.CODEC; class Reader {Object via = CODEC;}",
            "import net.minecraft.world.level.chunk.ChunkGenerator; class Reader {Object f(ChunkGenerator g){return g.CODEC;}}",
            "class Reader {Object read(com.mojang.serialization.Codec<?> c){return c;}}",
            "class Reader {static <T> Object read(com.mojang.serialization.DynamicOps<T> ops, T raw) {" +
                "return net.minecraft.world.level.chunk.ChunkGenerator.CODEC.parse(ops, raw);}}"
        )) {
            consumer.writeText(header + reader)
            unchanged()
        }
        consumer.writeText(header + "import com.mojang.serialization.Codec; " +
            "class Reader {static final Codec<Integer> SIZE = Codec.INT;}")
        setup()
        assertEquals(9, pass.analyze(root).changes.size)
        assertEquals(9, pass.apply(root).changes.size)
    }

    @Test fun stopsNativePackageGetterEvenWithoutRegistration() {
        val native = root.resolve("src/main/java/net/minecraft/world/level/chunk/Reader.java")
        val list = root.resolve("src/main/java/support/Catalogue.java")
        native.parent.createDirectories()
        list.parent.createDirectories()
        for (register in listOf(false, true)) {
            if (register) list.writeText(catalogue)
            val header = "package net.minecraft.world.level.chunk;\n"
            for (body in listOf(
                "final class Reader { Object expose(ChunkGenerator g){ return g.codec(); } }",
                "final class Reader { java.util.function.Function<ChunkGenerator,Object> f=ChunkGenerator::codec; }"
            )) {
                native.writeText(header + body)
                unchanged()
            }
            native.writeText(header + "final class Reader { Object expose(ChunkGenerator g){ return g; } }")
            setup()
            val clean = Forge1192JavaSources.snapshotWithPeers(root)
            val expected = pass.analyze(root)
            assertTrue(expected.refusals.isEmpty())
            assertEquals(9, expected.changes.size)
            assertEquals(clean, Forge1192JavaSources.snapshotWithPeers(root))
            assertEquals(expected.changes, pass.apply(root).changes)
        }
        native.deleteIfExists()
        val unrelated = root.resolve("src/main/java/peer/Reader.java")
        unrelated.parent.createDirectories()
        unrelated.writeText("package peer; final class Reader { int codec(){ return 2; } int get(){ return codec(); } }")
        setup()
        val positive = pass.analyze(root)
        assertTrue(positive.refusals.isEmpty())
        assertEquals(9, positive.changes.size)
        assertEquals(positive.changes, pass.apply(root).changes)
    }

    @Test fun exportedGetterFromAnotherSourceSetAlsoBlocksTheRewrite() {
        val peer = root.resolve("src/companion/java/net/minecraft/world/level/chunk/Reader.java")
        peer.parent.createDirectories()
        val sample = """
            package net.minecraft.world.level.chunk;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import java.util.function.Function;

            final class Reader {
                static Object expose(ChunkGenerator generator) {
                    return generator.codec();
                }

                static Function<ChunkGenerator, Object> indirect() {
                    return ChunkGenerator::codec;
                }
            }
        """.trimIndent() + "\n"
        peer.writeText(sample)
        // The generator is in main. A second source set can still observe it.
        setup()
        val before = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(sample, before[peer])
        val dry = pass.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty())
        val applied = pass.apply(root)
        assertEquals(dry.refusals, applied.refusals)
        assertTrue(applied.changes.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))

        val identity = "package net.minecraft.world.level.chunk;\n" +
            "final class Reader { static Object identity(ChunkGenerator value) { return value; } }\n"
        peer.writeText(identity)
        val clear = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        val planned = pass.analyze(root)
        assertTrue(planned.refusals.isEmpty())
        assertEquals(9, planned.changes.size)
        assertEquals(clear, Forge1192JavaSources.snapshotWithPeers(root))
        val actual = pass.apply(root)
        assertEquals(planned.changes, actual.changes)
        assertTrue(actual.refusals.isEmpty())
        assertEquals(identity, peer.readText())
    }

    private val modernCaller = caller
        .replace("net.minecraft.core.Registry;", "net.minecraft.core.registries.Registries;")
        .replace("Registry.BIOME_REGISTRY", "Registries.BIOME")

    private fun modernRegistration() {
        val catalog = root.resolve("src/main/java/support/Catalogue.java")
        catalog.parent.createDirectories()
        catalog.writeText(catalogue
            .replace("import trial.", "import loader.Forest;\nimport trial.")
            .replace("net.minecraft.core.Registry;", "net.minecraft.core.registries.Registries;")
            .replace("Registry.CHUNK_GENERATOR_REGISTRY, \"sample\"", "Registries.CHUNK_GENERATOR, Forest.ID"))
        val entry = root.resolve("src/main/java/loader/Forest.java")
        entry.parent.createDirectories()
        entry.writeText("""
            package loader;
            import support.Catalogue;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.eventbus.api.IEventBus;
            @Mod(Forest.ID)
            public final class Forest {
                public static final String ID = "forest";
                public Forest() {
                    IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
                    Catalogue.WORLD.register(bus);
                }
            }
        """.trimIndent())
    }

    private val predecessors = listOf(
        Forge1192HistoricalBuildDispatch,
        Forge1192DeferredGeneratorKey,
        Forge1192RegistryOwners
    )

    @Test fun previewsExactPredecessorBytesThenMatchesOrdinaryWrites() {
        setup(b = modernCaller)
        modernRegistration()
        val before = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        val files = before.keys.associateWith {
            java.nio.file.Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey")
        }
        val passes = predecessors + pass
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(files, before.keys.associateWith {
            java.nio.file.Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey")
        })
        val plan = dry.passResults.last()
        assertEquals(9, plan.changes.size, dry.passResults.toString())
        assertTrue(plan.refusals.isEmpty() && plan.changes.all { it.file in before })
        val wet = Pipeline(passes, dryRun = false).run(root)
        assertEquals(dry.passResults, wet.passResults)
        assertTrue(use.readText().contains("Registry.STRUCTURE_SET_REGISTRY"))
        assertTrue(file.readText().contains("commonCodec(row)"))
        assertTrue(Files.readString(root.resolve("src/main/java/support/Catalogue.java"))
            .contains("Registry.CHUNK_GENERATOR_REGISTRY"))
    }

    @Test fun rejectsIncompleteOrRewrittenHandoffsWithoutTouchingPeers() {
        setup(b = modernCaller)
        modernRegistration()
        val prior = Pipeline(predecessors, dryRun = true).run(root).passResults
        val original = Forge1192JavaSources.snapshotWithPeers(root)
        val first = prior.first()
        val key = prior[1]
        val owners = prior.last()
        val biome = owners.changes.single()
        assertEquals(9, pass.analyze(root, prior).changes.size)
        fun refused(rows: List<PassResult>) {
            val dry = pass.analyze(root, rows)
            assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
            assertEquals(original, Forge1192JavaSources.snapshotWithPeers(root))
        }
        refused(emptyList())
        refused(prior.drop(1))
        refused(listOf(first, owners, key))
        refused(listOf(first, key, owners, owners))
        refused(listOf(PassResult("review", emptyList())) + prior)
        refused(listOf(first, key.copy(errors = listOf("unproved")), owners))
        refused(listOf(first, key.copy(changes = emptyList()), owners))
        refused(listOf(first, key, owners.copy(changes = emptyList(), hiddenRuleChanges = mapOf(biome.ruleId to 1))))
        refused(listOf(first, key, owners.copy(changes = listOf(biome.copy(after = "Registry.OTHER")))))
        refused(listOf(first, key, owners.copy(changes = listOf(biome.copy(file = root.resolveSibling("outside.java"))))))
        refused(listOf(first, key, owners.copy(changes = listOf(biome.copy(line = biome.line + 1)))))
        refused(listOf(first.copy(changes = listOf(biome.copy(ruleId = "unknown"))), key, owners))
        val foreign = root.resolve("src/test/java/extra/Other.java")
        foreign.parent.createDirectories()
        foreign.writeText("package extra; import trial.QuietGenerator; class Other { Object leak = QuietGenerator.FORMAT; }")
        val afterPeer = Forge1192JavaSources.snapshotWithPeers(root)
        assertTrue(pass.analyze(root, prior).refusals.isNotEmpty())
        assertEquals(afterPeer, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun explainsWhyThePredecessorViewIsUnavailable() {
        setup(b = modernCaller)
        modernRegistration()
        val prior = Pipeline(predecessors, dryRun = true).run(root).passResults
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val issue = PassResult("Earlier check", emptyList(), errors = listOf("Unsupported mapping channel"))
        val rejected = listOf(prior.take(1) + issue + prior.drop(1), prior.drop(1))
        for (rows in rejected) {
            val dry = pass.analyze(root, rows)
            assertTrue(dry.changes.isEmpty())
            assertEquals("Cannot verify fixed-biome input from preceding passes; check earlier diagnostics and planned registry changes",
                dry.refusals.single().reason)
            assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        }
        assertEquals(9, pass.analyze(root, prior).changes.size)
    }

    @Test fun verifiedPredecessorsDoNotHideAnUnsupportedStructureBody() {
        setup(a = source.replace("// Keep", "state.toString(); // Keep"), b = modernCaller)
        modernRegistration()
        val prior = Pipeline(predecessors, dryRun = true).run(root).passResults
        assertTrue(prior.all { it.errors.isEmpty() && it.refusals.isEmpty() })
        assertEquals(2, prior.sumOf { it.changes.size })
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = pass.analyze(root, prior)
        assertTrue(dry.changes.isEmpty())
        assertEquals("Unverified fixed-biome codec, structure body, constructor use or generator dispatch",
            dry.refusals.single().reason)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun refusesStaleOwnerEvenWhenThePlanHasTheSamePath() {
        setup(b = modernCaller)
        val prior = Pipeline(predecessors, dryRun = true).run(root).passResults
        assertEquals(9, pass.analyze(root, prior).changes.size)
        use.writeText(modernCaller.replace("Registries.BIOME", "Registries.DIMENSION_TYPE"))
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val stale = pass.analyze(root, prior)
        assertTrue(stale.refusals.isNotEmpty() && stale.changes.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    private fun extraReads(): Path = root.resolve("src/main/java/reference/Types.java").also { extra ->
        extra.parent.createDirectories()
        extra.writeText("""
            package reference;
            import net.minecraft.core.registries.BuiltInRegistries;
            public class Types {
                public Object first() { return BuiltInRegistries.CUSTOM_STAT; }
                public Object last() { return BuiltInRegistries.POS_RULE_TEST; }
            }
        """.trimIndent())
    }

    @Test fun projectsAnEntireVerifiedFileForMultipleSiblingReads() {
        setup(b = modernCaller)
        val extra = extraReads()
        modernRegistration()
        val passes = predecessors + pass
        val before = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        val meta = before.keys.associateWith {
            Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey")
        }
        val dry = Pipeline(passes, dryRun = true).run(root)
        val owners = dry.passResults.first { it.passName == Forge1192RegistryOwners.name }
        assertEquals(2, owners.changes.count { it.file == extra })
        assertEquals(3, owners.changes.size)
        val expected = Forge1192RegistryOwners.preview(root)
        assertEquals(owners, expected.first.copy(registeredRuleIds = Forge1192RegistryOwners.registeredRuleIds))
        assertEquals(setOf(use, extra), expected.second.keys)
        assertEquals(9, dry.passResults.last().changes.size)
        assertTrue(dry.passResults.all { it.refusals.isEmpty() && it.errors.isEmpty() })
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(meta, before.keys.associateWith { Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey") })
        assertEquals(dry.passResults, Pipeline(passes, dryRun = false).run(root).passResults)
        assertEquals(expected.second.getValue(extra), extra.readText())
        assertTrue(extra.readText().contains("import net.minecraft.core.Registry;"))
        assertTrue(extra.readText().contains("return Registry.CUSTOM_STAT;"))
        assertTrue(extra.readText().contains("return Registry.POS_RULE_TEST;"))
    }

    @Test fun doesNotInferASiblingPlanFromOneReportedEdit() {
        setup(b = modernCaller)
        val extra = extraReads()
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val prior = Pipeline(predecessors, dryRun = true).run(root).passResults
        val owners = prior.last()
        val changed = owners.changes.first { it.file == extra }
        assertEquals(9, pass.analyze(root, prior).changes.size)
        val dropped = owners.copy(changes = owners.changes - changed)
        val hidden = dropped.copy(hiddenRuleChanges = mapOf(changed.ruleId to 1))
        val invented = owners.copy(changes = owners.changes.map {
            if (it == changed) it.copy(after = "Registry.BLOCK") else it
        })
        for (unverified in listOf(dropped, hidden, invented)) {
            val result = pass.analyze(root, prior.dropLast(1) + unverified)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
            assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        }
    }

    @Test fun aRefusedNeighborNeverLeaksAPartialOwnerView() {
        setup(b = modernCaller)
        val extra = extraReads()
        extra.writeText("""
            package reference;
            import java.util.*;
            class Types { Object read() { return net.minecraft.core.registries.BuiltInRegistries.ITEM; } }
        """.trimIndent())
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val (result, files) = Forge1192RegistryOwners.preview(root)
        assertTrue(result.changes.isEmpty() && result.refusals.single().file == extra && files.isEmpty())
        val dry = Pipeline(predecessors + pass, dryRun = true).run(root)
        assertTrue(dry.passResults.last().refusals.isNotEmpty() && dry.passResults.last().changes.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(dry.passResults, Pipeline(predecessors + pass, dryRun = false).run(root).passResults)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    private val ordered = listOf(
        Forge1192HistoricalBuildDispatch, Forge1192VersionProperties, Forge1192GradlePins,
        Forge1192DeferredGeneratorKey, Forge1192WorldGenScalars, Forge1192RegistryOwners,
        Forge1192DragonFightReads
    )

    private fun handoff(nonempty: Boolean = false): List<PassResult> {
        val sameUnit = modernCaller.replace("public final class HabitatFactory {", """
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.storage.WorldData;
            import net.minecraft.world.level.dimension.end.EndDragonFight;

            public final class HabitatFactory {
                public static long sampleSeed(WorldData world) {
                    if (world == null) throw new IllegalArgumentException("missing world");
                    return world.worldGenOptions().seed();
                }
                public static EndDragonFight query(ServerLevel level) {
                    if (level == null) throw new IllegalArgumentException("level");
                    return level.getDragonFight();
                }
        """.trimIndent())
        setup(if (nonempty) source.replace("// Keep", "state.toString(); // Keep") else source, sameUnit)
        modernRegistration()
        extraReads().writeText("""
            package reference;
            import net.minecraft.core.registries.Registries;
            public class Types {
                public static Object biome() { return Registries.BIOME; }
                public static Object tile() { return Registries.BLOCK; }
            }
        """.trimIndent())
        val rows = Pipeline(ordered, dryRun = true).run(root).passResults
        assertEquals(ordered.map { it.name }, rows.map { it.passName })
        assertEquals(listOf(0, 1, 1, 0, 0, 0, 0), rows.map { it.errors.size })
        assertEquals(listOf(0, 0, 0, 0, 0, 1, 0), rows.map { it.refusals.size })
        assertEquals(listOf(use, use, use), rows.takeLast(3).map { it.changes.single().file })
        return rows
    }

    private fun refusesHandoff(rows: List<PassResult>) {
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val result = pass.analyze(root, rows)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.refusals.single().reason.startsWith("Cannot verify fixed-biome input"))
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun sameCallerIsReplayedInOrderWithoutPublishingDuringAnalysis() {
        val rows = handoff()
        val before = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        val attributes = before.keys.associateWith { Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey") }
        val dry = pass.analyze(root, rows)
        assertEquals(9, dry.changes.size, dry.toString())
        assertTrue(dry.refusals.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        assertEquals(attributes, before.keys.associateWith { Files.readAttributes(it, "basic:size,lastModifiedTime,fileKey") })
        val wet = Pipeline(ordered + pass, dryRun = false).run(root).passResults
        assertEquals(rows, wet.dropLast(1))
        assertEquals(dry.copy(registeredRuleIds = pass.registeredRuleIds), wet.last())
        val callerOutput = use.readText()
        assertTrue(callerOutput.contains("world.worldGenSettings().seed()"))
        assertTrue(callerOutput.contains("level.dragonFight()"))
        assertTrue(callerOutput.contains("mpAccess.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY)"))
        val held = rows[5].refusals.single().file
        assertEquals(before.getValue(held), held.readText())
    }

    @Test fun standaloneOwnerPreviewStillWithholdsFilesBesideARefusal() {
        val rows = handoff()
        val (report, files) = Forge1192RegistryOwners.preview(root)
        assertEquals(rows[5], report.copy(registeredRuleIds = Forge1192RegistryOwners.registeredRuleIds))
        assertTrue(files.isEmpty())
        assertEquals(9, pass.analyze(root, rows).changes.size)
    }

    @Test fun anEarlierBuildErrorMustBeReproducedByTheNamedPlanner() {
        val rows = handoff()
        for (index in 1..2) {
            refusesHandoff(rows.toMutableList().also {
                it[index] = it[index].copy(errors = listOf("different build diagnostic"))
            })
            refusesHandoff(rows + rows[index])
        }
        root.resolve("gradle.properties").writeText("minecraft_version=1.20.1\n")
        refusesHandoff(rows)
    }

    @Test fun doNotHideOrRetargetTheHeldRegistryUnit() {
        val rows = handoff()
        val old = rows[5]
        val issue = old.refusals.single()
        val rewrites = listOf(emptyList(), listOf(issue.copy(file = use)), listOf(issue.copy(line = issue.line + 1)))
        for (other in rewrites) refusesHandoff(rows.toMutableList().also {
            it[5] = old.copy(refusals = other)
        })
    }

    @Test fun everyProjectedEditRequiresTheExactVisiblePlan() {
        val rows = handoff()
        for (index in 3..6) {
            val old = rows[index]
            val edit = old.changes.single()
            for (other in listOf(
                old.copy(changes = emptyList()),
                old.copy(changes = listOf(edit.copy(after = "unverified"))),
                old.copy(changes = listOf(edit.copy(line = edit.line + 1))),
                old.copy(hiddenRuleChanges = mapOf(edit.ruleId to 1))
            )) refusesHandoff(rows.toMutableList().also { it[index] = other })
        }
    }

    @Test fun doNotReorderOrDuplicateTheScalarOrLevelPlan() {
        val rows = handoff()
        for (index in listOf(4, 6)) {
            refusesHandoff(rows.toMutableList().also { it.add(index, rows[index]) })
            refusesHandoff(rows.toMutableList().also { it[5] = rows[index]; it[index] = rows[5] })
        }
    }

    @Test fun unprovedStructureBodyStillGetsTheRealCodecRefusal() {
        val rows = handoff(nonempty = true)
        val dry = pass.analyze(root, rows)
        assertTrue(dry.changes.isEmpty())
        assertTrue(dry.refusals.single().reason.startsWith("Unverified fixed-biome codec"))
        val wet = Pipeline(ordered + pass, dryRun = false).run(root).passResults.last()
        assertEquals(dry.refusals, wet.refusals)
        assertTrue(file.readText().contains("state.toString()"))
    }

    @Test fun staleWorldViewCannotUseAnOldLevelOrRegistryVerdict() {
        val rows = handoff()
        val body = use.readText()
        use.writeText(body.replace("world.worldGenOptions().seed()", "91L"))
        refusesHandoff(rows)
        use.writeText(body.replace("level.getDragonFight()", "null"))
        refusesHandoff(rows)
        use.writeText(body)
        rows[5].refusals.single().file.writeText("package reference; public class Types {}")
        refusesHandoff(rows)
    }
}
