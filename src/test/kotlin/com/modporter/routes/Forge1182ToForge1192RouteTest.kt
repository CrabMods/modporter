package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Forge1182ToForge1192RouteTest {
    @TempDir
    lateinit var workspace: Path

    private val sourceMetadata = """{ "pack" : {"pack_format" : 8, "description":"8 example"} }""" + "\n"
    private val plan get() = MigrationRoutes.planner.plan(
        PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
    )

    @Test
    fun independentNamespacesArePreviewedAndAppliedWithoutEditingTranslations() {
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val context = MigrationEngine.context(plan, allowExperimental = true)
        assertEquals(8, context.source.resourcePackFormat)
        assertEquals(9, context.target.resourcePackFormat)
        assertEquals(9, context.source.dataPackFormat)
        assertEquals(10, context.target.dataPackFormat)
        assertFailsWith<IllegalArgumentException> {
            RulePacks.create("forge1201-neoforge1211", context, PipelineOptions())
        }

        for (namespace in listOf("unrelated_fixture", "arbitrary.namespace")) {
            val fixture = workspace.resolve(namespace)
            val metadata = resource(fixture, "pack.mcmeta", sourceMetadata)
            val language = resource(fixture, "assets/$namespace/lang/en_us.json", """{"sample":"Translation"}""")
            val expectedLanguage = Files.readString(language)
            val opts = PipelineOptions(offline = true)
            val preview = MigrationEngine.run(fixture, context, opts, dryRun = true)
            assertEquals(1, preview.totalChanges)
            assertEquals(sourceMetadata, Files.readString(metadata))
            val applied = MigrationEngine.run(fixture, context, opts)
            assertEquals(1, applied.totalChanges)
            assertEquals(sourceMetadata.replaceFirst(" : 8,", " : 9,"), Files.readString(metadata))
            assertEquals(expectedLanguage, Files.readString(language))
            assertEquals(0, MigrationEngine.run(fixture, context, opts).totalChanges)
        }
    }

    @Test
    fun rejectsMixedPayloadAndAmbiguousMetadata() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        for ((i, name) in listOf("data/untied/recipes/sample.json", "assets/untied/models/example.json",
            "assets/untied/lang/de_de.json").withIndex()) {
            val root = workspace.resolve("negative-$i")
            val metadata = resource(root, "pack.mcmeta", sourceMetadata)
            resource(root, "assets/untied/lang/en_us.json", """{"sample":"Translation"}""")
            resource(root, name, """{"field":42}""")
            val applied = MigrationEngine.run(root, context, PipelineOptions(offline = true))
            assertEquals(0, applied.totalChanges)
            assertEquals(1, applied.totalSkipped)
            assertEquals(sourceMetadata, Files.readString(metadata))
        }
        val root = workspace.resolve("duplicate")
        resource(root, "assets/untied/lang/en_us.json", """{"sample":"Translation"}""")
        val invalid = sourceMetadata.replaceFirst(
            """"pack_format" : 8""", """"pack_format" : 7, "pack_format" : 8"""
        )
        val metadata = resource(root, "pack.mcmeta", invalid)
        val result = MigrationEngine.run(root, context, PipelineOptions(offline = true))
        assertEquals(0, result.totalChanges)
        assertEquals(1, result.totalSkipped)
        assertEquals(invalid, Files.readString(metadata))
    }

    @Test
    fun migratesBothChatFactoriesWithoutChangingArgumentsCommentsOrFormatting() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val original = """
            package distinct.owners;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.network.chat.TranslatableComponent;
            class Demo {
                Object make() {
                    // new TextComponent("leave this comment")
                    return new TranslatableComponent("key", new TextComponent("hello")).withStyle(x -> x);
                }
            }
        """.trimIndent().replace("    ", "\t").replace("\n", "\r\n") + "\r\n"
        val src = java(workspace, "positive", original)
        val planner = MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true), dryRun = true)
        assertEquals(2, planner.totalChanges)
        assertEquals(original, Files.readString(src))
        val applied = MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true))
        assertEquals(2, applied.totalChanges)
        val expected = original
            .replace("import net.minecraft.network.chat.TextComponent;", "import net.minecraft.network.chat.Component;")
            .replace("import net.minecraft.network.chat.TranslatableComponent;", "")
            .replace("""new TextComponent("hello")""", """Component.literal("hello")""")
            .replace("""new TranslatableComponent("key",""", """Component.translatable("key",""")
        assertEquals(expected, Files.readString(src))
        assertEquals(0, MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true)).totalChanges)
    }

    @Test
    fun preservesUnsupportedChatShapesAndUnrelatedSameSpelling() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val input = listOf(
            "import something.else.TextComponent; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.*; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { TextComponent field = new TextComponent(\"x\"); }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { var field = new TextComponent(\"x\"); return field; } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new TextComponent(\"x\").getContents(); } }",
            "import net.minecraft.network.chat.TextComponent; import other.Component; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { Object Component = null; return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new /* important */ TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new TextComponent(\"x\") {}; } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { java.util.function.Function<String,Object> f = TextComponent::new; }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object f = new TextComponent(\"x\"); static class TextComponent {} }",
        )
        for ((i, original) in input.withIndex()) {
            val name = "chat-negative-$i"
            val src = java(workspace, name, original)
            val result = MigrationEngine.run(workspace.resolve(name), context, PipelineOptions(offline = true))
            assertEquals(0, result.totalChanges, name)
            assertEquals(original, Files.readString(src), name)
        }
    }

    @Test
    fun animationRandomOnlyChangesProvenNativeOverrides() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val original = """
            import java.util.Random;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.Level;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.FlowerBlock;
            class Demo extends FlowerBlock {
                public void animateTick(BlockState state, Level level, BlockPos pos, Random rng) {
                    // Keep Random object and formatting in unrelated code.
                    if (rng.nextInt(3) == 0) rng.nextDouble();
                }
                private Object unrelated() { return new Random(76L); }
            }
        """.trimIndent().replace("    ", "\t").replace("\n", "\r\n")
        val options = PipelineOptions(offline = true)
        val path = java(workspace, "animation", original)
        val root = workspace.resolve("animation")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(path))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("Random rng", "net.minecraft.util.RandomSource rng"), Files.readString(path))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraft.world.level.block.FlowerBlock", "other.FlowerBlock"),
            original.replace("public void animateTick", "public static void animateTick"),
            original.replace("rng.nextDouble()", "acceptConcreteRandom(rng)"),
            original.replace("rng.nextDouble()", "rng.nextBytes(new byte[4])"),
            original.replace("rng.nextDouble()", "rng.nextGaussian()"),
            original.replace("import java.util.Random;", "import java.util.*;"),
        ).withIndex()) {
            val key = "animation-negative-$i"
            val file = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(file))
        }
    }

    @Test
    fun nativeRandomProducerDoesNotAdaptCustomReceiverOrEscapes() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val original = """
            import java.util.Random;
            import net.minecraft.world.level.storage.loot.LootContext;
            class Demo {
                double generate(LootContext context) {
                    Random rng = context.getRandom();
                    return rng.nextDouble();
                }
            }
        """.trimIndent()
        val root = workspace.resolve("native-producer")
        val options = PipelineOptions(offline = true)
        val path = java(workspace, "native-producer", original)
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("Random rng", "net.minecraft.util.RandomSource rng"), Files.readString(path))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraft.world.level.storage.loot.LootContext", "custom.LootContext"),
            original.replace("context.getRandom()", "context.getRandom(42)"),
            original.replace("rng.nextDouble()", "acceptConcreteRandom(rng)"),
            original.replace("rng.nextDouble()", "rng.nextGaussian()"),
            original.replace("Random rng = context.getRandom();", "Random rng = context.getRandom(), independent = new Random();"),
            original.replace("return rng.nextDouble();", "rng = new Random(3L); return rng.nextDouble();"),
        ).withIndex()) {
            val key = "producer-negative-$i"
            val file = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(file))
        }
    }

    @Test
    fun missingMappingsKeepsTypedRegistryAndRejectsOutsideLoopEffects() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val unverified = """
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.ForgeRegistries;
            class Demo {
                @SubscribeEvent
                public static void remap(RegistryEvent.MissingMappings<Item> event) {
                    for (RegistryEvent.MissingMappings.Mapping<Item> mapping : event.getAllMappings()) {
                        if (mapping.key.getPath().startsWith("old")) mapping.ignore();
                    }
                }
            }
        """.trimIndent()
        val options = PipelineOptions(offline = true)

        expectUnverifiedDelivery("mapping-unverified", unverified, context, options,
            "src/main/java/demo/Demo.java: unverified canceled-event delivery for RegistryEvent.MissingMappings; subscribers unchanged",
        )

        // Only this distinct positive fixture starts with an unconditional subscription.
        val original = unverified.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)")
        val file = java(workspace, "mapping", original)
        val root = workspace.resolve("mapping")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace("RegistryEvent.MissingMappings<Item>", "net.minecraftforge.registries.MissingMappingsEvent")
            .replace("RegistryEvent.MissingMappings.Mapping", "net.minecraftforge.registries.MissingMappingsEvent.Mapping")
            .replace("event.getAllMappings()", "event.getAllMappings(ForgeRegistries.Keys.ITEMS)")
            .replace("mapping.key", "mapping.getKey()"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraft.world.item.Item", "alternate.Item"),
            original.replace("for (RegistryEvent", "recordExtraEffect(); for (RegistryEvent"),
            original.replace("event.getAllMappings()", "event.getMappings()"),
            original.replace("mapping.ignore();", "handle(mapping);"),
            original.replace("class Demo {", "class Demo { RegistryEvent.Register<Item> other;"),
            original.replace("@SubscribeEvent(receiveCanceled = true)", "@Other"),
        ).withIndex()) {
            val key = "mapping-negative-$i"
            val path = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(path))
        }
    }

    @Test
    fun forgeRegistryHandlesKeepKeyIdentityAndLeaveUnrelatedClassesAlone() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val original = """
            import net.minecraftforge.registries.ForgeRegistries;
            class Demo {
                Object entities = ForgeRegistries.ENTITIES;
                Object blocks = ForgeRegistries.BLOCK_ENTITIES;
                Object typedKey = ForgeRegistries.Keys.ENTITY_TYPES;
                String quote = "ForgeRegistries.ENTITIES";
            }
        """.trimIndent()
        val options = PipelineOptions(offline = true)
        val file = java(workspace, "registry-handles", original)
        val root = workspace.resolve("registry-handles")
        assertEquals(2, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(2, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("ForgeRegistries.ENTITIES;", "ForgeRegistries.ENTITY_TYPES;")
            .replace("ForgeRegistries.BLOCK_ENTITIES;", "ForgeRegistries.BLOCK_ENTITY_TYPES;"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraftforge.registries.ForgeRegistries", "custom.ForgeRegistries"),
            original.replace("class Demo {", "class Demo { Custom ForgeRegistries;"),
        ).withIndex()) {
            val key = "registry-handles-negative-$i"
            val other = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(other))
        }
    }

    @Test
    fun nativeEventAccessorsAreBoundToTheTypedReceiver() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.event.entity.player.PlayerInteractEvent;
            class Demo {
                void join(EntityJoinWorldEvent event) { use(event.getWorld()); use(custom.getWorld()); }
                void place(BlockEvent.EntityPlaceEvent event) { use(event.getWorld()); }
                void interact(PlayerInteractEvent.RightClickBlock event) { use(event.getWorld()); use(event.getPlayer()); }
            }
        """.trimIndent().replace("\n", "\r\n")
        val file = java(workspace, "typed-event", original)
        val root = workspace.resolve("typed-event")
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(4, preview.totalChanges)
        assertEquals(1, preview.totalSkipped)
        assertEquals(original, Files.readString(file))
        val result = MigrationEngine.run(root, context, options)
        assertEquals(4, result.totalChanges)
        assertEquals(1, result.totalSkipped)
        assertEquals(original.replace("EntityJoinWorldEvent", "EntityJoinLevelEvent")
            .replace("net.minecraftforge.event.world.BlockEvent", "net.minecraftforge.event.level.BlockEvent")
            .replaceFirst("event.getWorld()", "event.getLevel()")
            .replaceFirst("event.getWorld()", "event.getLevel()"),
            Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        val isolated = original.lines().filter { "join(" in it || "EntityJoinWorldEvent;" in it || "class Demo" in it || it == "}" }.joinToString("\n")
        for ((i, negative) in listOf(
            isolated.replace("net.minecraftforge.event.entity.EntityJoinWorldEvent", "fake.EntityJoinWorldEvent"),
            isolated.replace("class Demo {", "class Demo { EntityJoinWorldEvent field;"),
            isolated.replace("event.getWorld()", "event::getWorld"),
            isolated.replace("class Demo {", "class Demo { static class EntityJoinLevelEvent {}"),
        ).withIndex()) {
            val key = "event-negative-$i"
            val path = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(path), key)
        }
    }

    @Test
    fun unverifiedLivingDamageDispatchIsHeldWithoutAffectingAnUnrelatedAccessor() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import net.minecraftforge.event.entity.living.LivingDamageEvent;
            import net.minecraft.world.entity.LivingEntity;
            class Demo {
                LivingEntity read(LivingDamageEvent event) { return event.getEntityLiving(); }
                Object custom(Custom event) { return event.getEntityLiving(); }
            }
        """.trimIndent()
        val path = java(workspace, "living-damage", original)
        val root = workspace.resolve("living-damage")
        val dry = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, dry.totalChanges)
        assertEquals(1, dry.totalSkipped)
        assertEquals(original, Files.readString(path))
        val apply = MigrationEngine.run(root, context, options)
        assertEquals(0, apply.totalChanges)
        assertEquals(dry.totalSkipped, apply.totalSkipped)
        assertEquals(original, Files.readString(path))

        val mixed = "import net.minecraftforge.event.entity.living.LivingDeathEvent;\n" + original +
            "\nclass Others { Object stable(LivingDeathEvent event) { return event.getEntityLiving(); } }"
        val other = java(workspace, "living-damage-mixed", mixed)
        val mixedResult = MigrationEngine.run(workspace.resolve("living-damage-mixed"), context, options)
        assertEquals(1, mixedResult.totalChanges)
        assertEquals(1, mixedResult.totalSkipped)
        assertEquals(mixed.replace("stable(LivingDeathEvent event) { return event.getEntityLiving();",
            "stable(LivingDeathEvent event) { return event.getEntity();"), Files.readString(other))
        for ((i, negative) in listOf(
            original.replace("net.minecraftforge.event.entity.living.LivingDamageEvent", "custom.LivingDamageEvent"),
            original.replace("event.getEntityLiving()", "event.getEntityLiving(0)"),
            original.replace("event.getEntityLiving()", "event::getEntityLiving"),
        ).withIndex()) {
            val key = "living-damage-negative-$i"
            val file = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges)
            assertEquals(negative, Files.readString(file))
        }
    }

    @Test
    fun singletonNativePredicateRetainsArgumentEvaluationOrderAndAvoidsAmbiguousNames() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
            import net.minecraft.world.level.levelgen.placement.*;
            class Test {
                BlockPredicate example() { return BlockPredicate.matchesBlock(readBlock(), /* second */ offset()); }
                Object custom(Other api) { return api.matchesBlock(readBlock(), offset()); }
            }
        """.trimIndent()
        val path = java(workspace, "native-predicate", original)
        val root = workspace.resolve("native-predicate")
        val generated = root.resolve("src/main/java/com/modporter/compat/forge1192/LegacyBlockPredicates.java")
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(root, context, options, dryRun = dry)
            assertEquals(0, result.totalChanges)
            val refusal = result.passResults.flatMap { it.refusals }
                .single { it.ruleId == "forge-native-singleton-block-predicate" }
            assertEquals(true, "requires one verified shared Forge runtime" in refusal.reason)
            assertEquals(original, Files.readString(path))
            assertEquals(false, Files.exists(generated))
        }
        for ((i, input) in listOf(
            original.replace("net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate", "example.BlockPredicate"),
            original.replace("class Test {", "class Test extends Unknown {"),
            original.replace("class Test {", "class Test { Other BlockPredicate;"),
            original.replace("class Test {", "class Test { Other com;"),
            original.replace("levelgen.placement.*", "levelgen.unknown.*"),
            original.replace("readBlock(), /* second */ offset()", "readBlock()"),
        ).withIndex()) {
            val key = "native-predicate-negative-$i"
            val other = java(workspace, key, input)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(input, Files.readString(other))
        }
        val collision = java(workspace, "native-predicate-existing-helper", original)
        val owned = collision.parent.parent.resolve("com/modporter/compat/forge1192/LegacyBlockPredicates.java")
        Files.createDirectories(owned.parent)
        Files.writeString(owned, "// do not overwrite")
        assertEquals(0, MigrationEngine.run(workspace.resolve("native-predicate-existing-helper"), context, options).totalChanges)
        assertEquals(original, Files.readString(collision))
        assertEquals("// do not overwrite", Files.readString(owned))
    }

    @Test
    fun nativeSpawnRegistrationKeepsCallbackAbiOnlyWhenEntropyIsUntouched() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            package fixtures.registration;
            import fixtures.entities.*;
            import java.util.*;
            import net.minecraft.world.entity.SpawnPlacements;
            class Caller {
                void setup() {
                    SpawnPlacements.register(type, location, heightmap, Subject::allowed);
                    SpawnPlacements.register(type, location, heightmap, Subject::usesEntropy);
                    custom.register(type, location, heightmap, Subject::allowed);
                }
            }
        """.trimIndent()
        val callbacks = """
            package fixtures.entities;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.ai.goal.*;
            import net.minecraft.world.level.LevelAccessor;
            import java.util.Random;
            public class Subject {
                public static boolean allowed(EntityType<?> t, LevelAccessor l, MobSpawnType s, BlockPos pos, Random r) {
                    return testState(l, pos);
                }
                public static boolean usesEntropy(EntityType<?> t, LevelAccessor l, MobSpawnType s, BlockPos pos, Random r) {
                    return r.nextBoolean();
                }
            }
        """.trimIndent()
        val file = java(workspace, "native-spawn-callback", original)
        val project = workspace.resolve("native-spawn-callback")
        val methods = project.resolve("src/main/java/fixtures/entities/Subject.java")
        Files.createDirectories(methods.parent)
        Files.writeString(methods, callbacks)
        val target = "(modporterSpawnArg0, modporterSpawnArg1, modporterSpawnArg2, modporterSpawnArg3, modporterSpawnArg4) -> " +
            "Subject.allowed(modporterSpawnArg0, modporterSpawnArg1, modporterSpawnArg2, modporterSpawnArg3, (java.util.Random) null)"
        assertEquals(1, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replaceFirst("Subject::allowed", target), Files.readString(file))
        assertEquals(callbacks, Files.readString(methods))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            callbacks.replace("testState(l, pos)", "testState(l, pos, r)"),
            callbacks.replace("testState(l, pos)", "adapt(() -> r.nextBoolean())"),
            callbacks.replace("java.util.Random;", "custom.Random;"),
            callbacks.replace("boolean allowed(", "boolean unrelated("),
        )) {
            Files.writeString(methods, input)
            Files.writeString(file, original)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(original, Files.readString(file))
        }
    }

    @Test
    fun nativeInheritedMobSpawnDelegationChangesOnlyProvenUnusedArgumentAndRegistration() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val registration = """
            package fixtures.registration;
            import fixtures.entities.Subject;
            import net.minecraft.world.entity.SpawnPlacements;
            class Caller {
                void setup() {
                    SpawnPlacements.register(type, location, heightmap, Subject::permit);
                }
            }
        """.trimIndent()
        val callback = """
            package fixtures.entities;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.ai.goal.*;
            import net.minecraft.world.level.ServerLevelAccessor;
            import java.util.Random;
            public class Subject extends PathfinderMob {
                public static boolean permit(EntityType<?> t, ServerLevelAccessor l, MobSpawnType s, BlockPos pos, Random r) {
                    return checkMobSpawnRules(t, l, s, pos, r);
                }
            }
        """.trimIndent()
        val file = java(workspace, "mob-native-spawn-callback", registration)
        val project = workspace.resolve("mob-native-spawn-callback")
        val method = project.resolve("src/main/java/fixtures/entities/Subject.java")
        Files.createDirectories(method.parent)
        Files.writeString(method, callback)
        assertEquals(2, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(registration, Files.readString(file))
        assertEquals(callback, Files.readString(method))
        assertEquals(2, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(true, "-> Subject.permit(" in Files.readString(file))
        assertEquals(callback.replace("pos, r);", "pos, (net.minecraft.util.RandomSource) null);"), Files.readString(method))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            callback.replace("extends PathfinderMob", "extends UnknownPathfinder"),
            callback.replace("public class Subject extends PathfinderMob {",
                "public class Subject extends PathfinderMob { static class net {}"),
            callback.replace("return checkMobSpawnRules", "r.nextBoolean(); return checkMobSpawnRules"),
            callback.replace("l, s, pos, r);", "l, s, pos.below(), r);"),
            callback.replace("return checkMobSpawnRules", "return custom.checkMobSpawnRules"),
            callback.replace("public class Subject extends PathfinderMob {",
                "public class Subject extends PathfinderMob { static boolean checkMobSpawnRules(Object... args) { return false; }"),
        )) {
            Files.writeString(method, input)
            Files.writeString(file, registration)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(registration, Files.readString(file))
            assertEquals(input, Files.readString(method))
        }
    }

    @Test
    fun canonicalSingleChatWildcardPreservesTheRestOfTheNamespaceAndRefusesShadows() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            package demo;
            import net.minecraft.network.chat.*;
            import net.minecraft.world.item.Item;
            class Tooltip extends Item {
                Component plain() { return new TextComponent("test"); }
                Component localized() { return new TranslatableComponent("shared.key").setStyle(Style.EMPTY); }
            }
        """.trimIndent()
        val file = java(workspace, "wildcard-chat", original)
        val project = workspace.resolve("wildcard-chat")
        assertEquals(2, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(2, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replace("new TextComponent(", "Component.literal(")
            .replace("new TranslatableComponent(", "Component.translatable("), Files.readString(file))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            original.replace("extends Item", "extends Unknown"),
            original.replace("import net.minecraft.world.item.Item;", "import other.Item;"),
            original.replace("import net.minecraft.world.item.Item;", "import net.minecraft.world.item.Item; import other.*;"),
            original.replace("class Tooltip extends Item {", "class Tooltip extends Item { class Component {}"),
            original.replace("class Tooltip extends Item {", "class Tooltip<Item> extends Item {"),
        )) {
            Files.writeString(file, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(file))
        }
        Files.writeString(file, original)
        val shadow = file.parent.resolve("Component.java")
        Files.writeString(shadow, "package demo; class Component {}")
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun externalChatParentRequiresExactJarAndNoInheritedMemberShadow() {
        val property = "modporter.forge1182.sourceClasspathManifest"
        val backup = System.getProperty(property)
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val project = workspace.resolve("dependency-chat")
        val original = """
            package demo;
            import dependencies.Outer;
            import net.minecraft.network.chat.*;
            class Tooltip extends Outer.Middle {
                Component plain() { return new TextComponent("example"); }
            }
        """.trimIndent()
        val converted = original.replace("new TextComponent(", "Component.literal(")
        val file = java(workspace, "dependency-chat", original)
        val manifest = workspace.resolve("source-classpath.tsv")
        fun library(name: String, parentMembers: String): Path {
            val source = Files.createDirectories(workspace.resolve(name).resolve("src")).resolve("Outer.java")
            val compiled = Files.createDirectories(workspace.resolve(name).resolve("classes"))
            Files.writeString(source, """
                package dependencies;
                public class Outer {
                    public interface MemberSource { $parentMembers }
                    public static class Middle implements MemberSource { }
                }
            """.trimIndent())
            assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(
                null, null, null, "-proc:none", "-d", compiled.toString(), source.toString(),
            ))
            val jar = workspace.resolve(name).resolve("fixture.jar")
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
                Files.walk(compiled).use { files -> files.filter(Files::isRegularFile).sorted().forEach {
                    out.putNextEntry(java.util.jar.JarEntry(compiled.relativize(it).toString().replace('\\', '/')))
                    Files.copy(it, out)
                    out.closeEntry()
                } }
            }
            return jar
        }
        fun row(path: Path): String = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)),
        ) + "\t" + path
        try {
            System.clearProperty(property)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            System.setProperty(property, manifest.toString())
            val clean = library("clean", "")
            Files.writeString(manifest, row(clean))
            assertEquals(1, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
            assertEquals(original, Files.readString(file))
            assertEquals(1, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(converted, Files.readString(file))
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            val shadow = library("shadow", "class TextComponent {}")
            val duplicate = library("duplicate", "")
            for (input in listOf(row(shadow), "0".repeat(64) + "\t" + clean, row(clean) + "\n" + row(duplicate))) {
                Files.writeString(file, original)
                Files.writeString(manifest, input)
                assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
                assertEquals(original, Files.readString(file))
            }
        } finally {
            if (backup == null) System.clearProperty(property) else System.setProperty(property, backup)
        }
    }

    @Test
    fun nativeCropLiteralDecisionChangesOnlyTheUnusedRngParameter() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val opts = PipelineOptions(offline = true)
        val source = """
            package demo;
            import net.minecraft.world.level.block.CropBlock;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.core.BlockPos;
            import java.util.Random;
            public class Crop extends CropBlock {
               @Override public boolean isBonemealSuccess(Level level, Random entropy, BlockPos pos, BlockState state) {
                   return false; // The authored crop never consumes entropy at this decision.
               }
            }
        """.trimIndent()
        val file = java(workspace, "constant-crop", source)
        val project = workspace.resolve("constant-crop")
        for (result in listOf(source, source.replace("return false", "return true"))) {
            Files.writeString(file, result)
            assertEquals(1, MigrationEngine.run(project, context, opts, dryRun = true).totalChanges)
            assertEquals(result, Files.readString(file))
            assertEquals(1, MigrationEngine.run(project, context, opts).totalChanges)
            assertEquals(result.replace("Random entropy", "net.minecraft.util.RandomSource entropy"), Files.readString(file))
            assertEquals(0, MigrationEngine.run(project, context, opts).totalChanges)
        }
        for (input in listOf(
            source.replace("return false", "return entropy.nextBoolean()"),
            source.replace("extends CropBlock", "extends OtherCropBlock"),
            source.replace("import net.minecraft.world.level.block.CropBlock", "import dependency.CropBlock"),
            source.replace("return false", "audit(); return false"),
            source.replace("class Crop extends", "class Crop<Random> extends"),
            source.replace("import java.util.Random", "import library.Random"),
        )) {
            Files.writeString(file, input)
            assertEquals(0, MigrationEngine.run(project, context, opts).totalChanges)
            assertEquals(input, Files.readString(file))
        }
    }

    @Test
    fun nativeCropTickKeepsOneDirectPositiveBoundedDrawAndRefusesOtherRngUses() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val opts = PipelineOptions(offline = true)
        val source = """
            package demo;
            import net.minecraft.world.level.block.CropBlock;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.core.BlockPos;
            import java.util.Random;
            public class Crop extends CropBlock {
               @Override public void randomTick(BlockState state, ServerLevel level, BlockPos pos, Random entropy) {
                   if (!level.isClientSide && entropy.nextInt(5) == 0) apply(state);
               }
            }
        """.trimIndent()
        val file = java(workspace, "crop-tick", source)
        val project = workspace.resolve("crop-tick")
        assertEquals(1, MigrationEngine.run(project, context, opts, dryRun = true).totalChanges)
        assertEquals(source, Files.readString(file))
        assertEquals(1, MigrationEngine.run(project, context, opts).totalChanges)
        assertEquals(source.replace("Random entropy", "net.minecraft.util.RandomSource entropy"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(project, context, opts).totalChanges)
        for (input in listOf(
            source.replace("nextInt(5)", "nextInt()"),
            source.replace("nextInt(5)", "nextInt(0)"),
            source.replace("nextInt(5)", "nextInt(amount())"),
            source.replace("nextInt(5)", "nextInt(5) + entropy.nextInt(5)"),
            source.replace("nextInt(5)", "nextGaussian()"),
            source.replace("entropy.nextInt(5) == 0", "predicate(entropy)"),
            source.replace("entropy.nextInt(5) == 0", "predicate(() -> entropy.nextInt(5))"),
            source.replace("extends CropBlock", "extends UnprovenBlock"),
            source.replace("randomTick(", "otherTick("),
            source.replace("import net.minecraft.world.level.block.CropBlock", "import other.CropBlock"),
        )) {
            Files.writeString(file, input)
            assertEquals(0, MigrationEngine.run(project, context, opts).totalChanges)
            assertEquals(input, Files.readString(file))
        }
    }

    @Test
    fun entityGoalRandomKeepsTheSameReceiverAndAdmittedDrawsOnly() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            package demo;
            import java.util.Random;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.ai.goal.*;
            public class Subject extends PathfinderMob {
                class Nested extends Goal {
                    void place() {
                        Random entropy = getRandom();
                        use(entropy.nextInt(3), entropy.nextInt(5));
                    }
                }
                static class Child extends Goal {
                    private final Subject owner;
                    Child(Subject owner) { this.owner = owner; }
                    void tick() {
                        Random entropy = this.owner.getRandom();
                        use(entropy.nextDouble(), entropy.nextDouble(), entropy.nextDouble());
                    }
                }
            }
        """.trimIndent()
        val file = java(workspace, "entity-goal-random", original)
        val project = workspace.resolve("entity-goal-random")
        assertEquals(2, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(2, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replace("Random entropy =", "net.minecraft.util.RandomSource entropy ="), Files.readString(file))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            original.replace("extends PathfinderMob", "extends Unknown"),
            original.replace("extends Goal", "extends Unknown"),
            original.replace("extends PathfinderMob {", "extends PathfinderMob { Random getRandom() { return null; }"),
            original.replace("import net.minecraft.world.entity.*;", "import other.PathfinderMob;"),
            original.replace("import net.minecraft.world.entity.*;", "import net.minecraft.world.entity.*; import other.*;"),
            original.replace("use(entropy.nextInt(3), entropy.nextInt(5));", "use(entropy.nextGaussian());")
                .replace("use(entropy.nextDouble(), entropy.nextDouble(), entropy.nextDouble());", "use(entropy);"),
            original.replace("getRandom();", "foreign.getRandom();")
                .replace("this.owner.foreign", "foreign"),
        )) {
            Files.writeString(file, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(file))
        }
        Files.writeString(file, original)
        Files.writeString(file.parent.resolve("Goal.java"), "package demo; class Goal {}")
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original, Files.readString(file))
    }

    @Test
    fun exactNativeLootFormulaRedirectKeepsSelectorAndHandlerAtomic() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            package sample;
            import java.util.Random;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import net.minecraft.world.level.storage.loot.functions.ApplyBonusCount;
            @Mixin(ApplyBonusCount.class)
            class Integration {
                @Redirect(method = "run", at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/storage/loot/functions/ApplyBonusCount${'$'}Formula;calculateNewCount(Ljava/util/Random;II)I"))
                protected int consume(ApplyBonusCount.Formula formula, Random entropy, int count, int level) {
                    return formula.calculateNewCount(entropy, count, level + 1);
                }
            }
        """.trimIndent()
        val path = java(workspace, "loot-formula-redirect", original)
        val project = workspace.resolve("loot-formula-redirect")
        assertEquals(2, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(path))
        assertEquals(2, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replace("Random entropy", "net.minecraft.util.RandomSource entropy")
            .replace("Ljava/util/Random;II", "Lnet/minecraft/util/RandomSource;II"), Files.readString(path))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            original.replace("import org.spongepowered.asm.mixin.injection.At;", "import custom.At;"),
            original.replace("@Mixin(ApplyBonusCount.class)", "@Mixin(Custom.class)"),
            original.replace("method = \"run\"", "method = \"elsewhere\""),
            original.replace("value = \"INVOKE\"", "value = \"INVOKE_ASSIGN\""),
            original.replace("target = \"Lnet", "ordinal = 0, target = \"Lnet"),
            original.replace("entropy, count, level + 1", "new Random(), count, level + 1"),
            original.replace("return formula.calculateNewCount", "use(entropy); return formula.calculateNewCount"),
            original.replace("return formula.calculateNewCount",
                "use(formula.calculateNewCount(new Random(), count, level)); return formula.calculateNewCount"),
        )) {
            Files.writeString(path, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test
    fun provenNativeTemplatePredicatesPreserveForwardingAndRejectUnknownRandomUse() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.Random;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
            class Example extends TagMatchTest {
                @Override public boolean test(BlockState state, Random random) {
                    return super.test(state, random);
                }
            }
        """.trimIndent()
        val path = java(workspace, "native-template-test", original)
        val project = workspace.resolve("native-template-test")
        assertEquals(1, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(path))
        assertEquals(1, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replace("Random random", "net.minecraft.util.RandomSource random"), Files.readString(path))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        for (input in listOf(
            original.replace("net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest", "user.TagMatchTest"),
            original.replace("TagMatchTest", "RandomBlockMatchTest"),
            original.replace("super.test(state, random)", "custom.test(state, random)"),
            original.replace("return super.test", "use(random); return super.test"),
            original.replace("super.test(state, random)", "random.nextBoolean()"),
            original.replace("super.test(state, random)", "super.test(state, new Random())"),
        )) {
            Files.writeString(path, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test
    fun privateEntityHelperAcceptsOnlySoleNativeFieldCallersAndKeepsArithmetic() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.Random;
            import net.minecraft.world.entity.animal.Animal;
            class Example extends Animal {
                float pitch() { return scale(this.random); }
                private static float scale(Random random) {
                    return (random.nextFloat() - random.nextFloat()) * 0.2F + 1.0F;
                }
            }
        """.trimIndent()
        val path = java(workspace, "native-entity-private-entropy", original)
        val project = workspace.resolve("native-entity-private-entropy")
        assertEquals(1, MigrationEngine.run(project, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(path))
        assertEquals(1, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original.replace("Random random", "net.minecraft.util.RandomSource random"), Files.readString(path))
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        val flying = original.replace("import net.minecraft.world.entity.animal.Animal;",
            "import net.minecraft.world.entity.*; import net.minecraft.world.entity.animal.FlyingAnimal;")
            .replace("extends Animal", "extends TamableAnimal implements FlyingAnimal")
        Files.writeString(path, flying)
        assertEquals(1, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(flying.replace("Random random", "net.minecraft.util.RandomSource random"), Files.readString(path))
        for (input in listOf(
            flying.replace("net.minecraft.world.entity.animal.FlyingAnimal", "custom.FlyingAnimal"),
            original.replace("net.minecraft.world.entity.animal.Animal", "custom.Animal"),
            original.replace("private static float", "public static float"),
            original.replace("class Example extends Animal {", "class Example extends Animal { Random random;"),
            original.replace("float pitch()", "float other() { return scale(new Random()); } float pitch()"),
            original.replace("float pitch()", "void inspect() { consume(Example::scale); } float pitch()"),
            original.replace("float pitch()", "void inspect() { consume(\"scale\"); } float pitch()"),
            original.replace("random.nextFloat()", "random.nextGaussian()"),
            original.replace("return (random", "consume(random); return (random"),
        )) {
            Files.writeString(path, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test
    fun noPlayerDurabilityUsesOneBorrowedStreamAndPreservesArgumentOrder() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.Random;
            import net.minecraft.world.item.ItemStack;
            class Subject {
                boolean local(Random random) {
                    ItemStack stack = get();
                    return stack.hurt(amount(), /* legacy stream */ random, null);
                }
                boolean parameter(ItemStack stack, Random random) {
                    return stack.hurt(7, random, null);
                }
                boolean player(ItemStack stack, Random random) {
                    return stack.hurt(7, random, somebody);
                }
            }
        """.trimIndent()
        val path = java(workspace, "native-borrowed-durability", original)
        val project = workspace.resolve("native-borrowed-durability")
        val helper = project.resolve("src/main/java/com/modporter/compat/forge1192/LegacyItemDamage.java")
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, options, dryRun = dry)
            assertEquals(0, result.totalChanges)
            val refusals = result.passResults.flatMap { it.refusals }
                .filter { it.ruleId == "forge-native-durability-caller-rng" }
            assertEquals(2, refusals.size)
            assertEquals(true, refusals.all { "requires one verified shared Forge runtime" in it.reason })
            assertEquals(original, Files.readString(path))
            assertEquals(false, Files.exists(helper))
        }
        for (input in listOf(
            original.replace("net.minecraft.world.item.ItemStack", "other.ItemStack"),
            original.replace("ItemStack stack", "Other stack"),
            original.replace("return stack.hurt(amount(), /* legacy stream */ random, null);",
                "return this.stack.hurt(amount(), random, null);")
                .replace("return stack.hurt(7, random, null);", "return holder.stack.hurt(7, random, null);"),
            original.replace("Random random, null", "Random random, somebody")
                .replace("random, null)", "random, somebody)"),
        )) {
            Files.writeString(path, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(path))
        }
        Files.writeString(path, original)
        Files.createDirectories(helper.parent)
        Files.writeString(helper, "// original occupied file")
        assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
        assertEquals(original, Files.readString(path))
        assertEquals("// original occupied file", Files.readString(helper))
    }

    @Test
    fun exportedOreGraphMustKeepItsPublicAndProtectedJavaDescriptors() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.Random;
            import java.util.function.Function;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.OreFeature;
            import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
            import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
            class Prospect extends OreFeature {
                public boolean place(FeaturePlaceContext<OreConfiguration> context) {
                    Random rng = context.random();
                    return this.doPlace(world, rng, config, rng.nextDouble(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
                }
                protected boolean doPlace(WorldGenLevel world, Random rng, OreConfiguration config,
                        double x0, double x1, double z0, double z1, double y0, double y1,
                        int x, int y, int z, int w, int h) {
                    return canPlaceOre(state, lookup, rng, config, rule, pos);
                }
                public static boolean canPlaceOre(BlockState state, Function<BlockPos, BlockState> lookup,
                        Random rng, OreConfiguration config, OreConfiguration.TargetBlockState rule,
                        BlockPos.MutableBlockPos pos) {
                    return rule.target.test(state, rng) && shouldSkipAirCheck(rng, probability);
                }
                protected static boolean shouldSkipAirCheck(Random rng, float chance) {
                    return rng.nextFloat() >= chance;
                }
            }
        """.trimIndent()
        val path = java(workspace, "native-ore-placement-entropy", original)
        val project = workspace.resolve("native-ore-placement-entropy")
        val preview = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(0, preview.totalChanges)
        assertEquals(1, preview.totalSkipped)
        assertEquals(original, Files.readString(path))
        val held = MigrationEngine.run(project, context, options)
        assertEquals(0, held.totalChanges)
        assertEquals(1, held.totalSkipped)
        assertEquals(original, Files.readString(path))
        for (input in listOf(
            original.replace("net.minecraft.world.level.levelgen.feature.OreFeature", "foreign.OreFeature"),
            original.replace("context.random()", "other.random()"),
            original.replace("rng.nextDouble()", "rng.nextGaussian()"),
            original.replace("return canPlaceOre", "save(rng); return canPlaceOre"),
            original.replace("rule.target.test", "other.target.test"),
            original.replace("Random rng, float chance", "Random rng, double chance"),
            original.replace("shouldSkipAirCheck(rng, probability)", "different(rng, probability)"),
        )) {
            Files.writeString(path, input)
            assertEquals(0, MigrationEngine.run(project, context, options).totalChanges)
            assertEquals(input, Files.readString(path))
        }
    }

    @Test
    fun nativeLegacyToolContextRequiresSharedRuntimeWithoutEditingSource() {
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val source = """
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.RotatedPillarBlock;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.common.ToolAction;
            class Example extends RotatedPillarBlock {
                @Override
                public BlockState getToolModifiedState(BlockState state, Level level, BlockPos pos, Player player, ItemStack stack, ToolAction action) {
                    if (supports(action)) return chosen(state);
                    return super.getToolModifiedState(state, level, pos, player, stack, action);
                }
            }
        """.trimIndent()
        val path = java(workspace, "native-legacy-tool-hook", source)
        val project = workspace.resolve("native-legacy-tool-hook")
        val helper = project.resolve("src/main/java/com/modporter/compat/forge1192/LegacyToolHooks.java")
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(project, ctx, options, dryRun = dry)
            assertEquals(0, result.totalChanges)
            val refusal = result.passResults.flatMap { it.refusals }.single { it.ruleId == "forge-legacy-tool-action-context" }
            assertEquals(true, "verified shared Forge runtime" in refusal.reason)
            assertEquals(source, Files.readString(path))
            assertEquals(false, Files.exists(helper))
        }
        for (invalid in listOf(
            source.replace("net.minecraft.world.level.block.RotatedPillarBlock", "other.RotatedPillarBlock"),
            source.replace("@Override", "@Override @Other"),
            source.replace("class Example extends RotatedPillarBlock", "class Example extends RotatedPillarBlock implements Custom"),
            source.replace("player, stack, action);", "player, additionalStack(), action);"),
            source.replace("return super.getToolModifiedState", "return alternate.getToolModifiedState"),
            source.replace("return super.getToolModifiedState", "return probe(this::getToolModifiedState) == null ? null : super.getToolModifiedState"),
        )) {
            Files.writeString(path, invalid)
            assertEquals(0, MigrationEngine.run(project, ctx, options).totalChanges)
            assertEquals(invalid, Files.readString(path))
        }
        Files.writeString(path, source)
        Files.createDirectories(helper.parent)
        Files.writeString(helper, "// owned unsafely")
        assertEquals(0, MigrationEngine.run(project, ctx, options).totalChanges)
        assertEquals(source, Files.readString(path))
        assertEquals("// owned unsafely", Files.readString(helper))
    }

    @Test
    fun nativeDataProvidersKeepOriginalSideGuardsAndOrder() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val unverified = """
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            import net.minecraft.data.DataGenerator;
            class Demo {
                void server(GatherDataEvent event) {
                    if (event.includeServer()) event.getGenerator().addProvider(/* keep */ build());
                    DataGenerator alias = event.getGenerator();
                    if (event.includeClient()) alias.addProvider(clientOnly());
                    other.addProvider(custom());
                }
                void direct(DataGenerator generator) {
                    generator.addProvider(another());
                    generator.addProvider(false, doNotGenerate());
                }
            }
        """.trimIndent().replace("    ", "\t").replace("\n", "\r\n")

        expectUnverifiedDelivery("data-providers-unverified", unverified, context, options,
            "src/main/java/demo/Demo.java: unverified canceled-event delivery for GatherDataEvent; event import unchanged",
            "src/main/java/demo/Demo.java:5: open GatherDataEvent generator may override historical addProvider",
            "src/main/java/demo/Demo.java:7: open GatherDataEvent generator may override historical addProvider",
            "src/main/java/demo/Demo.java:11: open DataGenerator parameter may override historical addProvider",
        )

        // A separate source already opts in to canceled events on the MOD bus.
        val original = unverified
            .replace("class Demo {", "import net.minecraftforge.eventbus.api.SubscribeEvent;\r\n" +
                "import net.minecraftforge.fml.common.Mod;\r\n" +
                "@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD)\r\npublic class Demo {")
            .replace("void server(", "@SubscribeEvent(receiveCanceled = true)\r\n\tpublic static void server(")
        val file = java(workspace, "data-providers", original)
        val root = workspace.resolve("data-providers")
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(1, preview.totalChanges)
        assertEquals(3, preview.totalSkipped)
        assertEquals(original, Files.readString(file))
        val open = MigrationEngine.run(root, context, options)
        assertEquals(1, open.totalChanges)
        assertEquals(3, open.totalSkipped)
        assertEquals(original.replace("net.minecraftforge.forge.event.lifecycle.GatherDataEvent",
            "net.minecraftforge.data.event.GatherDataEvent"), Files.readString(file))

        // A stock GatherDataEvent can itself hold a subclassed generator. Keep the original
        // three enabled-call expectations, but only on this independently guarded fixture.
        val closed = original
            .replace("if (event.includeServer()) event.getGenerator().",
                "DataGenerator local = event.getGenerator();\r\n\t\tif (local.getClass() != DataGenerator.class) return;\r\n\t\tif (event.includeServer()) local.")
            .replace("if (event.includeClient()) alias.", "if (alias.getClass() == DataGenerator.class) if (event.includeClient()) alias.")
            .replace("generator.addProvider(another())","if (generator.getClass() == DataGenerator.class) generator.addProvider(another())")
        Files.writeString(file, closed)
        val guarded = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(4, guarded.totalChanges)
        assertEquals(0, guarded.totalSkipped)
        assertEquals(closed, Files.readString(file))
        assertEquals(4, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(closed.replace("net.minecraftforge.forge.event.lifecycle.GatherDataEvent", "net.minecraftforge.data.event.GatherDataEvent")
            .replace("/* keep */ build()", "/* keep */ true, build()")
            .replace("alias.addProvider(clientOnly())", "alias.addProvider(true, clientOnly())")
            .replace("generator.addProvider(another())", "generator.addProvider(true, another())"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        val notNative = original.replace("net.minecraftforge.forge.event.lifecycle.GatherDataEvent", "custom.GatherDataEvent")
            .replace("net.minecraft.data.DataGenerator", "custom.DataGenerator")
        val shadowed = java(workspace, "data-negative", notNative)
        assertEquals(0, MigrationEngine.run(workspace.resolve("data-negative"), context, options).totalChanges)
        assertEquals(notNative, Files.readString(shadowed))
    }

    @Test
    fun nativeArmorExtensionEvaluatesOnceAndPreservesOldNullFallback() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.function.Consumer;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraftforge.client.IItemRenderProperties;
            class Demo extends ArmorItem {
                @Override
                public void initializeClient(Consumer<IItemRenderProperties> consumer) {
                    consumer.accept(new IItemRenderProperties() {
                        @Override
                        public HumanoidModel<?> getArmorModel(LivingEntity entity, ItemStack stack, EquipmentSlot slot, HumanoidModel<?> fallback) {
                            return originalFactory(stack);
                        }
                    });
                }
            }
        """.trimIndent().replace("    ", "\t").replace("\n", "\r\n")
        val file = java(workspace, "native-armor", original)
        val root = workspace.resolve("native-armor")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("net.minecraftforge.client.IItemRenderProperties", "net.minecraftforge.client.extensions.common.IClientItemExtensions")
            .replace("IItemRenderProperties", "IClientItemExtensions").replace("getArmorModel(", "getHumanoidArmorModel(")
            .replace("return originalFactory(stack);", "final HumanoidModel<?> modporterArmorEntryFallback = fallback;\r\n"
                + "\t".repeat(4) + "final HumanoidModel<?> modporterArmorResult = originalFactory(stack);\r\n"
                + "\t".repeat(4) + "return modporterArmorResult == null ? modporterArmorEntryFallback : modporterArmorResult;"),
            Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraft.world.item.ArmorItem", "custom.ArmorItem"),
            original.replace("return originalFactory(stack);", "if (stack == null) return null; return originalFactory(stack);"),
            original.replace("consumer.accept(new", "external.accept(new"),
            original.replace("return originalFactory(stack);", "return super.getArmorModel(entity, stack, slot, fallback);"),
        ).withIndex()) {
            val key = "native-armor-negative-$i"
            val other = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(other), key)
        }
    }

    @Test
    fun registryNotificationMustKeepTheOriginalTypedDispatchFilter() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val unverified = """
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            class Demo {
                @SubscribeEvent
                public static void observe(RegistryEvent.Register<RecipeSerializer<?>> original) {
                    applySideEffect();
                }
            }
        """.trimIndent()

        expectUnverifiedDelivery("registry-notification-unverified", unverified, context, options,
            "src/main/java/demo/Demo.java: unverified canceled-event delivery for RegistryEvent.Register; subscribers unchanged",
        )

        // Only this distinct positive fixture starts with an unconditional subscription.
        val original = unverified.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)")
        val file = java(workspace, "registry-notification", original)
        val root = workspace.resolve("registry-notification")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace("RegistryEvent.Register<RecipeSerializer<?>>", "net.minecraftforge.registries.RegisterEvent")
            .replace("        applySideEffect();", "        if (original != null && original.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.RECIPE_SERIALIZERS) return;\n"
                + "        applySideEffect();"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("applySideEffect();", "record(original.getRegistry());"),
            original.replace("net.minecraft.world.item.crafting.RecipeSerializer", "local.RecipeSerializer"),
            original.replace("public static void", "public static synchronized void"),
            original.replace("class Demo {", "class Demo { RegistryEvent.MissingMappings<RecipeSerializer<?>> extra;"),
        ).withIndex()) {
            val key = "registry-notification-negative-$i"
            val other = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(other), key)
        }
    }

    @Test
    fun nativeLootListKeepsTheSameObjectAndJavaListOverloads() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.List;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraftforge.common.loot.LootModifier;
            class Demo extends LootModifier {
                @Override
                protected List<ItemStack> doApply(List<ItemStack> existing, LootContext context) {
                    callOriginalListOverload(existing);
                    if (condition()) return existing;
                    existing.add(item());
                    return existing;
                }
            }
        """.trimIndent()
        val file = java(workspace, "loot-alias", original)
        val root = workspace.resolve("loot-alias")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        val native = "it.unimi.dsi.fastutil.objects.ObjectArrayList<ItemStack>"
        val expected = original
            .replace("List<ItemStack> doApply(List<ItemStack> existing, LootContext context) {",
                "$native doApply($native modporterNativeLoot, LootContext context) {\n"
                    + "        final List<ItemStack> existing = modporterNativeLoot;")
            .replace("return existing;", "return modporterNativeLoot;")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("return existing;", "return replacement();"),
            original.replace("existing.add(item());", "existing = replacement();"),
            original.replace("existing.add(item());", "inspect(existing.getClass());"),
            original.replace("net.minecraftforge.common.loot.LootModifier", "custom.LootModifier"),
        ).withIndex()) {
            val key = "loot-alias-negative-$i"
            val other = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(other), key)
        }
    }

    @Test
    fun unresolvedLegacyLootCodecsAndRegistrationsAreHeldAtomically() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val producer = """
            package demo;
            import com.google.gson.JsonObject;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
            import net.minecraftforge.common.loot.LootModifier;
            public class Subject extends LootModifier {
                Subject(LootItemCondition[] conditions) { super(conditions); }
                public static class Serializer extends GlobalLootModifierSerializer<Subject> {
                    @Override
                    public Subject read(ResourceLocation location, JsonObject input, LootItemCondition[] conditions) {
                        return new Subject(conditions);
                    }
                    @Override
                    public JsonObject write(Subject value) { return null; }
                }
            }
        """.trimIndent()
        val subscriber = """
            package demo;
            import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            class Registrar {
                @SubscribeEvent
                public static void register(RegistryEvent.Register<GlobalLootModifierSerializer<?>> event) {
                    event.getRegistry().register(new Subject.Serializer().setRegistryName(exampleNamespace, "registered"));
                }
            }
        """.trimIndent()
        fun registerFixture(name: String, source: String, listener: String): Pair<Path, Path> {
            val root = workspace.resolve(name).resolve("src/main/java/demo")
            Files.createDirectories(root)
            val first = Files.writeString(root.resolve("Subject.java"), source)
            val second = Files.writeString(root.resolve("Registrar.java"), listener)
            return first to second
        }
        val (compiledSource, compiledListener) = registerFixture("codec-public-abi", producer, subscriber)
        val root = workspace.resolve("codec-public-abi")
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, preview.totalChanges)
        assertEquals(1, preview.totalSkipped)
        assertEquals(producer, Files.readString(compiledSource))
        assertEquals(subscriber, Files.readString(compiledListener))
        val result = MigrationEngine.run(root, context, options)
        assertEquals(0, result.totalChanges)
        assertEquals(preview.totalSkipped, result.totalSkipped)
        assertEquals(producer, Files.readString(compiledSource))
        assertEquals(subscriber, Files.readString(compiledListener))
        for ((i, inputs) in listOf(
            producer.replace("return null;", "return nonstandard(value);") to subscriber,
            producer.replace("Subject(LootItemCondition[]", "static int counter = initialize(); Subject(LootItemCondition[]") to subscriber,
            producer to subscriber.replace("register(new Subject.Serializer()", "register(new Other.Serializer()"),
            producer to subscriber.replace("class Registrar {", "class Registrar { Object escapes = Subject.Serializer.class;"),
        ).withIndex()) {
            val key = "codec-negative-$i"
            val (oldSource, oldListener) = registerFixture(key, inputs.first, inputs.second)
            val refusal = MigrationEngine.run(workspace.resolve(key), context, options)
            assertEquals(0, refusal.totalChanges, key)
            assertEquals(1, refusal.totalSkipped, key)
            assertEquals(inputs.first, Files.readString(oldSource), key)
            assertEquals(inputs.second, Files.readString(oldListener), key)
        }
    }

    @Test
    fun placementRandomUsesTheSameNativeFilterAndRejectsLegacyGaussian() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.levelgen.placement.PlacementFilter;
            import net.minecraft.world.level.levelgen.placement.PlacementContext;
            class Demo extends PlacementFilter {
                @Override
                protected boolean shouldPlace(PlacementContext context, Random rng, BlockPos position) {
                    return rng.nextInt(3) == 0;
                }
            }
        """.trimIndent()
        val file = java(workspace, "placement-random", original)
        val root = workspace.resolve("placement-random")
        assertEquals(1, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
        assertEquals(original, Files.readString(file))
        assertEquals(1, MigrationEngine.run(root, context, options).totalChanges)
        assertEquals(original.replace("Random rng", "net.minecraft.util.RandomSource rng"), Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        for ((i, negative) in listOf(
            original.replace("net.minecraft.world.level.levelgen.placement.PlacementFilter", "custom.PlacementFilter"),
            original.replace("rng.nextInt(3)", "rng.nextGaussian()"),
            original.replace("rng.nextInt(3)", "receiveJavaRandom(rng)"),
        ).withIndex()) {
            val key = "placement-random-negative-$i"
            val other = java(workspace, key, negative)
            assertEquals(0, MigrationEngine.run(workspace.resolve(key), context, options).totalChanges, key)
            assertEquals(negative, Files.readString(other), key)
        }
    }

    @Test
    fun oreExperienceUsesOneLegacyBlockRandomRatherThanTheCallerRandom() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val original = """
            package demo;
            import net.minecraft.world.level.block.OreBlock;
            class Demo {
                Holder<OreBlock> typed;
                Object factory = OreBlock::new;
                Object zero = new OreBlock(properties);
                Object bounded = new OreBlock(properties, range);
            }
        """.trimIndent()
        val file = java(workspace, "ore-random", original)
        val root = workspace.resolve("ore-random")
        val helper = root.resolve("src/main/java/com/modporter/compat/forge1192/LegacyOreBlock.java")
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(root, context, options, dryRun = dry)
            assertEquals(0, result.totalChanges)
            val refusals = result.passResults.flatMap { it.refusals }
                .filter { it.ruleId == "forge-ore-experience-compat" }
            assertEquals(4, refusals.size)
            assertEquals(true, refusals.all { "requires one verified shared Forge runtime" in it.reason })
            assertEquals(original, Files.readString(file))
            assertEquals(false, Files.exists(helper))
        }
        for ((i, negative) in listOf(
            original.replace("class Demo {", "class Demo extends OreBlock {"),
            original.replace("class Demo {", "class Demo { Object concrete = OreBlock.class;"),
            original.replace("new OreBlock(properties, range)", "new OreBlock(properties, range) {}"),
            original.replace("class Demo {", """class Demo { String reflection = "net.minecraft.world.level.block.OreBlock";"""),
        ).withIndex()) {
            val key = "ore-random-negative-$i"
            val other = java(workspace, key, negative)
            val refusal = MigrationEngine.run(workspace.resolve(key), context, options)
            assertEquals(0, refusal.totalChanges, key)
            assertEquals(1, refusal.totalSkipped, key)
            assertEquals(negative, Files.readString(other), key)
        }
        val collision = java(workspace, "ore-helper-collision", original)
        val collisionRoot = workspace.resolve("ore-helper-collision")
        val arbitrary = collisionRoot.resolve("src/main/java/com/modporter/compat/forge1192/LegacyOreBlock.java")
        Files.createDirectories(arbitrary.parent)
        Files.writeString(arbitrary, "// Existing user file")
        assertEquals(0, MigrationEngine.run(collisionRoot, context, options).totalChanges)
        assertEquals("// Existing user file", Files.readString(arbitrary))
        assertEquals(original, Files.readString(collision))
    }

    @Test
    fun forge1181UsesItsPinnedOptInCommonSubsetAndLeavesThePrimaryRouteUntouched() {
        val source = PlatformCoordinate("forge", "1.18.1")
        val target = PlatformCoordinate("forge", "1.19.2")
        val patchPlan = MigrationRoutes.planner.plan(source, target)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(patchPlan) }
        val patchContext = MigrationEngine.context(patchPlan, allowExperimental = true)
        assertEquals(source, patchContext.source.coordinate)
        assertEquals("39.0.36", patchContext.source.loaderVersion)
        assertEquals("[1.18.1]", patchContext.source.minecraftRange)
        assertEquals("forge-1.18.1-to-forge-1.19.2", patchPlan.steps.single().id)
        assertEquals("forge-1.18.2-to-forge-1.19.2", plan.steps.single().id)
        val oldSource = """
            import net.minecraft.network.chat.TranslatableComponent;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import net.minecraftforge.event.entity.living.LivingDeathEvent;
            class Demo {
                Object a() { return new TranslatableComponent("key"); }
                Object b() { return new TextComponent("other"); }
                Object entities = ForgeRegistries.BLOCK_ENTITIES;
                Object join(EntityJoinWorldEvent event) { return event.getWorld(); }
                Object other(LivingDeathEvent event) { return event.getEntityLiving(); }
                Object save(Object payload) { return payload; }
            }
        """.trimIndent()
        val file = java(workspace, "exact-patch-common", oldSource)
        val root = workspace.resolve("exact-patch-common")
        val options = PipelineOptions(offline = true)
        assertEquals(4, MigrationEngine.run(root, patchContext, options, dryRun = true).totalChanges)
        assertEquals(oldSource, Files.readString(file))
        assertEquals(4, MigrationEngine.run(root, patchContext, options).totalChanges)
        val expected = oldSource.replace("net.minecraft.network.chat.TranslatableComponent", "net.minecraft.network.chat.Component")
            .replace("new TranslatableComponent(", "Component.translatable(")
            .replace("ForgeRegistries.BLOCK_ENTITIES", "ForgeRegistries.BLOCK_ENTITY_TYPES")
            .replace("EntityJoinWorldEvent", "EntityJoinLevelEvent")
            .replace("event.getWorld()", "event.getLevel()")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, MigrationEngine.run(root, patchContext, options).totalChanges)
    }

    // A guarded payload is not proof of delivery. Verify the original fixture on
    // both paths; the migration itself must never introduce receiveCanceled.
    private fun expectUnverifiedDelivery(
        name: String, source: String, context: MigrationContext, options: PipelineOptions, vararg reasons: String,
    ) {
        val path = java(workspace, name, source)
        for (preview in listOf(true, false)) {
            val held = MigrationEngine.run(workspace.resolve(name), context, options, dryRun = preview)
            assertEquals(0, held.totalChanges, name)
            assertEquals(0, held.totalErrors, name)
            assertEquals(reasons.size, held.totalSkipped, name)
            assertEquals(reasons.toList(), held.passResults.flatMap { it.skipped }, name)
            assertEquals(source, Files.readString(path), name)
        }
    }

    private fun java(root: Path, sourceSet: String, body: String): Path =
        root.resolve(sourceSet).resolve("src/main/java/demo/Demo.java").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, body)
        }

    private fun resource(project: Path, name: String, body: String): Path =
        project.resolve("src/main/resources").resolve(name).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, body)
        }
}
