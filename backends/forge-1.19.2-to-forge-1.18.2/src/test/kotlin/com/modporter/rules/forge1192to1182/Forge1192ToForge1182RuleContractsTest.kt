package com.modporter.rules.forge1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import com.modporter.registry.SdkPair
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1192ToForge1182RuleContractsTest {
    @TempDir lateinit var temp: Path

    private val parser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)
    )

    private fun listenerUnit(source: String): com.github.javaparser.ast.CompilationUnit {
        val root = temp.resolve("listener-stubs").createDirectories()
        fun stub(name: String, body: String) {
            val path = root.resolve(name.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package " + name.substringBeforeLast('.') + "; " + body)
        }
        stub("net.minecraftforge.eventbus.api.IEventBus",
            "public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> listener); }")
        for (event in listOf("client.event.RegisterKeyMappingsEvent", "registries.RegisterEvent",
            "client.event.RegisterClientTooltipComponentFactoriesEvent")) {
            stub("net.minecraftforge.$event", "public class " + event.substringAfterLast('.') + " {}")
        }
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(root))
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        val parsed = JavaParser(config).parse(source)
        assertTrue(parsed.isSuccessful)
        return parsed.result.orElseThrow()
    }

    @Test fun `route is registered as experimental single hop requiring sdk lock`() {
        val route = assertNotNull(MigrationRoutes.get("forge-1.19.2-to-forge-1.18.2"))
        assertEquals(PlatformCoordinate("forge", "1.19.2"), route.source)
        assertEquals(PlatformCoordinate("forge", "1.18.2"), route.target)
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        val desc = RulePacks.descriptor("forge1192-forge1182")
        assertTrue(desc.requiresSdkPair)

        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        assertEquals(1, plan.steps.size)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan, allowExperimental = false) }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertFailsWith<IllegalArgumentException> { SdkPair.resolve(null, ctx) }
    }

    @Test fun `component factories rewrite cleanly and refuse method references and shadowing`() {
        val file = temp.resolve("Msg.java")
        val src = """
            package test;
            import net.minecraft.network.chat.Component;
            public class Msg {
                Component a() { return Component.literal("hi"); }
                Component b(String k) { return Component.translatable(k, 1); }
                Component c() { return Component.empty(); }
            }
        """.trimIndent()
        val out = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(src).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("new TextComponent(\"hi\")" in updated)
        assertTrue("new TranslatableComponent(k, 1)" in updated)
        assertTrue("TextComponent.EMPTY" in updated)
        assertTrue("import net.minecraft.network.chat.TextComponent;" in updated)
        assertTrue("import net.minecraft.network.chat.TranslatableComponent;" in updated)

        // Positive: Component::literal rewrites losslessly to TextComponent::new
        val litRefSrc = """
            package test;
            import net.minecraft.network.chat.Component;
            import java.util.function.Function;
            public class Msg {
                Function<String, Component> fn() { return Component::literal; }
            }
        """.trimIndent()
        val litRefOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(litRefSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(litRefOut.refusals.isEmpty())
        assertTrue("TextComponent::new" in assertNotNull(litRefOut.updatedSource))

        // Negative: non-constructor method reference Component::empty must be refused
        val mrefSrc = """
            package test;
            import net.minecraft.network.chat.Component;
            import java.util.function.Supplier;
            public class Msg {
                Supplier<Component> fn() { return Component::empty; }
            }
        """.trimIndent()
        val mrefOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(mrefSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(mrefOut.refusals.isNotEmpty())
        assertNull(mrefOut.updatedSource)

        // Negative: shadowed Component class must be refused
        val shadowedSrc = """
            package test;
            import net.minecraft.network.chat.Component;
            public class Msg {
                static class Component {}
                Object a() { return Component.literal("x"); }
            }
        """.trimIndent()
        val shadowedOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(shadowedSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(shadowedOut.refusals.isNotEmpty())
        assertNull(shadowedOut.updatedSource)
    }

    @Test fun `unrelated user Component class is untouched`() {
        val file = temp.resolve("Other.java")
        val src = """
            package test;
            import com.example.ui.Component;
            public class Other {
                Object a() { return Component.literal("keep"); }
            }
        """.trimIndent()
        val out = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(src).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(out.changes.isEmpty())
        assertTrue(out.refusals.isEmpty())
        assertNull(out.updatedSource)
    }

    @Test fun `random source rewrites lossless subset and refuses fork and positional`() {
        val file = temp.resolve("Rng.java")
        val okSrc = """
            package test;
            import net.minecraft.util.RandomSource;
            public class Rng {
                RandomSource r = RandomSource.create(42L);
                int roll() { return r.nextInt(6); }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty())
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("import java.util.Random;" in updated)
        assertTrue("Random r = new Random(42L);" in updated)
        assertFalse("RandomSource" in updated)

        val badSrc = """
            package test;
            import net.minecraft.util.RandomSource;
            public class Rng {
                void bad(RandomSource r) { r.fork(); }
            }
        """.trimIndent()
        val badOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badOut.refusals.isNotEmpty())
        assertNull(badOut.updatedSource)
    }

    @Test fun `1-to-1 reversible class renames rewrite EntityJoinLevelEvent and LevelEvent`() {
        val file = temp.resolve("Events.java")
        val src = """
            package test;
            import net.minecraftforge.event.entity.EntityJoinLevelEvent;
            public class Events {
                void onJoin(EntityJoinLevelEvent e) {}
            }
        """.trimIndent()
        val out = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(src).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import net.minecraftforge.event.entity.EntityJoinWorldEvent;" in updated)
        assertTrue("void onJoin(EntityJoinWorldEvent e)" in updated)
    }

    @Test fun `explicit refusal triggers for 1_19-only features`() {
        val file = temp.resolve("Only119.java")
        for (fqn in listOf(
            "net.minecraftforge.registries.RegisterEvent",
            "net.minecraft.world.entity.monster.warden.Warden",
            "net.minecraft.world.entity.animal.allay.Allay",
            "net.minecraft.network.chat.PlayerChatMessage",
            "net.minecraft.world.level.block.SculkCatalystBlock",
        )) {
            val src = "package test;\nimport $fqn;\npublic class Only119 {}\n"
            val out = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(src).result.orElseThrow(), Forge1192BackportSdkContext())
            assertTrue(out.refusals.any { fqn in it.toString() }, "Expected refusal for $fqn")
            assertNull(out.updatedSource)
        }
    }

    @Test fun `forge registries fields rewrite and refuse 1_19-only registries`() {
        val file = temp.resolve("Regs.java")
        val okSrc = """
            package test;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class Regs {
                Object a = DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, "demo");
                Object b = DeferredRegister.create(ForgeRegistries.MENU_TYPES, "demo");
                Object c = DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, "demo");
                Object d = DeferredRegister.create(ForgeRegistries.VILLAGER_PROFESSIONS, "demo");
                Object e = ForgeRegistries.Keys.MENU_TYPES;
                Object f = DeferredRegister.create(ForgeRegistries.RECIPE_TYPES, "demo");
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("ForgeRegistries.BLOCK_ENTITIES" in updated)
        assertTrue("ForgeRegistries.CONTAINERS" in updated)
        assertTrue("ForgeRegistries.ENTITIES" in updated)
        assertTrue("ForgeRegistries.PROFESSIONS" in updated)
        assertTrue("ForgeRegistries.Keys.CONTAINER_TYPES" in updated)
        assertTrue("Registry.RECIPE_TYPE_REGISTRY" in updated)

        val badSrc = """
            package test;
            import net.minecraftforge.registries.ForgeRegistries;
            public class Regs {
                Object x = ForgeRegistries.FLUID_TYPES;
            }
        """.trimIndent()
        val badOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badOut.refusals.any { "MISSING_TARGET_SDK" in it.reason })
        assertNull(badOut.updatedSource)
    }

    @Test fun `forge capabilities lower to 1_18_2 capability constants and preserve unrelated user class`() {
        val file = temp.resolve("Caps.java")
        val okSrc = """
            package test;
            import net.minecraftforge.common.capabilities.ForgeCapabilities;
            public class Caps {
                Object a = ForgeCapabilities.ITEM_HANDLER;
                Object b = ForgeCapabilities.FLUID_HANDLER;
                Object c = ForgeCapabilities.ENERGY;
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty())
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("CapabilityItemHandler.ITEM_HANDLER_CAPABILITY" in updated)
        assertTrue("CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY" in updated)
        assertTrue("CapabilityEnergy.ENERGY" in updated)
        assertFalse("ForgeCapabilities" in updated)

        val unrelatedSrc = """
            package test;
            import com.example.ForgeCapabilities;
            public class Caps {
                Object a = ForgeCapabilities.ITEM_HANDLER;
            }
        """.trimIndent()
        val unOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(unrelatedSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(unOut.changes.isEmpty())
        assertTrue(unOut.refusals.isEmpty())
    }

    @Test fun `provable RegisterEvent lowers to RegistryEvent_Register and refuses non-standard keys`() {
        val file = temp.resolve("ModItems.java")
        val okSrc = """
            package test;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            @Mod.EventBusSubscriber(modid = "demo", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class ModItems {
                @SubscribeEvent
                public static void registerSerializers(RegisterEvent event) {
                    event.register(ForgeRegistries.Keys.RECIPE_SERIALIZERS, helper -> {
                        helper.register("upgrade", MyRecipe.SERIALIZER);
                    });
                }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("RegistryEvent.Register<RecipeSerializer<?>> event" in updated)
        assertTrue("""event.getRegistry().register(MyRecipe.SERIALIZER.setRegistryName(new ResourceLocation("demo", "upgrade")));""" in updated)
        assertFalse("RegisterEvent" in updated)

        val badSrc = """
            package test;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            @Mod.EventBusSubscriber(modid = "demo", bus = Mod.EventBusSubscriber.Bus.MOD)
            public class ModItems {
                @SubscribeEvent
                public static void regArgs(RegisterEvent event) {
                    event.register(ForgeRegistries.Keys.COMMAND_ARGUMENT_TYPES, helper -> {
                        helper.register("arg", MyArg.INFO);
                    });
                }
            }
        """.trimIndent()
        val badOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badOut.refusals.any { "MISSING_TARGET_SDK" in it.reason })
        assertNull(badOut.updatedSource)
    }

    @Test fun `MissingMappingsEvent lowers multi-registry loops into split RegistryEvent_MissingMappings handlers`() {
        val file = temp.resolve("Remap.java")
        val okSrc = """
            package test;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.MissingMappingsEvent;
            public class Remap {
                @SubscribeEvent
                public static void onMissing(MissingMappingsEvent event) {
                    for (MissingMappingsEvent.Mapping<Block> m : event.getAllMappings(ForgeRegistries.Keys.BLOCKS)) {
                        String p = m.getKey().getPath();
                    }
                    for (MissingMappingsEvent.Mapping<Item> m : event.getAllMappings(ForgeRegistries.Keys.ITEMS)) {
                        String p = m.getKey().getPath();
                    }
                }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("RegistryEvent.MissingMappings<Block> event" in updated)
        assertTrue("RegistryEvent.MissingMappings<Item> event" in updated)
        assertTrue("event.getAllMappings()" in updated)
        assertTrue("m.key.getPath()" in updated)
        assertFalse("MissingMappingsEvent" in updated)
    }

    @Test fun `color handlers, model events, ModelData, QuadTransformers, and gameplay APIs rewrite and refuse 1_19-only rendering hooks`() {
        val file = temp.resolve("Client.java")
        val okSrc = """
            package test;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.block.model.BakedQuad;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.core.Direction;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.client.event.ModelEvent;
            import net.minecraftforge.client.event.RegisterColorHandlersEvent;
            import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
            import net.minecraftforge.client.extensions.common.IClientItemExtensions;
            import net.minecraftforge.client.model.BakedModelWrapper;
            import net.minecraftforge.client.model.IQuadTransformer;
            import net.minecraftforge.client.model.QuadTransformers;
            import net.minecraftforge.client.model.data.ModelData;
            import net.minecraftforge.client.model.data.ModelProperty;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.network.NetworkHooks;
            import java.util.List;
            public class Client extends BakedModelWrapper<BakedModel> {
                static final ModelProperty<BlockState> PROP = new ModelProperty<>();
                Client(BakedModel m) { super(m); }
                @SubscribeEvent
                public static void colors(RegisterColorHandlersEvent.Item e) { e.register((s, i) -> -1); }
                @SubscribeEvent
                public static void models(ModelEvent.RegisterAdditional e) { e.register(new ResourceLocation("a", "b")); }
                @SubscribeEvent
                public static void baked(ModelEvent.BakingCompleted e) { e.getModels().clear(); }
                @SubscribeEvent
                public static void keys(RegisterKeyMappingsEvent e) { e.register(null); }
                ModelData build(BlockState s) { return ModelData.builder().with(PROP, s).build(); }
                void open(ServerPlayer p) {
                    NetworkHooks.openScreen(p, null);
                    p.sendSystemMessage(Component.literal("ok"));
                    Object ext = IClientItemExtensions.of(null);
                    Object d = IClientItemExtensions.DEFAULT;
                }
                public List<BakedQuad> transform(BlockState s, Direction side, RandomSource rand, ModelData data) {
                    BakedModel base = this;
                    IQuadTransformer qt = QuadTransformers.applying(null);
                    return qt.process(base.getQuads(s, side, rand, ModelData.EMPTY));
                }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("ColorHandlerEvent.Item e" in updated)
        assertTrue("e.getItemColors().register" in updated)
        assertTrue("ModelRegistryEvent e" in updated)
        assertTrue("ForgeModelBakery.addSpecialModel" in updated)
        assertTrue("ModelBakeEvent e" in updated)
        assertTrue("e.getModelRegistry().clear()" in updated)
        assertTrue("FMLClientSetupEvent e" in updated)
        assertTrue("ClientRegistry.registerKeyBinding" in updated)
        assertTrue("new ModelDataMap.Builder().withInitial(PROP, s).build()" in updated)
        assertTrue("EmptyModelData.INSTANCE" in updated)
        assertTrue("IModelData" in updated)
        assertTrue("QuadTransformer qt = new QuadTransformer(null);" in updated)
        assertTrue("qt.processMany(" in updated)
        assertFalse("MinecraftForgeClient.getRenderType()" in updated)
        assertTrue("NetworkHooks.openGui(p, null)" in updated)
        assertTrue("p.sendMessage(new TextComponent(\"ok\"), Util.NIL_UUID)" in updated)
        assertTrue("RenderProperties.get(null)" in updated)
        assertTrue("IItemRenderProperties.DUMMY" in updated)

        // Negative: ChunkRenderTypeSet must refuse explicitly
        val badChunkRt = """
            package test;
            import net.minecraftforge.client.ChunkRenderTypeSet;
            public class BadModel {}
        """.trimIndent()
        val badOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badChunkRt).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason })
        assertNull(badOut.updatedSource)
    }

    @Test fun `resource pass lowers pack format and refuses 1_19 biome modifiers`() {
        val proj = temp.resolve("res-proj")
        val res = proj.resolve("src/main/resources")
        res.createDirectories()
        val mcmeta = res.resolve("pack.mcmeta")
        mcmeta.writeText("""{"pack":{"description":"d","pack_format":9,"forge:data_pack_format":10}}""")
        val pass = Forge1192ToForge1182ResourcePass(Forge1192BackportSdkContext())
        val ok = pass.apply(proj)
        assertTrue(ok.errors.isEmpty())
        val text = mcmeta.readText()
        assertTrue(""""pack_format": 8""" in text)
        assertTrue(""""forge:data_pack_format": 9""" in text)

        val bm = res.resolve("data/demo/forge/biome_modifier/add.json")
        bm.parent.createDirectories()
        bm.writeText("""{"type":"forge:add_spawns"}""")
        val bad = pass.apply(proj)
        assertTrue(bad.errors.any { "biome_modifier" in it })
    }

    @Test fun `gradle pass rewrites Forge 1_19_2 coordinates and mods toml ranges to 1_18_2`() {
        val pass = Forge1192ToForge1182GradleBuildPass(Forge1192BackportSdkContext())
        val buildOut = pass.rewriteBuildGradle(
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft { mappings channel: 'official', version: '1.19.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent()
        )
        assertTrue("version '6.0.54'" in buildOut)
        assertTrue("version: '1.18.2'" in buildOut)
        assertTrue("'net.minecraftforge:forge:1.18.2-40.3.0'" in buildOut)

        val propsOut = pass.rewriteProperties("minecraft_version=1.19.2\nforge_version=43.5.0\nmapping_version=1.19.2\n")
        assertTrue("minecraft_version=1.18.2" in propsOut)
        assertTrue("forge_version=40.3.0" in propsOut)
        assertTrue("mapping_version=1.18.2" in propsOut)

        val tomlOut = pass.rewriteModsToml(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            issueTrackerURL="https://example.invalid/issues"
            license="MIT"
            [[mods]]
            modId="demo"
            [[dependencies.demo]]
            modId="forge"
            versionRange="[43,)"
            [[dependencies.demo]]
            modId="minecraft"
            versionRange="[1.19.2,1.20)"
            """.trimIndent()
        )
        assertTrue("""loaderVersion="[40,)"""" in tomlOut, tomlOut)
        assertTrue("""issueTrackerURL="https://example.invalid/issues"""" in tomlOut, tomlOut)
        assertTrue("""license="MIT"""" in tomlOut, tomlOut)
        assertTrue("""modId="demo"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[1.18.2,1.19)"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[40,)"""" in tomlOut, tomlOut)

        val combinedPropsOut = pass.rewriteProperties("forge_version=1.19.2-43.1.3\nmcp_mappings_version=1.19\nfml=43\n")
        assertTrue("forge_version=1.18.2-40.3.0" in combinedPropsOut, combinedPropsOut)
        assertTrue("mcp_mappings_version=1.18.2" in combinedPropsOut, combinedPropsOut)
        assertTrue("fml=40" in combinedPropsOut, combinedPropsOut)

        val classifierOut = pass.rewriteBuildGradle("task sourcesJar(type: Jar) {\n    classifier = 'sources'\n}\n")
        assertTrue("archiveClassifier.set('sources')" in classifierOut, classifierOut)

        val replaceResOut = pass.rewriteBuildGradle(
            """
            task replaceResources {
                copy {
                    outputs.upToDateWhen { false }
                    with modsTomlSpec
                    into processResources.destinationDir
                }
            }
            """.trimIndent()
        )
        assertTrue("mustRunAfter processResources" in replaceResOut, replaceResOut)
        assertTrue("doLast {" in replaceResOut, replaceResOut)
        val exactMcToml = pass.rewriteModsToml("[[dependencies.demo]]\nmodId=\"minecraft\"\nversionRange=\"[1.19.2]\"\n")
        assertTrue("""versionRange="[1.18.2,1.19)"""" in exactMcToml, exactMcToml)

        val modrinthStripped = pass.rewriteBuildGradle(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
                id 'com.modrinth.minotaur' version '2.4.4'
            }
            modrinth {
                token = 1234
                projectId = 'demo'
            }
            """.trimIndent()
        )
        assertFalse("minotaur" in modrinthStripped, modrinthStripped)
        assertFalse("modrinth {" in modrinthStripped, modrinthStripped)
        assertTrue("version '6.0.54'" in modrinthStripped, modrinthStripped)
    }

    @Test fun `tooltip factories, fluid client extensions, CachedOutput, ItemInput, ItemParser, and RegisterEvent CraftingHelper`() {
        val file = temp.resolve("M3Rules.java")
        val okSrc = """
            package test;
            import com.mojang.brigadier.StringReader;
            import net.minecraft.commands.arguments.item.ItemInput;
            import net.minecraft.commands.arguments.item.ItemParser;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.Registry;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
            import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
            import net.minecraftforge.common.crafting.CraftingHelper;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fluids.FluidStack;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            public class M3Rules {
                @SubscribeEvent
                public static void tooltips(RegisterClientTooltipComponentFactoriesEvent e) {
                    e.register(Object.class, o -> null);
                }
                @SubscribeEvent
                public static void regConds(RegisterEvent e) {
                    e.register(ForgeRegistries.Keys.RECIPE_SERIALIZERS, h -> {
                        CraftingHelper.register(null);
                    });
                }
                ResourceLocation tex(FluidStack fs) {
                    return IClientFluidTypeExtensions.of(fs.getFluid()).getStillTexture(fs);
                }
                int color(FluidStack fs) {
                    return IClientFluidTypeExtensions.of(fs.getFluid()).getTintColor(fs);
                }
                void data(CachedOutput out, Item item, StringReader reader) throws Exception {
                    ItemParser.ItemResult res = ItemParser.parseForItem(HolderLookup.forRegistry(Registry.ITEM), reader);
                    Item parsed = res.item().value();
                    Object nbt = res.nbt();
                }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("FMLClientSetupEvent e" in updated, updated)
        assertTrue("MinecraftForgeClient.registerTooltipComponentFactory(Object.class, o -> null);" in updated, updated)
        assertTrue("RegistryEvent.Register<RecipeSerializer<?>> e" in updated, updated)
        assertTrue("CraftingHelper.register(null);" in updated, updated)
        assertTrue("fs.getFluid().getAttributes().getStillTexture(fs)" in updated, updated)
        assertTrue("fs.getFluid().getAttributes().getColor(fs)" in updated, updated)
        assertFalse("IClientFluidTypeExtensions" in updated, updated)
        assertTrue("HashCache out" in updated, updated)
        assertTrue("new ItemParser(reader, false).parse()" in updated, updated)
        assertTrue("res.getItem()" in updated, updated)
        assertTrue("res.getNbt()" in updated, updated)
        assertFalse("HolderLookup" in updated, updated)

        // Negative: unmapped IClientFluidTypeExtensions method must refuse explicitly
        val badFluidSrc = """
            package test;
            import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
            import net.minecraftforge.fluids.FluidStack;
            public class BadFluid {
                Object fog(FluidStack fs) { return IClientFluidTypeExtensions.of(fs.getFluid()).modifyFogColor(null, 0f, null, 0, 0f, null); }
            }
        """.trimIndent()
        val badOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badFluidSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason })
        assertNull(badOut.updatedSource)
    }

    @Test fun `DataProvider saveStable, BufferUploader drawWithShader, cross-file addListener, and ArgumentTypeInfo refusal contracts`() {
        val file = temp.resolve("M3bRules.java")
        val okSrc = """
            package test;
            import com.mojang.blaze3d.vertex.BufferBuilder;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.brigadier.StringReader;
            import net.minecraft.commands.arguments.item.ItemInput;
            import net.minecraft.commands.arguments.item.ItemParser;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.Registry;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.DataProvider;
            import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
            import java.nio.file.Path;
            public class M3bRules {
                public static void onRegisterKeyMappings(RegisterKeyMappingsEvent e) { e.register(null); }
                void render(BufferBuilder buf) {
                    BufferUploader.drawWithShader(buf.end());
                }
                void save(CachedOutput cache, Path p) throws Exception {
                    DataProvider.saveStable(cache, null, p);
                }
                Object parse(StringReader reader) throws Exception {
                    ItemParser.ItemResult r = ItemParser.parseForItem(HolderLookup.forRegistry(Registry.ITEM), reader);
                    return new ItemInput(r.item(), r.nbt());
                }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(
            file,
            listenerUnit(okSrc),
            Forge1192BackportSdkContext(),
            projectAddListeners = setOf("test.M3bRules" to
                "onRegisterKeyMappings(net.minecraftforge.client.event.RegisterKeyMappingsEvent)"),
        )
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("FMLClientSetupEvent e" in updated, updated)
        assertTrue("buf.end();" in updated && "BufferUploader.end(buf);" in updated, updated)
        assertTrue("DataProvider.save(new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create(), cache, null, p)" in updated, updated)
        assertTrue("new ItemInput(r.getItem(), r.getNbt())" in updated, updated)

        // Negative 1: non-simple BufferUploader receiver refuses with EVALUATION_ORDER_UNSAFE
        val unsafeBufSrc = """
            package test;
            import com.mojang.blaze3d.vertex.BufferBuilder;
            import com.mojang.blaze3d.vertex.BufferUploader;
            public class UnsafeBuf {
                BufferBuilder getBuf() { return null; }
                void bad() { BufferUploader.drawWithShader(getBuf().end()); }
            }
        """.trimIndent()
        val unsafeOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(unsafeBufSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(unsafeOut.refusals.any { "EVALUATION_ORDER_UNSAFE" in it.reason })
        assertNull(unsafeOut.updatedSource)

        // Negative 2: 1.19 ArgumentTypeInfo / CommandBuildContext refuse with MISSING_TARGET_SDK
        val argInfoSrc = """
            package test;
            import net.minecraft.commands.synchronization.ArgumentTypeInfo;
            public class CmdArg {}
        """.trimIndent()
        val argOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(argInfoSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(argOut.refusals.any { "MISSING_TARGET_SDK" in it.reason })
        assertNull(argOut.updatedSource)

        // Positive + negative: RegisterGuiOverlaysEvent -> FMLClientSetupEvent + OverlayRegistry
        val ovOkSrc = """
            package test;
            import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
            import net.minecraftforge.client.gui.overlay.IGuiOverlay;
            import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class HudOv {
                static IGuiOverlay OV;
                @SubscribeEvent
                public static void reg(RegisterGuiOverlaysEvent event) {
                    event.registerAbove(VanillaGuiOverlay.PORTAL.id(), "jumpscare", OV);
                    event.registerAboveAll("top_hud", OV);
                }
            }
        """.trimIndent()
        val ovOkOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(ovOkSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(ovOkOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{ovOkOut.refusals}")
        val ovUp = assertNotNull(ovOkOut.updatedSource)
        assertTrue("FMLClientSetupEvent event" in ovUp, ovUp)
        assertTrue("OverlayRegistry.registerOverlayAbove(ForgeIngameGui.PORTAL_ELEMENT, \"jumpscare\", OV);" in ovUp, ovUp)
        assertTrue("OverlayRegistry.registerOverlayTop(\"top_hud\", OV);" in ovUp, ovUp)
        assertFalse("RegisterGuiOverlaysEvent" in ovUp, ovUp)
        assertFalse("VanillaGuiOverlay" in ovUp, ovUp)

        val ovBadSrc = """
            package test;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class BadOv {
                @SubscribeEvent
                public static void reg(RegisterGuiOverlaysEvent event) {
                    event.registerAbove(new ResourceLocation("other", "custom"), "x", null);
                }
            }
        """.trimIndent()
        val ovBadOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(ovBadSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(ovBadOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason })
        assertNull(ovBadOut.updatedSource)

        val gPass = Forge1192ToForge1182GradleBuildPass(Forge1192BackportSdkContext())
        val curseTaskStripped = gPass.rewriteBuildGradle(
            "plugins { id 'com.matthewprenger.cursegradle' version '1.4.0' }\ncurseforge { project { id = '1' } }\ntasks.curseforge.dependsOn build\n"
        )
        assertFalse("curseforge" in curseTaskStripped, curseTaskStripped)
        val unownedCurseTask = "curseforge { project { id = '1' } }\ntasks.curseforge.dependsOn build\n"
        assertEquals(unownedCurseTask, gPass.rewriteBuildGradle(unownedCurseTask))

        // Positive: !event.getOverlay().id().equals(VanillaGuiOverlay.TITLE_TEXT.id()) -> event.getOverlay() != ForgeIngameGui.TITLE_TEXT_ELEMENT
        val ovIdSrc = """
            package test;
            import net.minecraftforge.client.event.RenderGuiOverlayEvent;
            import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
            public class OverlayIdCheck {
                void render(RenderGuiOverlayEvent.Pre event) {
                    if (!event.getOverlay().id().equals(VanillaGuiOverlay.TITLE_TEXT.id())) return;
                }
            }
        """.trimIndent()
        val ovIdOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(ovIdSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(ovIdOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{ovIdOut.refusals}")
        val ovIdUp = assertNotNull(ovIdOut.updatedSource)
        assertTrue("event.getOverlay() != ForgeIngameGui.TITLE_TEXT_ELEMENT" in ovIdUp, ovIdUp)
        assertFalse("VanillaGuiOverlay" in ovIdUp, ovIdUp)

        // Positive + negative: delegating RegisterClientTooltipComponentFactoriesEvent helper
        val delCallerSrc = """
            package test;
            import net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
            public class ClientHandler {
                public static void onTip(RegisterClientTooltipComponentFactoriesEvent event) {
                    TooltipScreen.registerTooltipFactory(event);
                }
            }
        """.trimIndent()
        val delCallerOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(
            file,
            listenerUnit(delCallerSrc),
            Forge1192BackportSdkContext(),
            projectAddListeners = setOf("test.ClientHandler" to "onTip(net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent)"),
            projectTooltipHandlers = setOf("onTip", "registerTooltipFactory"),
            projectDelegatedTooltipMethods = setOf("registerTooltipFactory"),
        )
        assertTrue(delCallerOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{delCallerOut.refusals}")
        val delCallerUp = assertNotNull(delCallerOut.updatedSource)
        assertTrue("FMLClientSetupEvent event" in delCallerUp, delCallerUp)
        assertTrue("TooltipScreen.registerTooltipFactory(event);" in delCallerUp, delCallerUp)

        // Negative: unknown external tooltip delegate must be refused
        val badDelOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(
            file,
            listenerUnit(delCallerSrc),
            Forge1192BackportSdkContext(),
            projectAddListeners = setOf("test.ClientHandler" to "onTip(net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent)"),
            projectTooltipHandlers = setOf("onTip"),
            projectDelegatedTooltipMethods = emptySet(),
        )
        assertTrue(badDelOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason })
        assertNull(badDelOut.updatedSource)
    }

    @Test fun `overlay PreLayer, ForgeIngameGui elements, VillageSiegeEvent, consumerNetworkThread, and Slot initialize contracts`() {
        val file = temp.resolve("OverlayAndNet.java")
        val okSrc = """
            package test;
            import net.minecraft.world.Container;
            import net.minecraft.world.inventory.Slot;
            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.client.event.RenderGuiOverlayEvent;
            import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
            import net.minecraftforge.event.village.VillageSiegeEvent;
            import net.minecraftforge.network.simple.SimpleChannel;
            public class OverlayAndNet extends Slot {
                OverlayAndNet(Container c, int i, int x, int y) { super(c, i, x, y); }
                void onOverlay(RenderGuiOverlayEvent.Pre e) {
                    if (e.getOverlay() != VanillaGuiOverlay.CROSSHAIR.type()) return;
                }
                void onSiege(VillageSiegeEvent e) { Object w = e.getLevel(); }
                void net(SimpleChannel ch) { ch.messageBuilder(Object.class, 0).consumerNetworkThread((m, ctx) -> {}).add(); }
                @Override public void set(ItemStack s) { this.setChanged(); }
                @Override public void initialize(ItemStack s) { this.setChanged(); }
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("RenderGameOverlayEvent.PreLayer e" in updated, updated)
        assertTrue("e.getOverlay() != ForgeIngameGui.CROSSHAIR_ELEMENT" in updated, updated)
        assertFalse("VanillaGuiOverlay" in updated, updated)
        assertTrue("e.getWorld()" in updated, updated)
        assertTrue(".consumer((m, ctx) ->" in updated, updated)
        assertFalse("@Override\n    public void initialize" in updated, updated)

        val badSlotSrc = """
            package test;
            import net.minecraft.world.Container;
            import net.minecraft.world.inventory.Slot;
            import net.minecraft.world.item.ItemStack;
            public class DivergentSlot extends Slot {
                DivergentSlot(Container c, int i, int x, int y) { super(c, i, x, y); }
                @Override public void set(ItemStack s) { this.setChanged(); }
                @Override public void initialize(ItemStack s) { super.set(s); System.out.println("special"); }
            }
        """.trimIndent()
        val badSlotOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badSlotSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badSlotOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason })
        assertNull(badSlotOut.updatedSource)
    }

    @Test fun `RegisterEvent addListener, guarded single-key setup, MissingMappings forEach, and KeyMappings addListener lower cleanly`() {
        val file = temp.resolve("Events2.java")
        val regSrc = """
            package test;
            import net.minecraft.core.Registry;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class Events2 {
                static Object itemX;
                static void init(IEventBus bus) { bus.addListener(Events2::reg); }
                private static void reg(RegisterEvent event) {
                    event.register(Registry.RECIPE_SERIALIZER_REGISTRY, helper ->
                        helper.register("upgrade", MyRecipe.SER));
                }
                @SubscribeEvent
                public static void regGuarded(RegisterEvent event) {
                    if (!event.getRegistryKey().equals(ForgeRegistries.Keys.ITEMS)) return;
                    itemX = new Object();
                    event.register(ForgeRegistries.Keys.ITEMS, helper -> helper.register("pearl", itemX));
                }
            }
        """.trimIndent()
        val regOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, listenerUnit(regSrc), Forge1192BackportSdkContext())
        assertTrue(regOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{regOut.refusals}")
        val regUpdated = assertNotNull(regOut.updatedSource)
        assertTrue("bus.addGenericListener(RecipeSerializer.class, Events2::reg)" in regUpdated, regUpdated)
        assertTrue("RegistryEvent.Register<RecipeSerializer<?>> event" in regUpdated, regUpdated)
        assertTrue("ModLoadingContext.get().getActiveNamespace()" in regUpdated, regUpdated)
        assertTrue("RegistryEvent.Register<Item> event" in regUpdated, regUpdated)
        assertTrue("itemX = new Object();" in regUpdated, regUpdated)

        val mmSrc = """
            package test;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.MissingMappingsEvent;
            public class RemapForEach {
                @SubscribeEvent
                public static void onMissing(MissingMappingsEvent e) {
                    e.getMappings(ForgeRegistries.Keys.ITEMS, "demo").forEach(m -> {
                        String p = m.getKey().getPath();
                    });
                }
            }
        """.trimIndent()
        val mmOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(mmSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(mmOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{mmOut.refusals}")
        val mmUpdated = assertNotNull(mmOut.updatedSource)
        assertTrue("RegistryEvent.MissingMappings<Item> e" in mmUpdated, mmUpdated)
        assertTrue("""e.getMappings("demo").forEach""" in mmUpdated, mmUpdated)
        assertTrue("m.key.getPath()" in mmUpdated, mmUpdated)

        val kmSrc = """
            package test;
            import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
            import net.minecraftforge.eventbus.api.IEventBus;
            public class Keys2 {
                Object key;
                void init(IEventBus bus) { bus.addListener(this::registerMapping); }
                private void registerMapping(final RegisterKeyMappingsEvent event) {
                    key = new Object();
                    event.register(key);
                }
            }
        """.trimIndent()
        val kmOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, listenerUnit(kmSrc), Forge1192BackportSdkContext())
        assertTrue(kmOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{kmOut.refusals}")
        val kmUpdated = assertNotNull(kmOut.updatedSource)
        assertTrue("FMLClientSetupEvent event" in kmUpdated, kmUpdated)
        assertTrue("key = new Object();" in kmUpdated, kmUpdated)
        assertTrue("ClientRegistry.registerKeyBinding(key);" in kmUpdated, kmUpdated)
    }

    @Test fun `M4 client screens, CommonComponents, nested Components, LevelStorageSource, FluidType BUCKET_VOLUME, RecipeSerializer, RegisterHelper, and ConfigValue refusal`() {
        val file = temp.resolve("Wave4Rules.java")
        val okSrc = """
            package test;
            import static net.minecraftforge.fluids.FluidType.BUCKET_VOLUME;
            import com.google.gson.JsonObject;
            import com.mojang.brigadier.StringReader;
            import java.nio.file.Path;
            import java.util.List;
            import net.minecraft.commands.arguments.item.ItemParser;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.Registry;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.network.chat.CommonComponents;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.level.storage.LevelStorageSource;
            import net.minecraft.world.level.storage.LevelSummary;
            import net.minecraftforge.client.ConfigScreenHandler;
            import net.minecraftforge.client.event.RenderGuiOverlayEvent;
            import net.minecraftforge.client.event.ScreenEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.forgespi.language.IModInfo;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            import net.minecraftforge.resource.PathPackResources;
            public class Wave4Rules implements RecipeSerializer<Object> {
                Path iconPath;
                int vol = BUCKET_VOLUME;
                Component msg = Component.translatable("k", Component.literal("v"));
                Component empty = CommonComponents.EMPTY;
                Object cfgFactory(IModInfo info) {
                    return ConfigScreenHandler.getScreenFactoryFor(info);
                }
                ConfigScreenHandler.ConfigScreenFactory mkFactory() {
                    return new ConfigScreenHandler.ConfigScreenFactory((mc, s) -> s);
                }
                PathPackResources pack;
                void worlds(LevelStorageSource src, LevelSummary sum) throws Exception {
                    List<LevelSummary> list = src.loadLevelSummaries(src.findLevelCandidates()).join();
                    this.iconPath = sum.getIcon();
                }
                void parseItem(String s) throws Exception {
                    ItemParser.ItemResult result = ItemParser.parseForItem(HolderLookup.forRegistry(Registry.ITEM), new StringReader(s));
                    Item i = result.item().get();
                }
                @SubscribeEvent
                public void onOpen(ScreenEvent.Opening event) {
                    if (event.getNewScreen() == null) event.setNewScreen(event.getCurrentScreen());
                }
                @SubscribeEvent
                public void onHud(RenderGuiOverlayEvent.Pre event) {
                    Object ps = event.getPoseStack();
                }
                @SubscribeEvent
                public static void reg(RegisterEvent event) {
                    event.register(ForgeRegistries.Keys.ITEMS, h -> {
                        regHelper(h, "alpha");
                    });
                }
                private static void regHelper(RegisterEvent.RegisterHelper<Item> helper, String name) {
                    helper.register(new ResourceLocation("demo", name), new Item(new Item.Properties()));
                }
                @Override public Object fromJson(ResourceLocation id, JsonObject j) { return null; }
                @Override public Object fromNetwork(ResourceLocation id, FriendlyByteBuf b) { return null; }
                @Override public void toNetwork(FriendlyByteBuf b, Object r) {}
            }
        """.trimIndent()
        val okOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(okSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("import static net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME;" in updated, updated)
        assertTrue("extends ForgeRegistryEntry<RecipeSerializer<?>> implements RecipeSerializer<Object>" in updated, updated)
        assertTrue("new TranslatableComponent(\"k\", new TextComponent(\"v\"))" in updated, updated)
        assertTrue("Component empty = TextComponent.EMPTY;" in updated, updated)
        assertTrue("ConfigGuiHandler.getGuiFactoryFor(info)" in updated, updated)
        assertTrue("ConfigGuiHandler.ConfigGuiFactory" in updated, updated)
        assertTrue("PathResourcePack pack;" in updated, updated)
        assertTrue("src.getLevelList()" in updated, updated)
        assertTrue("this.iconPath = sum.getIcon().toPath();" in updated, updated)
        assertTrue("Item i = result.getItem();" in updated, updated)
        assertTrue("ScreenOpenEvent event" in updated, updated)
        assertTrue("event.getScreen() == null" in updated, updated)
        assertTrue("event.setScreen(Minecraft.getInstance().screen)" in updated, updated)
        assertTrue("event.getMatrixStack()" in updated, updated)
        assertTrue("regHelper(event.getRegistry(), \"alpha\");" in updated, updated)
        assertTrue("IForgeRegistry<Item> helper" in updated, updated)
        assertTrue("helper.register((new Item(new Item.Properties())).setRegistryName(new ResourceLocation(\"demo\", name)))" in updated, updated)

        // Negative: ForgeConfigSpec.ConfigValue#getDefault() must refuse with MISSING_TARGET_SDK
        val badConfigSrc = """
            package test;
            import net.minecraftforge.common.ForgeConfigSpec;
            public class BadConfig {
                String read(ForgeConfigSpec.ConfigValue<String> cfg) {
                    return cfg.getDefault();
                }
            }
        """.trimIndent()
        val badConfigOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badConfigSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badConfigOut.refusals.any { "MISSING_TARGET_SDK" in it.reason && "getDefault" in it.reason }, "${'$'}{badConfigOut.refusals}")
        assertNull(badConfigOut.updatedSource)

        // Negative: non-BUCKET_VOLUME FluidType usage must still refuse
        val badFluidSrc = """
            package test;
            import net.minecraftforge.fluids.FluidType;
            public class BadFluid {
                FluidType make() { return new FluidType(FluidType.Properties.create()); }
            }
        """.trimIndent()
        val badFluidOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badFluidSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badFluidOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason && "FluidType" in it.reason }, "${'$'}{badFluidOut.refusals}")
        assertNull(badFluidOut.updatedSource)

        // Gradle: apply from curseforge.gradle / modrinth.gradle stripped cleanly + Gradle 8 archiveName & lazy configuration embed
        val gradlePass = Forge1192ToForge1182GradleBuildPass(Forge1192BackportSdkContext())
        val gradleOut = gradlePass.rewriteBuildGradle(
            """
            apply from: 'gradle/curseforge.gradle'
            apply from: 'gradle/modrinth.gradle'
            jar {
                from configurations.embed.collect { it.isDirectory() ? it : zipTree(it) }
            }
            task deobfJar(type: Jar) {
                archiveName = "${'$'}{baseName}-${'$'}{version}-deobf.${'$'}{extension}"
            }
            """.trimIndent(),
        )
        assertFalse("curseforge.gradle" in gradleOut, gradleOut)
        assertFalse("modrinth.gradle" in gradleOut, gradleOut)
        assertTrue("from({ configurations.embed.collect { it.isDirectory() ? it : zipTree(it) } })" in gradleOut, gradleOut)
        assertTrue("""archiveFileName = "${'$'}{archiveBaseName.get()}-${'$'}{archiveVersion.get()}-deobf.${'$'}{archiveExtension.get()}"""" in gradleOut, gradleOut)

        val remoteScriptGradle = gradlePass.rewriteBuildGradle(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'com.matthewprenger.cursegradle' version '1.4.0'
            }
            apply from: "https://example.invalid/mod.gradle"
            """.trimIndent(),
        )
        assertTrue("com.matthewprenger.cursegradle" in remoteScriptGradle, remoteScriptGradle)

        // Qualified Owner.this::method addListener, guarded setup-only RegisterEvent, ResourceKey.location(), and ForgeGui.rightHeight
        val extraSrc = """
            package test;
            import java.util.Map;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
            import net.minecraftforge.client.gui.overlay.ForgeGui;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegisterEvent;
            public class ExtraWave4 {
                void init(IEventBus bus) {
                    bus.addListener(ExtraWave4.this::onKeys);
                    bus.addListener(this::onRecipes);
                }
                void onKeys(RegisterKeyMappingsEvent e) { e.register(null); }
                void onRecipes(RegisterEvent e) {
                    if (!e.getRegistryKey().equals(ForgeRegistries.Keys.RECIPE_SERIALIZERS)) return;
                    System.out.println("hook");
                }
                @SubscribeEvent
                public static void regLoc(RegisterEvent e) {
                    e.register(ForgeRegistries.Keys.ITEMS, h -> {
                        for (Map.Entry<ResourceKey<Item>, Item> b : java.util.List.<Map.Entry<ResourceKey<Item>, Item>>of()) {
                            h.register(b.getKey().location(), b.getValue());
                        }
                    });
                }
                int hud(ForgeGui gui) { return gui.leftHeight + gui.rightHeight; }
            }
        """.trimIndent()
        val extraOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, listenerUnit(extraSrc), Forge1192BackportSdkContext())
        assertTrue(extraOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{extraOut.refusals}")
        val extraUpdated = assertNotNull(extraOut.updatedSource)
        assertTrue("void onKeys(FMLClientSetupEvent e)" in extraUpdated, extraUpdated)
        assertTrue("bus.addGenericListener(RecipeSerializer.class, this::onRecipes)" in extraUpdated, extraUpdated)
        assertTrue("void onRecipes(RegistryEvent.Register<RecipeSerializer<?>> e)" in extraUpdated, extraUpdated)
        assertTrue("e.getRegistry().register(b.getValue().setRegistryName(b.getKey().location()))" in extraUpdated, extraUpdated)
        assertTrue("gui.left_height + gui.right_height" in extraUpdated, extraUpdated)

        // var widening on Component factories + Item#getEnchantmentValue(ItemStack) positive/negative + BakedModel#getRenderTypes call-site refusal
        val varAndEnchSrc = """
            package test;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class VarAndEnch extends Item {
                VarAndEnch(Properties p) { super(p); }
                Component build() {
                    var msg = Component.translatable("k");
                    msg = msg.append("!");
                    return msg;
                }
                @Override
                public int getEnchantmentValue(ItemStack stack) {
                    return 1;
                }
            }
        """.trimIndent()
        val varAndEnchOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(varAndEnchSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(varAndEnchOut.refusals.isEmpty(), "Unexpected refusals: ${'$'}{varAndEnchOut.refusals}")
        val varUpdated = assertNotNull(varAndEnchOut.updatedSource)
        assertTrue("MutableComponent msg = new TranslatableComponent(\"k\");" in varUpdated, varUpdated)
        assertTrue("public int getEnchantmentValue()" in varUpdated, varUpdated)

        val badEnchSrc = """
            package test;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class StackDependentEnch extends Item {
                StackDependentEnch(Properties p) { super(p); }
                @Override
                public int getEnchantmentValue(ItemStack stack) {
                    return stack.isDamaged() ? 1 : 5;
                }
            }
        """.trimIndent()
        val badEnchOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badEnchSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badEnchOut.refusals.any { "MISSING_TARGET_SDK" in it.reason && "getEnchantmentValue" in it.reason }, "${'$'}{badEnchOut.refusals}")
        assertNull(badEnchOut.updatedSource)

        val badRenderTypesCallSrc = """
            package test;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.client.model.data.ModelData;
            public class RenderTypesCaller {
                void draw(BakedModel model, BlockState state) {
                    for (var rt : model.getRenderTypes(state, RandomSource.create(), ModelData.EMPTY)) {}
                }
            }
        """.trimIndent()
        val badRtCallOut = Forge1192ToForge1182TypedApiPass.rewriteUnit(file, parser.parse(badRenderTypesCallSrc).result.orElseThrow(), Forge1192BackportSdkContext())
        assertTrue(badRtCallOut.refusals.any { "NON_LOSSLESS_FEATURE" in it.reason && "getRenderTypes" in it.reason }, "${'$'}{badRtCallOut.refusals}")
        assertNull(badRtCallOut.updatedSource)
    }
}
