package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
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

class Forge1201ToForge1192RuleContractsTest {
    @TempDir lateinit var temp: Path

    private val parser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)
    )

    @Test fun `route is registered as experimental single hop requiring sdk lock`() {
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        assertEquals(PlatformCoordinate("forge", "1.20.1"), route.source)
        assertEquals(PlatformCoordinate("forge", "1.19.2"), route.target)
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        val desc = RulePacks.descriptor("forge1201-forge1192")
        assertTrue(desc.requiresSdkPair)

        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        assertEquals(1, plan.steps.size)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan, allowExperimental = false) }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertFailsWith<IllegalArgumentException> { SdkPair.resolve(null, ctx) }
    }

    @Test fun `map color and renderable rename when owned and reject when shadowed`() {
        val file = temp.resolve("Sample.java")
        val src = """
            package test;
            import net.minecraft.world.level.material.MapColor;
            import net.minecraft.client.gui.components.Renderable;
            public class Sample implements Renderable {
                MapColor color = MapColor.STONE;
            }
        """.trimIndent()
        val cu = parser.parse(src).result.orElseThrow()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, cu, Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("net.minecraft.world.level.material.MaterialColor" in updated)
        assertTrue("net.minecraft.client.gui.components.Widget" in updated)
        assertTrue("MaterialColor color = MaterialColor.STONE" in updated)
        assertFalse("MapColor" in updated)

        // Shadowed MapColor class in the same compilation unit must be refused, not renamed.
        val shadowedSrc = """
            package test;
            import net.minecraft.world.level.material.MapColor;
            public class MapColor {
                public static MapColor STONE = new MapColor();
            }
        """.trimIndent()
        val shadowedCu = parser.parse(shadowedSrc).result.orElseThrow()
        val shadowedOut = Forge1201TypeAndMemberRewriters.rewrite(file, shadowedCu, Forge1201BackportSdkContext())
        assertTrue(shadowedOut.refusals.isNotEmpty())
        assertNull(shadowedOut.updatedSource)
    }

    @Test fun `unrelated user MapColor class is left completely untouched`() {
        val file = temp.resolve("Other.java")
        val src = """
            package test;
            import com.example.custom.MapColor;
            public class Other {
                MapColor c = MapColor.RED;
            }
        """.trimIndent()
        val cu = parser.parse(src).result.orElseThrow()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, cu, Forge1201BackportSdkContext())
        assertTrue(out.changes.isEmpty())
        assertTrue(out.refusals.isEmpty())
        assertNull(out.updatedSource)
    }

    @Test fun `any of loot builder rewrites cleanly and refuses shadowed owner`() {
        val file = temp.resolve("Loot.java")
        val src = """
            package test;
            import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
            public class Loot {
                Object make() { return AnyOfCondition.anyOf(); }
            }
        """.trimIndent()
        val cu = parser.parse(src).result.orElseThrow()
        val out = Forge1201LootAndRecipeRewriters.rewrite(file, src, cu)
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("AlternativeLootItemCondition.alternative()" in updated)
        assertFalse("AnyOfCondition" in updated)

        val shadowedSrc = """
            package test;
            import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
            public class Loot {
                static class AnyOfCondition {}
                Object make() { return AnyOfCondition.anyOf(); }
            }
        """.trimIndent()
        val shadowedCu = parser.parse(shadowedSrc).result.orElseThrow()
        val shadowedOut = Forge1201LootAndRecipeRewriters.rewrite(file, shadowedSrc, shadowedCu)
        assertTrue(shadowedOut.refusals.isNotEmpty())
        assertNull(shadowedOut.updatedSource)
    }

    @Test fun `command sendSuccess preserves lazy evaluation and refuses method references and subclasses`() {
        val file = temp.resolve("Cmd.java")
        val src = """
            package test;
            import net.minecraft.commands.CommandSourceStack;
            import net.minecraft.network.chat.Component;
            public class Cmd {
                public static void report(CommandSourceStack source, String text) {
                    source.sendSuccess(() -> Component.literal(text), false);
                }
            }
        """.trimIndent()
        val cu = parser.parse(src).result.orElseThrow()
        val out = Forge1201CommandFeedbackRewriter.rewrite(file, src, cu, allUnitsHaveShadow = false)
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("modporter\$sendSuccess(source, () -> Component.literal(text), false)" in updated)
        assertTrue("final boolean deliver = source.acceptsSuccess();" in updated)
        assertTrue("final boolean inform = broadcast && source.shouldInformAdmins();" in updated)
        assertTrue("if (!deliver && !inform) return;" in updated)
        assertTrue("if (probe.withSuppressedOutput() == probe) return;" in updated)
        // Supplier must be evaluated strictly AFTER both channel and silent checks
        assertTrue(updated.indexOf("if (probe.withSuppressedOutput() == probe) return;") < updated.indexOf("message.get()"))

        // Refuses method reference
        val refSrc = """
            package test;
            import net.minecraft.commands.CommandSourceStack;
            import java.util.function.BiConsumer;
            public class Cmd {
                void bad(CommandSourceStack s) { BiConsumer<?, ?> c = s::sendSuccess; }
            }
        """.trimIndent()
        val refOut = Forge1201CommandFeedbackRewriter.rewrite(file, refSrc, parser.parse(refSrc).result.orElseThrow(), false)
        assertTrue(refOut.refusals.isNotEmpty())
        assertNull(refOut.updatedSource)

        // Refuses project subclass overriding probe slot
        val subOut = Forge1201CommandFeedbackRewriter.rewrite(file, src, cu, allUnitsHaveShadow = true)
        assertTrue(subOut.refusals.isNotEmpty())
        assertNull(subOut.updatedSource)
    }

    @Test fun `resource pass converts any_of preserving order and rejects malformed conditions`() {
        val proj = temp.resolve("res-proj")
        val res = proj.resolve("src/main/resources")
        val lootFile = res.resolve("data/demo/loot_tables/blocks/test.json")
        lootFile.parent.createDirectories()
        lootFile.writeText("""
            {
              "pools": [{
                "entries": [{
                  "type": "minecraft:item",
                  "conditions": [{
                    "condition": "minecraft:any_of",
                    "terms": [
                      {"condition": "minecraft:survives_explosion"},
                      {"condition": "minecraft:inverted", "term": {"condition": "minecraft:survives_explosion"}}
                    ]
                  }]
                }]
              }]
            }
        """.trimIndent())
        val mcmeta = res.resolve("pack.mcmeta")
        mcmeta.writeText("""{"pack":{"description":"d","pack_format":15,"forge:server_data_pack_format":15}}""")
        val fn = res.resolve("data/demo/functions/w.mcfunction")
        fn.parent.createDirectories()
        fn.writeText("weather rain 60s\n")
        val goodRecipe = res.resolve("data/demo/recipes/ok.json")
        goodRecipe.parent.createDirectories()
        goodRecipe.writeText("""{"type":"minecraft:smithing_transform","template":[],"base":{"item":"minecraft:a"},"addition":{"item":"minecraft:b"},"result":{"item":"minecraft:c"}}""")
        val badRecipe = res.resolve("data/demo/recipes/bad.json")
        badRecipe.writeText("""{"type":"minecraft:smithing_transform","template":{"item":"minecraft:netherite_upgrade_smithing_template"},"base":{"item":"minecraft:a"},"addition":{"item":"minecraft:b"},"result":{"item":"minecraft:c"}}""")

        val pass = Forge1201ToForge1192ResourcePass(Forge1201BackportSdkContext())
        val result = pass.apply(proj)
        assertTrue(result.errors.any { "bad.json" in it && "non-empty template" in it })
        assertTrue("\"minecraft:alternative\"" in lootFile.readText())
        assertFalse("any_of" in lootFile.readText())
        assertTrue("\"pack_format\": 9" in mcmeta.readText())
        assertTrue("\"forge:data_pack_format\": 10" in mcmeta.readText())
        assertFalse("forge:server_data_pack_format" in mcmeta.readText())
        assertEquals("weather rain 60\n", fn.readText())
        assertTrue("\"minecraft:smithing\"" in goodRecipe.readText())
        assertFalse("template" in goodRecipe.readText())
    }

    @Test fun `gradle pass pins ForgeGradle 6_0_54 and Forge 1_19_2-43_5_0`() {
        val pass = Forge1201ToForge1192GradleBuildPass(Forge1201BackportSdkContext())
        val build = """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            minecraft {
                mappings channel: 'official', version: '1.20.1'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.20.1-47.4.0'
            }
        """.trimIndent()
        val after = pass.rewriteBuildGradle(build, emptyList(), false)
        assertTrue("id 'net.minecraftforge.gradle' version '6.0.54'" in after)
        assertTrue("mappings channel: 'official', version: '1.19.2'" in after)
        assertTrue("minecraft 'net.minecraftforge:forge:1.19.2-43.5.0'" in after)
        assertFalse("[6.0,6.2)" in after)

        val toml = """
            loaderVersion="[47,)"
            [[dependencies.x]]
            modId="forge"
            versionRange="[47,)"
            [[dependencies.x]]
            modId="minecraft"
            versionRange="[1.20.1,1.21)"
        """.trimIndent()
        val afterToml = pass.rewriteModsToml(toml)
        assertTrue("loaderVersion=\"[43,)\"" in afterToml)
        assertTrue("versionRange=\"[43,)\"" in afterToml)
        assertTrue("versionRange=\"[1.19.2,1.20)\"" in afterToml)
    }

    @Test fun `runtime contracts pass validates pinned ForgeGradle and pack formats`() {
        val proj = temp.resolve("contracts")
        val meta = proj.resolve("src/main/resources/META-INF")
        meta.createDirectories()
        proj.resolve("build.gradle").writeText("plugins { id 'net.minecraftforge.gradle' version '6.0.54' }\ndependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }")
        meta.resolve("mods.toml").writeText("loaderVersion=\"[43,)\"")
        proj.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"x","pack_format":9,"forge:data_pack_format":10}}""")
        val res = Forge1192BackportRuntimeContracts(Forge1201BackportSdkContext()).analyze(proj)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        assertEquals(3, res.acceptedMatches.size)
    }

    @Test fun `item display context rewrites type and static qualifier via FieldAccessExpr`() {
        val file = temp.resolve("Display.java")
        val src = """
            package test;
            import net.minecraft.world.item.ItemDisplayContext;
            public class Display {
                boolean isGui(ItemDisplayContext ctx) { return ctx == ItemDisplayContext.GUI; }
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import net.minecraft.client.renderer.block.model.ItemTransforms;" in updated)
        assertTrue("ItemTransforms.TransformType ctx" in updated)
        assertTrue("ctx == ItemTransforms.TransformType.GUI" in updated)
        assertFalse("ItemDisplayContext" in updated)
    }

    @Test fun `axis rotationDegrees rewrites without requiring org joml Vector3f import and refuses shadow`() {
        val file = temp.resolve("Pose.java")
        val src = """
            package test;
            import com.mojang.math.Axis;
            public class Pose {
                Object rot() { return Axis.YP.rotationDegrees(90.0f); }
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import com.mojang.math.Vector3f;" in updated)
        assertTrue("Vector3f.YP.rotationDegrees(90.0f)" in updated)
        assertFalse("com.mojang.math.Axis" in updated)

        val shadowSrc = """
            package test;
            import com.mojang.math.Axis;
            public class Pose {
                static class Vector3f {}
                Object rot() { return Axis.YP.rotationDegrees(90.0f); }
            }
        """.trimIndent()
        val shadowOut = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(shadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(shadowOut.refusals.isEmpty(), "Unexpected refusals: ${shadowOut.refusals}")
        val shadowUpdated = assertNotNull(shadowOut.updatedSource)
        assertTrue("com.mojang.math.Vector3f.YP.rotationDegrees(90.0f)" in shadowUpdated, shadowUpdated)
        assertFalse("import com.mojang.math.Vector3f;" in shadowUpdated, shadowUpdated)

        val comShadowSrc = """
            package test;
            import com.mojang.math.Axis;
            public class Pose {
                static class Vector3f {}
                Object rot(int com) { return Axis.YP.rotationDegrees(90.0f); }
            }
        """.trimIndent()
        val comShadowOut = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(comShadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(comShadowOut.refusals.isNotEmpty())
        assertNull(comShadowOut.updatedSource)

        val axisShadowSrc = """
            package test;
            import com.mojang.math.Axis;
            public class Pose {
                static class Axis {}
                Object rot() { return Axis.YP.rotationDegrees(90.0f); }
            }
        """.trimIndent()
        val axisShadowOut = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(axisShadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(axisShadowOut.refusals.isNotEmpty())
        assertNull(axisShadowOut.updatedSource)
    }

    @Test fun `static import of renamed type rewrites cleanly`() {
        val file = temp.resolve("StaticColor.java")
        val src = """
            package test;
            import static net.minecraft.world.level.material.MapColor.STONE;
            public class StaticColor {
                Object c = STONE;
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import static net.minecraft.world.level.material.MaterialColor.STONE;" in updated)
        assertFalse("MapColor" in updated)
    }

    @Test fun `sound event and blockpos containing rewrite cleanly and refuse shadows`() {
        val file = temp.resolve("WorldApi.java")
        val src = """
            package test;
            import net.minecraft.core.BlockPos;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            public class WorldApi {
                SoundEvent a(ResourceLocation id) { return SoundEvent.createVariableRangeEvent(id); }
                SoundEvent b(ResourceLocation id, float r) { return SoundEvent.createFixedRangeEvent(id, r); }
                Object c() { return SoundEvent.DIRECT_CODEC; }
                BlockPos d(double x, double y, double z) { return BlockPos.containing(x, y, z); }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("new SoundEvent(id)" in updated)
        assertTrue("new SoundEvent(id, r)" in updated)
        assertTrue("SoundEvent.CODEC" in updated)
        assertTrue("new BlockPos(x, y, z)" in updated)

        val shadowSrc = """
            package test;
            import net.minecraft.core.BlockPos;
            public class WorldApi {
                static class BlockPos {}
                Object d(double x, double y, double z) { return BlockPos.containing(x, y, z); }
            }
        """.trimIndent()
        val shadowOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(shadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(shadowOut.refusals.isNotEmpty())
        assertNull(shadowOut.updatedSource)
    }

    @Test fun `builtInRegistries refuses shadow and unknown member`() {
        val file = temp.resolve("Reg.java")
        val shadowSrc = """
            package test;
            import net.minecraft.core.registries.BuiltInRegistries;
            public class Reg {
                static class BuiltInRegistries {}
                Object x = BuiltInRegistries.ITEM;
            }
        """.trimIndent()
        val shadowOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(shadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(shadowOut.refusals.isNotEmpty())
        assertNull(shadowOut.updatedSource)

        val unknownSrc = """
            package test;
            import net.minecraft.core.registries.BuiltInRegistries;
            public class Reg {
                Object x = BuiltInRegistries.NON_EXISTENT_1201_REG;
            }
        """.trimIndent()
        val unknownOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(unknownSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(unknownOut.refusals.isNotEmpty())
    }

    @Test fun `templated pack mcmeta with unquoted placeholders updates literals cleanly`() {
        val proj = temp.resolve("tpl-res")
        val res = proj.resolve("src/main/resources")
        res.createDirectories()
        val mcmeta = res.resolve("pack.mcmeta")
        mcmeta.writeText(
            """
            {
              "pack": {
                "description": ${'$'}{mod_id} resources,
                "pack_format": 15,
                "forge:server_data_pack_format": 15
              }
            }
            """.trimIndent() + "\n"
        )
        val pass = Forge1201ToForge1192ResourcePass(Forge1201BackportSdkContext())
        val resOut = pass.apply(proj)
        assertTrue(resOut.errors.isEmpty(), "Unexpected errors: ${resOut.errors}")
        val text = mcmeta.readText()
        assertTrue("\"pack_format\": 9" in text)
        assertFalse("forge:server_data_pack_format" in text)
        val contractOut = Forge1192BackportRuntimeContracts(Forge1201BackportSdkContext()).analyze(proj)
        assertTrue(contractOut.errors.isEmpty(), "Unexpected contract errors: ${contractOut.errors}")
    }

    @Test fun `loot any_of preserves term order and rejects malformed condition shapes`() {
        val proj = temp.resolve("loot-malformed")
        val lootDir = proj.resolve("src/main/resources/data/demo/loot_tables/blocks")
        lootDir.createDirectories()
        val bad = lootDir.resolve("bad.json")
        bad.writeText("""{"condition":"minecraft:any_of","terms":[{"condition":"minecraft:survives_explosion"}],"extra":true}""")
        val pass = Forge1201ToForge1192ResourcePass(Forge1201BackportSdkContext())
        val resOut = pass.apply(proj)
        assertTrue(resOut.errors.any { "bad.json" in it && "malformed" in it })
        assertTrue("any_of" in bad.readText())
    }

    @Test fun `gui graphics and button builder lower cleanly to PoseStack and 1_19_2 Button`() {
        val file = temp.resolve("MyScreen.java")
        val src = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.Tooltip;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;
            public class MyScreen extends Screen {
                protected MyScreen() { super(Component.literal("t")); }
                @Override
                protected void init() {
                    Button button = Button.builder(Component.literal("ok"), b -> {})
                        .pos(10, 20).size(80, 20).tooltip(getTip()).build();
                    addRenderableWidget(button);
                }
                @Override
                public void render(GuiGraphics g, int mx, int my, float pt) {
                    renderBackground(g);
                    g.drawCenteredString(font, title, width / 2, 10, 0xFFFFFF);
                    super.render(g, mx, my, pt);
                }
                private Tooltip getTip() { return Tooltip.create(Component.literal("hint")); }
            }
        """.trimIndent()
        val out = Forge1201GuiAndClientRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import com.mojang.blaze3d.vertex.PoseStack;" in updated)
        assertTrue("import net.minecraft.client.gui.GuiComponent;" in updated)
        assertTrue("GuiComponent.drawCenteredString(g, font, title, width / 2, 10, 0xFFFFFF)" in updated)
        assertTrue("new Button(10, 20, 80, 20" in updated)
        assertTrue("modporter\$buttonTooltips.put(button, getTip())" in updated)
        assertFalse("GuiGraphics" in updated)
        assertFalse("Button.builder" in updated)
        assertFalse("net.minecraft.client.gui.components.Tooltip" in updated)
    }

    @Test fun `creative tab event lowers static one-tab-per-item memberships to Item Properties tab`() {
        val file = temp.resolve("ModItems.java")
        val src = """
            package test;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static final RegistryObject<Item> TOOL = ITEMS.register("tool", () -> new Item(propTool()));
                public static final RegistryObject<Item> CORE = ITEMS.register("core", () -> new Item(new Item.Properties()));
                public static final RegistryObject<Item>[] TOOLS = new RegistryObject[] { TOOL };
                private static Item.Properties propTool() { return new Item.Properties(); }
                @SubscribeEvent
                public static void addCreative(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
                        for (RegistryObject<Item> item : TOOLS) { event.accept(item); }
                    } else if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
                        event.accept(CORE);
                    }
                }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import net.minecraft.world.item.CreativeModeTab;" in updated)
        assertTrue(".tab(CreativeModeTab.TAB_TOOLS)" in updated)
        assertTrue(".tab(CreativeModeTab.TAB_MATERIALS)" in updated)
        assertFalse("BuildCreativeModeTabContentsEvent" in updated)
        assertFalse("CreativeModeTabs" in updated)
    }

    @Test fun `translatableWithFallback drops null fallback and lowers dynamic fallback cleanly`() {
        val file = temp.resolve("Lang.java")
        val src = """
            package test;
            import net.minecraft.network.chat.Component;
            public class Lang {
                Object a() { return Component.translatableWithFallback("k.a", null, 1); }
                Object b(String fb) { return Component.translatableWithFallback("k.b", fb); }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("Component.translatable(\"k.a\", 1)" in updated)
        assertTrue("modporter\$translatableWithFallback(\"k.b\", fb)" in updated)
        assertTrue("Language.getInstance().has(key)" in updated)
    }

    @Test fun `datagen PackOutput, RecipeProvider, RecipeCategory, and SimpleCraftingRecipeSerializer rewrite cleanly`() {
        val file = temp.resolve("RecipeGen.java")
        val src = """
            package test;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.FinishedRecipe;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import java.util.function.Consumer;
            public class RecipeGen extends RecipeProvider {
                public RecipeGen(PackOutput out) { super(out); }
                @Override
                protected void buildRecipes(Consumer<FinishedRecipe> c) {
                    ShapedRecipeBuilder.shaped(RecipeCategory.TOOLS, Items.STICK).save(c);
                }
                SimpleCraftingRecipeSerializer<?> ser() { return null; }
            }
        """.trimIndent()
        val out = Forge1201DatagenAndGameplayRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import net.minecraft.data.DataGenerator;" in updated)
        assertTrue("public RecipeGen(DataGenerator out)" in updated)
        assertTrue("protected void buildCraftingRecipes(" in updated)
        assertTrue("ShapedRecipeBuilder.shaped(Items.STICK)" in updated)
        assertTrue("SimpleRecipeSerializer<?>" in updated)
        assertFalse("PackOutput" in updated)
        assertFalse("RecipeCategory" in updated)
        assertFalse("SimpleCraftingRecipeSerializer" in updated)
    }

    @Test fun `custom DeferredRegister CreativeModeTab lowers to native 1_19_2 CreativeModeTab subclass`() {
        val file = temp.resolve("Tabs.java")
        val src = """
            package test;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.RegistryObject;
            public class Tabs {
                public static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, "demo");
                public static final RegistryObject<CreativeModeTab> MAIN = TABS.register("main", () ->
                    CreativeModeTab.builder()
                        .title(Component.translatable("itemGroup.demo"))
                        .withTabsBefore(CreativeModeTabs.COMBAT)
                        .icon(() -> new ItemStack(Items.STONE))
                        .displayItems((params, output) -> {
                            output.accept(Items.STONE);
                        })
                        .build());
                public static void register(IEventBus bus) {
                    TABS.register(bus);
                }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("public static final Modporter\$CreativeTab MAIN = new Modporter\$CreativeTab(\"demo\", \"main\")" in updated, updated)
        assertTrue("makeIcon()" in updated)
        assertTrue("getDisplayName()" in updated)
        assertTrue("fillItemList(" in updated)
        assertTrue("super.fillItemList(modporter\$items);" in updated)
        assertTrue("this.modporter\$runExternalFillers(modporter\$items);" in updated)
        assertTrue("modporter\$acceptTabItem(" in updated)
        assertTrue("modporter\$registerTabs(bus)" in updated)
        assertFalse("Registries.CREATIVE_MODE_TAB" in updated)
        assertFalse("TABS.register(bus)" in updated)
    }

    @Test fun `button subclass lowers DEFAULT_NARRATION, setTooltip, renderWidget, getX, getY, and renderItem`() {
        val file = temp.resolve("IconBtn.java")
        val src = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.Tooltip;
            import net.minecraft.network.chat.Component;
            public class IconBtn extends Button {
                public IconBtn(int x, int y, Component tip, OnPress onPress) {
                    super(x, y, 20, 20, Component.empty(), onPress, DEFAULT_NARRATION);
                    this.setTooltip(Tooltip.create(tip));
                }
                @Override
                public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                    super.renderWidget(g, mx, my, pt);
                    int px = this.getX();
                    int py = this.getY();
                    g.fill(px, py, px + 4, py + 4, 0xFFFFFFFF);
                }
            }
        """.trimIndent()
        val out = Forge1201GuiAndClientRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("public void renderButton(PoseStack g" in updated)
        assertTrue("super.renderButton(g, mx, my, pt)" in updated)
        assertTrue("this.x" in updated && "this.y" in updated)
        assertTrue("this.modporter\$tooltip = tip" in updated)
        assertTrue("GuiComponent.fill(g, px, py" in updated)
        assertFalse("DEFAULT_NARRATION" in updated)
        assertFalse("net.minecraft.client.gui.components.Tooltip" in updated)
    }

    @Test fun `mods toml 46 and jdk21 java home and publisher coords update cleanly`() {
        val pass = Forge1201ToForge1192GradleBuildPass(Forge1201BackportSdkContext())
        val toml = "loaderVersion = \"[46,)\"\nversionRange = \"[46,)\"\nversionRange = \"[1.20.1,1.21)\""
        val afterToml = pass.rewriteModsToml(toml)
        assertTrue("loaderVersion = \"[43,)\"" in afterToml)
        assertTrue("versionRange = \"[43,)\"" in afterToml)
        assertTrue("versionRange = \"[1.19.2,1.20)\"" in afterToml)

        val props = "org.gradle.java.home=C:\\\\Program Files\\\\Java\\\\jdk-21\njei_version=15.2.0.22\nbotania=1.20.1-441-FORGE-SNAPSHOT\n"
        val build = "dependencies { compileOnly fg.deobf(\"mezz.jei:jei-1.20.1-common-api:\${jei_version}\")\n compileOnly fg.deobf(group: \"vazkii.botania\", name: \"Botania\") }"
        val afterProps = pass.rewriteProperties(props, build)
        assertFalse("jdk-21" in afterProps)
        assertTrue("jei_version=11.81.0.1103" in afterProps)
        assertTrue("botania=1.19.2-440.2-FORGE" in afterProps)
    }

    @Test fun `custom recipe drops CraftingBookCategory and unused RegistryAccess and refuses used RegistryAccess`() {
        val file = temp.resolve("MyRecipe.java")
        val src = """
            package test;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.CustomRecipe;
            public class MyRecipe extends CustomRecipe {
                public MyRecipe(ResourceLocation id, CraftingBookCategory cat) { super(id, cat); }
                @Override
                public ItemStack assemble(CraftingContainer inv, RegistryAccess reg) { return ItemStack.EMPTY; }
            }
        """.trimIndent()
        val out = Forge1201DatagenAndGameplayRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("public MyRecipe(ResourceLocation id)" in updated)
        assertTrue("super(id);" in updated)
        assertTrue("public ItemStack assemble(CraftingContainer inv)" in updated)
        assertFalse("CraftingBookCategory" in updated)
        assertFalse("RegistryAccess" in updated)

        val usedSrc = """
            package test;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            public class BadRecipe {
                @Override
                public ItemStack assemble(CraftingContainer inv, RegistryAccess reg) { return reg.toString().isEmpty() ? ItemStack.EMPTY : ItemStack.EMPTY; }
            }
        """.trimIndent()
        val usedOut = Forge1201DatagenAndGameplayRewriters.rewrite(file, parser.parse(usedSrc).result.orElseThrow())
        assertTrue(usedOut.refusals.isNotEmpty())
    }

    @Test fun `crafting recipe removes 1_20_1 category override even with wildcard import`() {
        val file = temp.resolve("FluidRecipe.java")
        val src = """
            package test;
            import net.minecraft.world.item.crafting.*;
            public class FluidRecipe implements CraftingRecipe {
                @Override
                public CraftingBookCategory category() { return CraftingBookCategory.MISC; }
            }
        """.trimIndent()
        val out = Forge1201DatagenAndGameplayRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty())
        val updated = assertNotNull(out.updatedSource)
        assertFalse("CraftingBookCategory" in updated)
        assertFalse("category()" in updated)
    }

    @Test fun `fixed biome chunk generator and proved caller backport cleanly and refuse non-empty override`() {
        val genFile = temp.resolve("EmptyGen.java")
        val genSrc = """
            package test.gen;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.core.Holder;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.level.StructureManager;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.biome.FixedBiomeSource;
            import net.minecraft.world.level.chunk.ChunkAccess;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
            public class EmptyGen extends ChunkGenerator {
                public static final Codec<EmptyGen> CODEC = RecordCodecBuilder.create(instance ->
                    instance.group(Biome.CODEC.fieldOf("biome").forGetter(g -> g.biome)).apply(instance, EmptyGen::new));
                private final Holder<Biome> biome;
                public EmptyGen(Holder<Biome> biome) {
                    super(new FixedBiomeSource(biome));
                    this.biome = biome;
                }
                @Override
                public void createStructures(RegistryAccess a, ChunkGeneratorStructureState s, StructureManager m, ChunkAccess c, StructureTemplateManager t) {}
                @Override
                public void createReferences(WorldGenLevel l, StructureManager m, ChunkAccess c) {}
            }
        """.trimIndent()
        val genCu = parser.parse(genSrc).result.orElseThrow()
        val refusals = mutableListOf<com.modporter.core.pipeline.RuleRefusal>()
        val changes = mutableListOf<com.modporter.core.pipeline.Change>()
        val spec = Forge1201WorldAndGameTestRewriters.rewriteFixedBiomeGenerator(genFile, genCu, refusals, changes)
        assertNotNull(spec)
        assertTrue(refusals.isEmpty(), "Unexpected refusals: $refusals")
        val updatedGen = genCu.toString()
        assertTrue("import net.minecraft.world.level.levelgen.structure.StructureSet;" in updatedGen)
        assertTrue("import net.minecraft.world.level.levelgen.RandomState;" in updatedGen)
        assertTrue("public EmptyGen(Registry<StructureSet> mpStructures, Holder<Biome> biome)" in updatedGen)
        assertTrue("super(mpStructures, Optional.empty(), new FixedBiomeSource(biome));" in updatedGen)
        assertTrue("commonCodec(instance).and(" in updatedGen)
        assertTrue("RandomState s" in updatedGen && "long mpSeed" in updatedGen)
        assertFalse("ChunkGeneratorStructureState" in updatedGen)

        val callerFile = temp.resolve("Caller.java")
        val callerSrc = """
            package test.use;
            import net.minecraft.core.Holder;
            import net.minecraft.core.Registry;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.biome.Biomes;
            import net.minecraft.world.level.dimension.DimensionType;
            import net.minecraft.world.level.dimension.LevelStem;
            import test.gen.EmptyGen;
            public class Caller {
                static LevelStem make(MinecraftServer server, Holder<DimensionType> dt) {
                    Holder<Biome> plains = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY).getHolderOrThrow(Biomes.PLAINS);
                    LevelStem stem = new LevelStem(dt, new EmptyGen(plains));
                    return stem;
                }
            }
        """.trimIndent()
        val callerCu = parser.parse(callerSrc).result.orElseThrow()
        val callerChanged = Forge1201WorldAndGameTestRewriters.rewriteFixedBiomeGeneratorCallers(callerFile, callerCu, spec, changes, refusals)
        assertTrue(callerChanged)
        val updatedCaller = callerCu.toString()
        assertTrue("final var mpAccess = server.registryAccess();" in updatedCaller)
        assertTrue("mpAccess.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), plains" in updatedCaller)

        val badGenCu = parser.parse(genSrc.replace("StructureTemplateManager t) {}", "StructureTemplateManager t) { System.out.println(1); }")).result.orElseThrow()
        val badRefusals = mutableListOf<com.modporter.core.pipeline.RuleRefusal>()
        assertNull(Forge1201WorldAndGameTestRewriters.rewriteFixedBiomeGenerator(genFile, badGenCu, badRefusals, mutableListOf()))
        assertTrue(badRefusals.isNotEmpty())
    }

    @Test fun `worldgen scalars rewrite cleanly, escaping options refused, and spawn cancel refused`() {
        val file = temp.resolve("WorldCalls.java")
        val okSrc = """
            package test;
            import net.minecraft.server.MinecraftServer;
            public class WorldCalls {
                long s(MinecraftServer srv) { return srv.getWorldData().worldGenOptions().seed(); }
            }
        """.trimIndent()
        val okOut = Forge1201WorldAndGameTestRewriters.rewrite(file, parser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty())
        assertTrue("worldGenSettings().seed()" in assertNotNull(okOut.updatedSource))

        val escSrc = """
            package test;
            import net.minecraft.server.MinecraftServer;
            public class WorldCalls {
                Object s(MinecraftServer srv) { return srv.getWorldData().worldGenOptions(); }
            }
        """.trimIndent()
        val escOut = Forge1201WorldAndGameTestRewriters.rewrite(file, parser.parse(escSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(escOut.refusals.any { it.ruleId == Forge1201WorldAndGameTestRewriters.RULE_WORLDGEN_SCALARS })
        assertNull(escOut.updatedSource)

        val spawnSrc = """
            package test;
            import net.minecraftforge.event.entity.living.MobSpawnEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class SpawnHandler {
                @SubscribeEvent
                public static void onSpawn(MobSpawnEvent.FinalizeSpawn event) {
                    event.setSpawnCancelled(true);
                }
            }
        """.trimIndent()
        val spawnOut = Forge1201WorldAndGameTestRewriters.rewrite(file, parser.parse(spawnSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(spawnOut.refusals.any { it.ruleId == Forge1201WorldAndGameTestRewriters.RULE_SPAWN_CANCELLATION })
        assertNull(spawnOut.updatedSource)
    }

    @Test fun `gametest survival player and 3-arg ServerPlayer lower cleanly`() {
        val file = temp.resolve("MyGameTests.java")
        val src = """
            package test;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.gametest.framework.GameTestHelper;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.entity.player.Player;
            import net.minecraftforge.gametest.GameTestHolder;
            @GameTestHolder("demo")
            public class MyGameTests {
                void t(GameTestHelper helper, MinecraftServer srv, ServerLevel lvl, GameProfile gp) {
                    Player p = helper.makeMockSurvivalPlayer();
                    ServerPlayer sp = new ServerPlayer(srv, lvl, gp);
                }
            }
        """.trimIndent()
        val out = Forge1201WorldAndGameTestRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("modporter\$survivalActor(helper)" in updated)
        assertTrue("public boolean isCreative()" in updated && "public boolean isSpectator()" in updated)
        assertTrue("new ServerPlayer(srv, lvl, gp, null)" in updated)
    }

    @Test fun `gui graphics blit supports 6, 10, and 11 arg overloads and rejects unsupported arity`() {
        val file = temp.resolve("Overlay.java")
        val src = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.resources.ResourceLocation;
            public class Overlay {
                void draw(GuiGraphics g, ResourceLocation tex, TextureAtlasSprite sprite) {
                    g.blit(0, 0, 0, 16, 16, sprite);
                    g.blit(0, 0, 0, 16, 16, sprite, 1f, 0.5f, 0.5f, 1f);
                    g.blit(tex, 0, 0, 16, 16, 0f, 0f, 16, 16, 128, 32);
                }
            }
        """.trimIndent()
        val out = Forge1201GuiAndClientRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("GuiComponent.blit(g, 0, 0, 0, 16, 16, sprite);" in updated)
        assertTrue("RenderSystem.setShaderColor(1f, 0.5f, 0.5f, 1f);" in updated)
        assertTrue("RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);" in updated)
        assertTrue("RenderSystem.setShaderTexture(0, tex);" in updated)
        assertTrue("GuiComponent.blit(g, 0, 0, 16, 16, 0f, 0f, 16, 16, 128, 32);" in updated)
    }

    @Test fun `wildcard item import still lowers custom DeferredRegister CreativeModeTab`() {
        val file = temp.resolve("WildcardTabs.java")
        val src = """
            package test;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.*;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.RegistryObject;
            public class WildcardTabs {
                public static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, "demo");
                public static final RegistryObject<CreativeModeTab> TAB = TABS.register("main", () -> CreativeModeTab.builder().icon(() -> new ItemStack(Items.STONE)).build());
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("public static final Modporter\$CreativeTab TAB = new Modporter\$CreativeTab(\"demo\", \"main\")" in updated, updated)
        assertFalse("Registries.CREATIVE_MODE_TAB" in updated)
    }

    @Test fun `block state material-backed predicates lower with tall-flower canBeReplaced guard and preserve 1-arg overloads`() {
        val srcRoot = temp.resolve("state-src")
        val stub = srcRoot.resolve("net/minecraft/world/level/block/state/BlockState.java")
        stub.parent.createDirectories()
        stub.writeText(
            """
                package net.minecraft.world.level.block.state;
                public class BlockState {
                    public boolean isSolid() { return true; }
                    public boolean liquid() { return false; }
                    public boolean blocksMotion() { return true; }
                    public boolean ignitedByLava() { return false; }
                    public boolean canBeReplaced() { return false; }
                    public boolean canBeReplaced(Object ctx) { return false; }
                }
            """.trimIndent(),
        )
        val typedParser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(
                    com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
                        com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
                        com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(srcRoot),
                    )
                ))
        )
        val file = temp.resolve("StateCheck.java")
        val src = """
            package test;
            import net.minecraft.world.level.block.state.BlockState;
            public class StateCheck {
                static class Unrelated { boolean isSolid() { return true; } }
                boolean check(BlockState s, Object ctx, Unrelated u) {
                    return s.isSolid() || s.liquid() || s.blocksMotion() || s.ignitedByLava()
                        || s.canBeReplaced() || s.canBeReplaced(ctx) || u.isSolid();
                }
            }
        """.trimIndent()
        val cu = typedParser.parse(src).result.orElseThrow()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(file, cu, Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("s.getMaterial().isSolid()" in updated, updated)
        assertTrue("s.getMaterial().isLiquid()" in updated, updated)
        assertTrue("s.getMaterial().blocksMotion()" in updated, updated)
        assertTrue("s.getMaterial().isFlammable()" in updated, updated)
        assertTrue("modporter\$canBeReplaced(s)" in updated, updated)
        assertTrue("Blocks.LILAC" in updated && "Blocks.PEONY" in updated && "Blocks.ROSE_BUSH" in updated && "Blocks.SUNFLOWER" in updated, updated)
        assertTrue("s.canBeReplaced(ctx)" in updated, updated)
        assertTrue("u.isSolid()" in updated, updated)
        val wOut = Forge1201WorldAndGameTestRewriters.rewrite(file, typedParser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(wOut.refusals.isEmpty(), "Unexpected boundary refusals: ${wOut.refusals}")
    }

    @Test fun `unbraced if blit wraps cleanly and wildcard DeferredRegister forEach creative tab lowers`() {
        val blitFile = temp.resolve("UnbracedBlit.java")
        val blitSrc = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.resources.ResourceLocation;
            public class UnbracedBlit {
                void draw(GuiGraphics g, ResourceLocation tex, boolean ok) {
                    if (ok)
                        g.blit(tex, 0, 0, 16, 16, 0f, 0f, 16, 16, 128, 32);
                }
            }
        """.trimIndent()
        val blitOut = Forge1201GuiAndClientRewriters.rewrite(blitFile, parser.parse(blitSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(blitOut.refusals.isEmpty(), "Unexpected refusals: ${blitOut.refusals}")
        val blitUpdated = assertNotNull(blitOut.updatedSource)
        assertTrue("RenderSystem.setShaderTexture(0, tex);" in blitUpdated)
        assertTrue("GuiComponent.blit(g, 0, 0, 16, 16, 0f, 0f, 16, 16, 128, 32);" in blitUpdated)

        val tabFile = temp.resolve("BucketTabs.java")
        val tabSrc = """
            package test;
            import net.minecraft.world.item.*;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class BucketTabs {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static final RegistryObject<Item> B = ITEMS.register("b", () -> new BucketItem(null, new Item.Properties().craftRemainder(Items.BUCKET)));
                @SubscribeEvent
                public static void add(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
                        ITEMS.getEntries().forEach(entry -> event.accept(entry.get()));
                    }
                }
            }
        """.trimIndent()
        val tabOut = Forge1201BlockAndItemRewriters.rewrite(tabFile, parser.parse(tabSrc).result.orElseThrow())
        assertTrue(tabOut.refusals.isEmpty(), "Unexpected refusals: ${tabOut.refusals}")
        val tabUpdated = assertNotNull(tabOut.updatedSource)
        assertTrue(".craftRemainder(Items.BUCKET).tab(CreativeModeTab.TAB_MATERIALS)" in tabUpdated, tabUpdated)
        assertFalse("BuildCreativeModeTabContentsEvent" in tabUpdated)
    }

    @Test fun `mixin annotation JVM descriptors lower JOML types while plain strings stay untouched`() {
        val mixinFile = temp.resolve("SkyMixin.java")
        val mixinSrc = """
            package test;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Object.class)
            public class SkyMixin {
                @Inject(method = "renderSky(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;F)V", at = @At("TAIL"))
                public void renderSky(Matrix4f projection, CallbackInfo ci) {}
                String note() { return "Lorg/joml/Matrix4f;"; }
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(mixinFile, parser.parse(mixinSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("method = \"renderSky(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/math/Matrix4f;F)V\"" in updated, updated)
        assertTrue("return \"Lorg/joml/Matrix4f;\";" in updated, updated)

        val plainFile = temp.resolve("PlainStrings.java")
        val plainSrc = """
            package test;
            public class PlainStrings {
                String desc() { return "Lorg/joml/Matrix4f;"; }
            }
        """.trimIndent()
        val plainOut = Forge1201TypeAndMemberRewriters.rewrite(plainFile, parser.parse(plainSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertNull(plainOut.updatedSource)
        assertTrue(plainOut.refusals.isEmpty())
    }

    @Test fun `dead unused CreativeModeTabs import is removed while referenced import is kept`() {
        val deadFile = temp.resolve("DeadTabImport.java")
        val deadSrc = """
            package test;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            public class DeadTabImport extends Item {
                public DeadTabImport() { super(new Item.Properties()); }
            }
        """.trimIndent()
        val deadOut = Forge1201BlockAndItemRewriters.rewrite(deadFile, parser.parse(deadSrc).result.orElseThrow())
        assertTrue(deadOut.refusals.isEmpty())
        assertFalse("CreativeModeTabs" in assertNotNull(deadOut.updatedSource))

        val usedFile = temp.resolve("UsedTabImport.java")
        val usedSrc = """
            package test;
            import net.minecraft.world.item.CreativeModeTabs;
            public class UsedTabImport {
                Object ref() { return CreativeModeTabs.INGREDIENTS; }
            }
        """.trimIndent()
        val usedOut = Forge1201BlockAndItemRewriters.rewrite(usedFile, parser.parse(usedSrc).result.orElseThrow())
        assertNull(usedOut.updatedSource)
    }

    @Test fun `nested static holder with static block and shared Supplier lowers cleanly and refuses conflicting tabs`() {
        val okFile = temp.resolve("NestedTabs.java")
        val okSrc = """
            package test;
            import java.util.function.Supplier;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class NestedTabs {
                public static final class Items {
                    private static final DeferredRegister<Item> R = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                    public static final RegistryObject<Item> WHEEL, CART_A, CART_B;
                    static {
                        WHEEL = R.register("wheel", () -> new Item(new Item.Properties()));
                        final Supplier<Item> cart = () -> new Item(new Item.Properties().stacksTo(1));
                        CART_A = R.register("cart_a", cart);
                        CART_B = R.register("cart_b", cart);
                    }
                }
                public NestedTabs(IEventBus modBus) {
                    modBus.addListener(NestedTabs::addTabs);
                }
                private static void addTabs(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
                        event.accept(Items.WHEEL);
                    } else if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
                        event.accept(Items.CART_A);
                        event.accept(Items.CART_B);
                    }
                }
            }
        """.trimIndent()
        val okOut = Forge1201BlockAndItemRewriters.rewrite(okFile, parser.parse(okSrc).result.orElseThrow())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val okUpdated = assertNotNull(okOut.updatedSource)
        assertTrue("new Item.Properties().tab(CreativeModeTab.TAB_MATERIALS)" in okUpdated, okUpdated)
        assertTrue("new Item.Properties().stacksTo(1).tab(CreativeModeTab.TAB_DECORATIONS)" in okUpdated, okUpdated)
        assertFalse("addTabs" in okUpdated, okUpdated)
        assertFalse("addListener" in okUpdated, okUpdated)
        assertFalse("BuildCreativeModeTabContentsEvent" in okUpdated, okUpdated)
        assertFalse("CreativeModeTabs" in okUpdated, okUpdated)

        val conflictSrc = okSrc.replace(
            "event.accept(Items.CART_A);\n            event.accept(Items.CART_B);",
            "event.accept(Items.CART_A);\n        } else if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {\n            event.accept(Items.CART_B);",
        )
        assertTrue(conflictSrc != okSrc)
        val conflictOut = Forge1201BlockAndItemRewriters.rewrite(okFile, parser.parse(conflictSrc).result.orElseThrow())
        assertTrue(conflictOut.refusals.any { it.ruleId == Forge1201BlockAndItemRewriters.RULE_CREATIVE_TAB_EVENT })
        assertNull(conflictOut.updatedSource)
    }

    @Test fun `block properties of() lowers to exact 8-arg Material and refuses instrument()`() {
        val file = temp.resolve("MyBlock.java")
        val okSrc = """
            package test;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.SoundType;
            import net.minecraft.world.level.material.MapColor;
            public class MyBlock extends Block {
                private static final Properties P = Properties.of().mapColor(MapColor.NONE).strength(5F).sound(SoundType.GLASS).noOcclusion();
                public MyBlock() { super(P); }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("new Material(MaterialColor.NONE, false, true, true, false, false, false, PushReaction.NORMAL)" in updated, updated)
        assertTrue(".noOcclusion()" in updated, updated)
        assertFalse(".mapColor(" in updated, updated)

        val badSrc = okSrc.replace(".noOcclusion()", ".instrument(NoteBlockInstrument.HARP)")
        val badOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(badOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_BLOCK_PROPERTIES })
    }

    @Test fun `quaternion rotationXYZ and Axis rotation lower cleanly`() {
        val file = temp.resolve("Rot.java")
        val src = """
            package test;
            import com.mojang.math.Axis;
            import org.joml.Quaternionf;
            public class Rot {
                Object a() { return Axis.YP.rotation(1.5F); }
                Object b() { return new Quaternionf().rotationXYZ(0f, 1f, 2f); }
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("Vector3f.YP.rotation(1.5F)" in updated, updated)
        assertTrue("new Quaternion(0f, 1f, 2f, false)" in updated, updated)
        assertFalse("com.mojang.math.Axis" in updated, updated)
    }

    @Test fun `entity level, setMaxUpStep, getAddEntityPacket, positionRider, and DamageSource rules apply with fail-closed negatives`() {
        val dir = temp.resolve("entity-src")
        Files.createDirectories(dir.resolve("net/minecraft/world/entity"))
        Files.createDirectories(dir.resolve("net/minecraft/world/damagesource"))
        Files.writeString(dir.resolve("net/minecraft/world/entity/Entity.java"), "package net.minecraft.world.entity; public class Entity { public static class MoveFunction {} public Object level() { return null; } public void setMaxUpStep(float v) {} protected void positionRider(Entity p, MoveFunction f) {} }")
        Files.writeString(dir.resolve("net/minecraft/world/damagesource/DamageSource.java"), "package net.minecraft.world.damagesource; public class DamageSource { public boolean is(Object k) { return false; } public boolean isIndirect() { return false; } }")
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(dir),
        )
        val p = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver)))
        val src = """
            package test;
            import net.minecraft.network.protocol.Packet;
            import net.minecraft.network.protocol.game.ClientGamePacketListener;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.damagesource.DamageTypes;
            import net.minecraft.world.entity.Entity;
            public class Cart extends Entity {
                Cart() { this.setMaxUpStep(1.2F); }
                Object lvl() { return this.level(); }
                @Override public Packet<ClientGamePacketListener> getAddEntityPacket() { return null; }
                @Override protected void positionRider(Entity passenger, Entity.MoveFunction mf) { super.positionRider(passenger, mf); }
                boolean hurt(DamageSource source) { return source.is(DamageTypes.CACTUS) || source.isIndirect(); }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("Cart.java"), p.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("this.maxUpStep = 1.2F;" in updated, updated)
        assertTrue("return this.level;" in updated, updated)
        assertTrue("Packet<?> getAddEntityPacket()" in updated, updated)
        assertTrue("public void positionRider(Entity passenger)" in updated, updated)
        assertTrue("super.positionRider(passenger);" in updated, updated)
        assertTrue("(source == DamageSource.CACTUS)" in updated, updated)
        assertTrue("(source.getEntity() != source.getDirectEntity())" in updated, updated)
        assertFalse("DamageTypes" in updated, updated)

        val badSrc = src
            .replace("super.positionRider(passenger, mf);", "Object x = mf;")
            .replace("DamageTypes.CACTUS", "DamageTypes.CUSTOM_UNKNOWN")
        val badOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("Cart.java"), p.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(badOut.refusals.count { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_ENTITY_LEVEL } >= 2, "${badOut.refusals}")
    }

    @Test fun `client GUI blit 7-arg, fillGradient, widget setY, sprite, HumanoidArmorLayer, and renderStatic lower cleanly`() {
        val dir = temp.resolve("client-src")
        Files.createDirectories(dir.resolve("net/minecraft/client/gui/screens"))
        Files.createDirectories(dir.resolve("net/minecraft/client/gui/components"))
        Files.createDirectories(dir.resolve("net/minecraft/client/renderer/texture"))
        Files.createDirectories(dir.resolve("net/minecraft/client/renderer/entity"))
        Files.writeString(dir.resolve("net/minecraft/client/gui/screens/Screen.java"), "package net.minecraft.client.gui.screens; public class Screen {}")
        Files.writeString(dir.resolve("net/minecraft/client/gui/components/AbstractWidget.java"), "package net.minecraft.client.gui.components; public class AbstractWidget { public void setY(int y) {} }")
        Files.writeString(dir.resolve("net/minecraft/client/renderer/texture/TextureAtlasSprite.java"), "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite { public Object contents() { return null; } public Object atlasLocation() { return null; } }")
        Files.writeString(dir.resolve("net/minecraft/client/renderer/entity/ItemRenderer.java"), "package net.minecraft.client.renderer.entity; public class ItemRenderer { public void renderStatic(Object a, Object b, int c, int d, Object e, Object f, Object g, int h) {} }")
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(dir),
        )
        val p = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver)))
        val src = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.resources.ResourceLocation;
            public class MyScreen extends Screen {
                void draw(GuiGraphics g, ResourceLocation tex, AbstractWidget w, TextureAtlasSprite sp, ItemRenderer ir) {
                    g.blit(tex, 1, 2, 3, 4, 5, 6);
                    g.fillGradient(0, 0, 10, 10, 1, 2);
                    w.setY(20);
                    int ww = sp.contents().width();
                    Object loc = sp.atlasLocation();
                    Object layer = new HumanoidArmorLayer<>(null, null, null, null);
                    ir.renderStatic(null, null, 0, 0, null, null, null, 0);
                }
            }
        """.trimIndent()
        val out = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("MyScreen.java"), p.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("this.blit(g, 1, 2, 3, 4, 5, 6);" in updated, updated)
        assertTrue("this.fillGradient(g, 0, 0, 10, 10, 1, 2);" in updated, updated)
        assertTrue("w.y = 20;" in updated, updated)
        assertTrue("sp.getWidth()" in updated, updated)
        assertTrue("sp.atlas().location()" in updated, updated)
        assertTrue("new HumanoidArmorLayer<>(null, null, null)" in updated, updated)
        assertTrue("ir.renderStatic(null, null, 0, 0, null, null, 0)" in updated, updated)
    }

    @Test fun `cross-file addListener targeting lowered creative tab subscriber is removed`() {
        val project = temp.resolve("cross-tab")
        val srcDir = project.resolve("src/main/java/demo")
        Files.createDirectories(srcDir)
        Files.writeString(
            srcDir.resolve("DemoItems.java"),
            """
                package demo;
                import net.minecraft.world.item.CreativeModeTabs;
                import net.minecraft.world.item.Item;
                import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
                import net.minecraftforge.registries.DeferredRegister;
                import net.minecraftforge.registries.ForgeRegistries;
                import net.minecraftforge.registries.RegistryObject;
                public class DemoItems {
                    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                    public static final RegistryObject<Item> A = ITEMS.register("a", () -> new Item(new Item.Properties()));
                    public static void addCreativeTabContents(BuildCreativeModeTabContentsEvent event) {
                        if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
                            event.accept(A);
                        }
                    }
                }
            """.trimIndent(),
        )
        Files.writeString(
            srcDir.resolve("DemoMod.java"),
            """
                package demo;
                import net.minecraftforge.eventbus.api.IEventBus;
                public class DemoMod {
                    public DemoMod(IEventBus bus) {
                        bus.addListener(demo.DemoItems::addCreativeTabContents);
                    }
                }
            """.trimIndent(),
        )
        val srcJar = temp.resolve("src-sdk.jar")
        val dstJar = temp.resolve("dst-sdk.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/src.txt")); jos.write("src".toByteArray()); jos.closeEntry()
        }
        java.util.jar.JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/dst.txt")); jos.write("dst".toByteArray()); jos.closeEntry()
        }
        fun sha256(p: Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return md.digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        }
        val lockFile = temp.resolve("sdk-lock.json")
        Files.writeString(
            lockFile,
            """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.20.1-to-forge-1.19.2",
                  "source": { "path": "src-sdk.jar", "sha256": "${sha256(srcJar)}" },
                  "target": { "path": "dst-sdk.jar", "sha256": "${sha256(dstJar)}" },
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
            """.trimIndent(),
        )
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        val sdkPair = SdkPair.resolve(lockFile, MigrationEngine.context(plan, allowExperimental = true))
        val sdkCtx = Forge1201BackportSdkContext(sdkPair = sdkPair)
        val result = Forge1201ToForge1192TypedApiPass(sdkCtx).apply(project)
        assertTrue(result.refusals.isEmpty(), "Unexpected refusals: ${result.refusals}")
        val modText = Files.readString(srcDir.resolve("DemoMod.java"))
        assertFalse("addCreativeTabContents" in modText, modText)
        assertFalse("addListener" in modText, modText)
        val itemsText = Files.readString(srcDir.resolve("DemoItems.java"))
        assertTrue("CreativeModeTab.TAB_REDSTONE" in itemsText, itemsText)
    }

    @Test fun `wildcard block import properties, nested setY(getY()), and ClientboundSetEntityDataPacket lower cleanly`() {
        val bpFile = temp.resolve("WildBlock.java")
        val bpSrc = """
            package test;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.material.MapColor;
            public class WildBlock {
                static final Object P = Properties.of().mapColor(MapColor.NONE).noOcclusion();
            }
        """.trimIndent()
        val bpOut = Forge1201EntityWorldBlockRewriters.rewrite(bpFile, parser.parse(bpSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(bpOut.refusals.isEmpty())
        assertTrue("new Material(MaterialColor.NONE, false, true, true, false, false, false, PushReaction.NORMAL)" in assertNotNull(bpOut.updatedSource))

        val pktFile = temp.resolve("DataPkt.java")
        val pktSrc = """
            package test;
            import java.util.List;
            import java.util.Objects;
            import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
            public class DataPkt {
                Object make(int id, Object entityData) {
                    return new ClientboundSetEntityDataPacket(id, Objects.requireNonNullElse(entityData.packDirty(), List.of()));
                }
            }
        """.trimIndent()
        val pktOut = Forge1201EntityWorldBlockRewriters.rewrite(pktFile, parser.parse(pktSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(pktOut.refusals.isEmpty())
        assertTrue("new ClientboundSetEntityDataPacket(id, entityData, false)" in assertNotNull(pktOut.updatedSource))

        val dir = temp.resolve("gui-nested")
        Files.createDirectories(dir.resolve("net/minecraft/client/gui/components"))
        Files.writeString(dir.resolve("net/minecraft/client/gui/components/AbstractWidget.java"), "package net.minecraft.client.gui.components; public class AbstractWidget { public int getY() { return 0; } public void setY(int y) {} }")
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(dir),
        )
        val p = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver)))
        val guiSrc = """
            package test;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractWidget;
            public class NestedWidget {
                void shift(AbstractWidget button, int d) {
                    button.setY(button.getY() + d);
                }
            }
        """.trimIndent()
        val guiOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("NestedWidget.java"), p.parse(guiSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(guiOut.refusals.isEmpty())
        assertTrue("button.y = button.y + d;" in assertNotNull(guiOut.updatedSource))
    }

    @Test fun `shared Properties helpers patch once without duplicating tab calls on call sites`() {
        val file = temp.resolve("SharedPropTabs.java")
        val src = """
            package test;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class SharedPropTabs {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public static final RegistryObject<Item> WAND_A = ITEMS.register("wand_a", () -> new Item(propWand()));
                public static final RegistryObject<Item> WAND_B = ITEMS.register("wand_b", () -> new Item(propWand()));
                public static final RegistryObject<Item> WAND_C = ITEMS.register("wand_c", () -> new Item(propWand()));
                public static final RegistryObject<Item> WAND_D = ITEMS.register("wand_d", () -> new Item(propWand()));
                public static final RegistryObject<Item> CORE_A = ITEMS.register("core_a", () -> new Item(propUpgrade()));
                public static final RegistryObject<Item> CORE_B = ITEMS.register("core_b", () -> new Item(propUpgrade()));
                public static final RegistryObject<Item>[] WANDS = new RegistryObject[] { WAND_A, WAND_B, WAND_C, WAND_D };
                public static final RegistryObject<Item>[] CORES = new RegistryObject[] { CORE_A, CORE_B };
                public static Item.Properties propWand() { return new Item.Properties(); }
                private static Item.Properties propUpgrade() { return new Item.Properties().stacksTo(1); }
                @SubscribeEvent
                public static void addCreative(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
                        for (RegistryObject<Item> s : WANDS) { event.accept(s); }
                    } else if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
                        for (RegistryObject<Item> s : CORES) { event.accept(s); }
                    }
                }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(file, parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("return new Item.Properties().tab(CreativeModeTab.TAB_TOOLS);" in updated, updated)
        assertTrue("return new Item.Properties().stacksTo(1).tab(CreativeModeTab.TAB_MATERIALS);" in updated, updated)
        assertFalse("propWand().tab(" in updated, "Call sites must not duplicate .tab() on propWand():\n$updated")
        assertFalse("propUpgrade().tab(" in updated, "Call sites must not duplicate .tab() on propUpgrade():\n$updated")
        assertEquals(2, Regex("""\.tab\(""").findAll(updated).count(), updated)
    }

    @Test fun `non-trivial Registry and BuiltInRegistries renames map cleanly and missing 1_19_2 constants refuse`() {
        val sdkSrcDir = temp.resolve("reg-sdk-src")
        val sdkClsDir = temp.resolve("reg-sdk-cls")
        val regDir = sdkSrcDir.resolve("net/minecraft/core")
        Files.createDirectories(regDir)
        Files.createDirectories(sdkClsDir)
        val regJava = regDir.resolve("Registry.java")
        Files.writeString(
            regJava,
            """
                package net.minecraft.core;
                public class Registry {
                    public static final Object NOISE_GENERATOR_SETTINGS_REGISTRY = new Object();
                    public static final Object PLACEMENT_MODIFIERS = new Object();
                }
            """.trimIndent(),
        )
        val javac = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        val rc = javac.run(null, null, null, "-d", sdkClsDir.toString(), regJava.toString())
        assertEquals(0, rc)
        val srcJar = temp.resolve("reg-src-sdk.jar")
        val dstJar = temp.resolve("reg-dst-sdk.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/src.txt")); jos.write("src".toByteArray()); jos.closeEntry()
        }
        java.util.jar.JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/core/Registry.class"))
            jos.write(Files.readAllBytes(sdkClsDir.resolve("net/minecraft/core/Registry.class")))
            jos.closeEntry()
        }
        fun sha256(p: Path): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        val lockFile = temp.resolve("reg-sdk-lock.json")
        Files.writeString(
            lockFile,
            """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.20.1-to-forge-1.19.2",
                  "source": { "path": "reg-src-sdk.jar", "sha256": "${sha256(srcJar)}" },
                  "target": { "path": "reg-dst-sdk.jar", "sha256": "${sha256(dstJar)}" },
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
            """.trimIndent(),
        )
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        val sdkCtx = Forge1201BackportSdkContext(sdkPair = SdkPair.resolve(lockFile, MigrationEngine.context(plan, allowExperimental = true)))

        val okSrc = """
            package test;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.core.registries.Registries;
            public class RegOk {
                Object a = Registries.NOISE_SETTINGS;
                Object b = BuiltInRegistries.PLACEMENT_MODIFIER_TYPE;
            }
        """.trimIndent()
        val okOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("RegOk.java"), parser.parse(okSrc).result.orElseThrow(), sdkCtx)
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val okUpdated = assertNotNull(okOut.updatedSource)
        assertTrue("Registry.NOISE_GENERATOR_SETTINGS_REGISTRY" in okUpdated, okUpdated)
        assertTrue("Registry.PLACEMENT_MODIFIERS" in okUpdated, okUpdated)
        assertFalse("net.minecraft.core.registries." in okUpdated, okUpdated)

        val badSrc = """
            package test;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.core.registries.Registries;
            public class RegBad {
                Object a = Registries.DAMAGE_TYPE;
                Object b = BuiltInRegistries.CREATIVE_MODE_TAB;
            }
        """.trimIndent()
        val badOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("RegBad.java"), parser.parse(badSrc).result.orElseThrow(), sdkCtx)
        assertNull(badOut.updatedSource)
        assertEquals(2, badOut.refusals.count { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_REGISTRY_OWNER }, "${badOut.refusals}")
    }

    @Test fun `TransientCraftingContainer lowers to CraftingContainer and refuses 4-arg ctor and getItems`() {
        val okSrc = """
            package test;
            import net.minecraft.world.inventory.TransientCraftingContainer;
            public class WrapGrid extends TransientCraftingContainer {
                public WrapGrid() { super(null, 0, 0); }
            }
        """.trimIndent()
        val okOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("WrapGrid.java"), parser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val okUpdated = assertNotNull(okOut.updatedSource)
        assertTrue("import net.minecraft.world.inventory.CraftingContainer;" in okUpdated, okUpdated)
        assertTrue("extends CraftingContainer" in okUpdated, okUpdated)
        assertFalse("TransientCraftingContainer" in okUpdated, okUpdated)

        val fourArgSrc = okSrc.replace("super(null, 0, 0);", "super(null, 3, 3, null);")
        val fourArgOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("WrapGrid4.java"), parser.parse(fourArgSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertNull(fourArgOut.updatedSource)
        assertTrue(fourArgOut.refusals.any { it.ruleId == Forge1201TypeAndMemberRewriters.RULE_CLASS_RENAME }, "${fourArgOut.refusals}")

        val getItemsSrc = """
            package test;
            import net.minecraft.world.inventory.TransientCraftingContainer;
            public class WrapGridItems extends TransientCraftingContainer {
                public WrapGridItems() { super(null, 3, 3); }
                Object items() { return this.getItems(); }
            }
        """.trimIndent()
        val getItemsOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("WrapGridItems.java"), parser.parse(getItemsSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertNull(getItemsOut.updatedSource)
        assertTrue(getItemsOut.refusals.any { it.ruleId == Forge1201TypeAndMemberRewriters.RULE_CLASS_RENAME }, "${getItemsOut.refusals}")
    }

    @Test fun `Recipe assemble and getResultItem drop RegistryAccess and refuse used override param`() {
        val dir = temp.resolve("recipe-src")
        Files.createDirectories(dir.resolve("net/minecraft/world/item/crafting"))
        Files.createDirectories(dir.resolve("net/minecraft/core"))
        Files.writeString(dir.resolve("net/minecraft/core/RegistryAccess.java"), "package net.minecraft.core; public interface RegistryAccess {}")
        Files.writeString(
            dir.resolve("net/minecraft/world/item/crafting/Recipe.java"),
            "package net.minecraft.world.item.crafting; import net.minecraft.core.RegistryAccess; public interface Recipe<C> { Object assemble(C c, RegistryAccess a); Object getResultItem(RegistryAccess a); }",
        )
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(dir),
        )
        val p = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver)))
        val okSrc = """
            package test;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.item.crafting.Recipe;
            public class MyRecipe implements Recipe<Object> {
                Object call(Recipe<Object> r, Object inv, RegistryAccess access) {
                    return r.assemble(inv, access) != null ? r.getResultItem(access) : null;
                }
                @Override public Object assemble(Object inv, RegistryAccess access) { return inv; }
                @Override public Object getResultItem(RegistryAccess access) { return null; }
            }
        """.trimIndent()
        val okOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("MyRecipe.java"), p.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val okUpdated = assertNotNull(okOut.updatedSource)
        assertTrue("r.assemble(inv)" in okUpdated, okUpdated)
        assertTrue("r.getResultItem()" in okUpdated, okUpdated)
        assertTrue("public Object assemble(Object inv)" in okUpdated, okUpdated)
        assertTrue("public Object getResultItem()" in okUpdated, okUpdated)

        val badSrc = okSrc.replace("return inv;", "return access;")
        val badOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("MyRecipeBad.java"), p.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(badOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_RECIPE_SIGNATURE }, "${badOut.refusals}")
    }

    @Test fun `ItemStack isSameItem rewrites to is(getItem()) preserving precedence`() {
        val src = """
            package test;
            import net.minecraft.world.item.ItemStack;
            public class SameCheck {
                boolean eq(ItemStack a, ItemStack b, boolean cond) {
                    return ItemStack.isSameItem(a, b) && ItemStack.isSameItem(cond ? a : b, b);
                }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("SameCheck.java"), parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("a.is(b.getItem())" in updated, updated)
        assertTrue("(cond ? a : b).is(b.getItem())" in updated, updated)
        assertFalse("isSameItem" in updated, updated)
    }

    @Test fun `cross-mod BuildCreativeModeTabContentsEvent lowers to InterModComms and getDisplayItems lowers`() {
        val src = """
            package test;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraft.world.item.CreativeModeTab;
            public class AddonMod {
                public AddonMod(IEventBus bus) {
                    bus.addListener(this::addCreative);
                }
                private void addCreative(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() != OtherTabs.TAB.getKey()) return;
                    event.accept(OtherItems.THING.get());
                }
                Object items(CreativeModeTab tab) {
                    return tab.getDisplayItems();
                }
            }
        """.trimIndent()
        val out = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("AddonMod.java"), parser.parse(src).result.orElseThrow())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("Modporter\$CreativeTabEvent event" in updated, updated)
        assertTrue("InterModEnqueueEvent" in updated, updated)
        assertTrue("modporter:creative_tab_contents" in updated, updated)
        assertFalse("BuildCreativeModeTabContentsEvent" in updated, updated)

        // Dynamic handler referencing vanilla CreativeModeTabs must remain refused
        val badVanilla = src.replace("OtherTabs.TAB.getKey()", "CreativeModeTabs.COMBAT")
            .replace("import net.minecraft.world.item.CreativeModeTab;", "import net.minecraft.world.item.CreativeModeTab;\nimport net.minecraft.world.item.CreativeModeTabs;")
        val badOut = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("BadAddon.java"), parser.parse(badVanilla).result.orElseThrow())
        assertTrue(badOut.refusals.any { it.ruleId == Forge1201BlockAndItemRewriters.RULE_CREATIVE_TAB_EVENT }, "${badOut.refusals}")
    }

    @Test fun `gradle pass rewrites mod_version 1_20_1 and Properties noCollission sets solid false`() {
        val pass = Forge1201ToForge1192GradleBuildPass(Forge1201BackportSdkContext())
        assertEquals("mod_version=1.19.2-4.2.0", pass.rewriteProperties("mod_version=1.20.1-4.2.0"))
        assertEquals("mod_version=1.0.10-1.19.2", pass.rewriteProperties("mod_version=1.0.10-1.20.1"))

        val bpSrc = """
            package test;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public class SoftBlock extends Block {
                SoftBlock() { super(BlockBehaviour.Properties.of().noCollission()); }
            }
        """.trimIndent()
        val bpOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("SoftBlock.java"), parser.parse(bpSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue("new Material(MaterialColor.NONE, false, false, false, true, false, false, PushReaction.NORMAL)" in assertNotNull(bpOut.updatedSource))
    }

    @Test fun `Step 1B SDK-verified rules rewrite BlockPos vec, damageSources, BonemealableBlock, FlowingFluid, reach, ItemEntity owner, ClientTooltipComponent, LanguageManager, and unresolved level`() {
        val dir = temp.resolve("s1b-src")
        Files.createDirectories(dir.resolve("net/minecraft/world/entity/player"))
        Files.createDirectories(dir.resolve("net/minecraft/world/entity/item"))
        Files.writeString(dir.resolve("net/minecraft/world/entity/player/Player.java"), "package net.minecraft.world.entity.player; public class Player { public double getBlockReach() { return 4.5; } }")
        Files.writeString(dir.resolve("net/minecraft/world/entity/item/ItemEntity.java"), "package net.minecraft.world.entity.item; public class ItemEntity { public Object getOwner() { return null; } }")
        val typed = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(
                com.github.javaparser.symbolsolver.JavaSymbolSolver(
                    com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
                        com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
                        com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(dir),
                    )
                )
            )
        )
        val src = """
            package test;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.item.ItemEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.BonemealableBlock;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FlowingFluid;
            import net.minecraft.world.phys.Vec3;
            public class ApiChecks extends FlowingFluid implements BonemealableBlock {
                Object run(Player player, ItemEntity item, Level lvl, Vec3 v, UnknownEntity ext, UnrelatedOther other) {
                    BlockPos p = BlockPos.containing(v);
                    double r = player.getBlockReach();
                    Object owner = item.getOwner();
                    ext.level().broadcastEntityEvent(ext, (byte) 7);
                    Object keep = other.level();
                    Object dmg = lvl.damageSources().magic();
                    return helper(ext.level(), p);
                }
                boolean helper(Level level, BlockPos pos) { return level != null && pos != null; }
                @Override public boolean isValidBonemealTarget(LevelReader level, BlockPos pos, BlockState state, boolean client) { return level.getBlockState(pos) != null; }
                @Override protected Object getNewLiquid(Level level, BlockPos pos, BlockState state) { return level.getBlockState(pos); }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("ApiChecks.java"), typed.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("new BlockPos(v)" in updated, updated)
        assertTrue("player.getReachDistance()" in updated, updated)
        assertTrue("modporter\$getItemOwner(item)" in updated, updated)
        assertTrue("ext.level.broadcastEntityEvent(ext, (byte) 7)" in updated, updated)
        assertTrue("helper(ext.level, p)" in updated, updated)
        assertTrue("other.level()" in updated, updated)
        assertTrue("DamageSource.MAGIC" in updated, updated)
        assertTrue("isValidBonemealTarget(BlockGetter level" in updated, updated)
        assertTrue("getNewLiquid(LevelReader level" in updated, updated)

        // ClientTooltipComponent.renderImage 4->6 params + LanguageManager.getSelected()
        val clientSrc = """
            package test;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
            public class Tip implements ClientTooltipComponent {
                @Override public void renderImage(Font font, int x, int y, PoseStack gui) {}
                String lang(Minecraft mc) { return mc.getLanguageManager().getSelected(); }
            }
        """.trimIndent()
        val clientOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("Tip.java"), parser.parse(clientSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(clientOut.refusals.isEmpty(), "Unexpected client refusals: ${clientOut.refusals}")
        val clientUpdated = assertNotNull(clientOut.updatedSource)
        assertTrue("ItemRenderer modporter\$itemRenderer, int modporter\$blitOffset" in clientUpdated, clientUpdated)
        assertTrue("modporter\$selectedLangCode(mc.getLanguageManager())" in clientUpdated, clientUpdated)
    }

    @Test fun `Step 1C rules rewrite LiquidBlock lazy super, LootParams Builder, ModelEvent ModifyBakingResult, and MenuType FeatureFlags`() {
        // LiquidBlock lazy Supplier constructor
        val liquidFile = temp.resolve("MyFluidBlock.java")
        val liquidSrc = """
            package test;
            import java.util.function.Supplier;
            import net.minecraft.world.level.block.LiquidBlock;
            import net.minecraft.world.level.material.FlowingFluid;
            public class MyFluidBlock extends LiquidBlock {
                protected MyFluidBlock(Supplier<? extends FlowingFluid> supplier, Properties properties) {
                    super(supplier.get(), properties);
                }
            }
        """.trimIndent()
        val liquidOut = Forge1201EntityWorldBlockRewriters.rewrite(liquidFile, parser.parse(liquidSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(liquidOut.refusals.isEmpty(), "Unexpected refusals: ${liquidOut.refusals}")
        assertTrue("super(supplier, properties);" in assertNotNull(liquidOut.updatedSource))

        // LootParams.Builder -> LootContext.Builder + standalone refusal
        val lootFile = temp.resolve("Drops.java")
        val lootOk = """
            package test;
            import java.util.List;
            import net.minecraft.world.level.storage.loot.LootParams;
            public class Drops {
                List<Object> getDrops(LootParams.Builder params) {
                    LootParams.Builder b = new LootParams.Builder(null);
                    return List.of(params, b);
                }
            }
        """.trimIndent()
        val lootOkOut = Forge1201LootAndRecipeRewriters.rewrite(lootFile, lootOk, parser.parse(lootOk).result.orElseThrow())
        assertTrue(lootOkOut.refusals.isEmpty(), "Unexpected loot refusals: ${lootOkOut.refusals}")
        val lootUpdated = assertNotNull(lootOkOut.updatedSource)
        assertTrue("import net.minecraft.world.level.storage.loot.LootContext;" in lootUpdated, lootUpdated)
        assertTrue("LootContext.Builder params" in lootUpdated, lootUpdated)
        assertTrue("new LootContext.Builder(null)" in lootUpdated, lootUpdated)
        assertFalse("LootParams" in lootUpdated, lootUpdated)

        val lootBad = """
            package test;
            import net.minecraft.world.level.storage.loot.LootParams;
            public class Drops {
                void bad(LootParams p) { p.addDynamicDrops(null, null); }
            }
        """.trimIndent()
        val lootBadOut = Forge1201LootAndRecipeRewriters.rewrite(lootFile, lootBad, parser.parse(lootBad).result.orElseThrow())
        assertTrue(lootBadOut.refusals.any { it.ruleId == Forge1201LootAndRecipeRewriters.RULE_LOOT_PARAMS_BUILDER })
        assertNull(lootBadOut.updatedSource)

        // ModelEvent.ModifyBakingResult -> BakingCompleted (qualified & direct)
        val modelQual = """
            package test;
            import net.minecraftforge.client.event.ModelEvent;
            public class ClientHooks {
                public static void onBake(ModelEvent.ModifyBakingResult event) {}
            }
        """.trimIndent()
        val modelQualOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("ClientHooks.java"), parser.parse(modelQual).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue("ModelEvent.BakingCompleted" in assertNotNull(modelQualOut.updatedSource))
        val modelDir = """
            package test;
            import net.minecraftforge.client.event.ModelEvent.ModifyBakingResult;
            public class ClientHooks2 {
                public static void onBake(ModifyBakingResult event) {}
            }
        """.trimIndent()
        val modelDirOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("ClientHooks2.java"), parser.parse(modelDir).result.orElseThrow(), Forge1201BackportSdkContext())
        val modelDirUpdated = assertNotNull(modelDirOut.updatedSource)
        assertTrue("ModelEvent.BakingCompleted;" in modelDirUpdated, modelDirUpdated)
        assertTrue("onBake(BakingCompleted event)" in modelDirUpdated, modelDirUpdated)

        // MenuType(..., FeatureFlags.DEFAULT_FLAGS) -> MenuType(...) + non-default refusal
        val menuOk = """
            package test;
            import net.minecraft.world.flag.FeatureFlags;
            import net.minecraft.world.inventory.MenuType;
            public class Menus {
                Object a() { return new MenuType<>(null, FeatureFlags.DEFAULT_FLAGS); }
                Object b() { return new MenuType<>(null, FeatureFlags.VANILLA_SET); }
            }
        """.trimIndent()
        val menuOkOut = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("Menus.java"), parser.parse(menuOk).result.orElseThrow())
        assertTrue(menuOkOut.refusals.isEmpty(), "Unexpected menu refusals: ${menuOkOut.refusals}")
        val menuUpdated = assertNotNull(menuOkOut.updatedSource)
        assertTrue("new MenuType<>(null)" in menuUpdated, menuUpdated)
        assertFalse("FeatureFlags" in menuUpdated, menuUpdated)

        val menuBad = menuOk.replace("FeatureFlags.DEFAULT_FLAGS", "FeatureFlags.BUNDLE")
        val menuBadOut = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("MenusBad.java"), parser.parse(menuBad).result.orElseThrow())
        assertTrue(menuBadOut.refusals.any { it.ruleId == Forge1201BlockAndItemRewriters.RULE_MENU_TYPE })
    }

    @Test fun `Step 2 and 3 rules handle standalone mapColor DyeColor and Function AT, legacyForge lowering, positionRider without Override, and smithing_trim refusal`() {
        val projectDir = temp.resolve("step2-proj")
        Files.createDirectories(projectDir)
        val sdkCtx = Forge1201BackportSdkContext()
        val mcSrc = """
            package test;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.material.MapColor;
            public class ColoredBlocks extends Block {
                ColoredBlocks() { super(BlockBehaviour.Properties.copy(null).mapColor(DyeColor.RED)); }
                static BlockBehaviour.Properties dynamic(BlockBehaviour.Properties p) {
                    return p.mapColor(s -> MapColor.WOOD);
                }
                static BlockBehaviour.Properties bad(BlockBehaviour.Properties p, Object mystery) {
                    return p.mapColor(mystery);
                }
            }
        """.trimIndent()
        val mcOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("ColoredBlocks.java"), parser.parse(mcSrc).result.orElseThrow(), sdkCtx, projectDir)
        val mcUpdated = assertNotNull(mcOut.updatedSource)
        assertTrue(".color(DyeColor.RED.getMaterialColor())" in mcUpdated, mcUpdated)
        assertTrue("modporter\$mapColor(p, s -> MapColor.WOOD)" in mcUpdated, mcUpdated)
        assertTrue("props.materialColor = colorFn;" in mcUpdated, mcUpdated)
        assertTrue("public net.minecraft.world.level.block.state.BlockBehaviour\$Properties f_60883_ # materialColor" in sdkCtx.atEntries(projectDir))
        assertTrue(mcOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_BLOCK_PROPERTIES && "not a MaterialColor" in it.reason })

        // legacyForge block lowering + modCompileOnly + dep pins
        val gradlePass = Forge1201ToForge1192GradleBuildPass(Forge1201BackportSdkContext())
        val legacyBuild = """
            plugins {
                id 'net.neoforged.moddev.legacyforge' version '2.0.78'
            }
            legacyForge {
                version = "1.20.1-47.4.0"
                runs {
                    client { client() }
                    server { server() }
                    data { data() }
                }
            }
            dependencies {
                modCompileOnly "top.theillusivec4.curios:curios-forge:1.20.1-5.9.1+1.20.1"
                modCompileOnly(("top.theillusivec4.curios:curios-forge:5.4.5+1.20.1:api"))
                modRuntimeOnly "vazkii.patchouli:Patchouli:1.20.1-84-FORGE"
                modImplementation "com.github.glitchfiend:TerraBlender-forge:1.20.1-3.0.1.7"
                modRuntimeOnly("maven.modrinth:farmers-delight:1.20.1-1.2.7")
            }
        """.trimIndent()
        val loweredGradle = gradlePass.rewriteBuildGradle(legacyBuild, emptyList(), false)
        assertFalse("legacyForge {" in loweredGradle, loweredGradle)
        assertTrue("id 'net.minecraftforge.gradle' version '6.0.54'" in loweredGradle, loweredGradle)
        assertTrue("mappings channel: 'official', version: '1.19.2'" in loweredGradle, loweredGradle)
        assertTrue("minecraft 'net.minecraftforge:forge:1.19.2-43.5.0'" in loweredGradle, loweredGradle)
        assertTrue("compileOnly fg.deobf(\"top.theillusivec4.curios:curios-forge:1.19.2-5.1.6.4\")" in loweredGradle, loweredGradle)
        assertTrue("compileOnly fg.deobf(((\"top.theillusivec4.curios:curios-forge:1.19.2-5.1.6.4:api\")))" in loweredGradle ||
            "compileOnly fg.deobf((\"top.theillusivec4.curios:curios-forge:1.19.2-5.1.6.4:api\"))" in loweredGradle ||
            "top.theillusivec4.curios:curios-forge:1.19.2-5.1.6.4:api" in loweredGradle, loweredGradle)
        assertTrue("runtimeOnly fg.deobf(\"vazkii.patchouli:Patchouli:1.19.2-77\")" in loweredGradle, loweredGradle)
        assertTrue("implementation fg.deobf(\"com.github.glitchfiend:TerraBlender-forge:1.19.2-2.0.1.129\")" in loweredGradle, loweredGradle)
        assertTrue("runtimeOnly fg.deobf((\"maven.modrinth:farmers-delight:1.19.2-1.2.4\"))" in loweredGradle, loweredGradle)
        assertEquals(
            "curios_version=1.19.2-5.1.6.4",
            gradlePass.rewriteProperties("curios_version=5.12.0+1.20.1", "top.theillusivec4.curios:curios-forge:\${curios_version}"),
        )

        val lfProj = temp.resolve("lf-proj")
        Files.createDirectories(lfProj)
        Files.writeString(lfProj.resolve("build.gradle"), legacyBuild)
        assertTrue(Forge1201BackportJavaLayout.isForgeModule(lfProj))

        // positionRider without @Override + MoveFunction.accept(...) rewrite + escape refusal
        val entDir = temp.resolve("pr-src")
        Files.createDirectories(entDir.resolve("net/minecraft/world/entity"))
        Files.writeString(entDir.resolve("net/minecraft/world/entity/Entity.java"), "package net.minecraft.world.entity; public class Entity { public static class MoveFunction { public void accept(Entity e, double x, double y, double z) {} } protected void positionRider(Entity p, MoveFunction f) {} public void setPos(double x, double y, double z) {} }")
        val typed = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(
                com.github.javaparser.symbolsolver.JavaSymbolSolver(
                    com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
                        com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
                        com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(entDir),
                    )
                )
            )
        )
        val riderOk = """
            package test;
            import net.minecraft.world.entity.Entity;
            public class CustomBoat extends Entity {
                protected void positionRider(Entity passenger, MoveFunction move) {
                    move.accept(passenger, 1.0, 2.0, 3.0);
                }
            }
        """.trimIndent()
        val riderOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("CustomBoat.java"), typed.parse(riderOk).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(riderOut.refusals.isEmpty(), "Unexpected rider refusals: ${riderOut.refusals}")
        val riderUpdated = assertNotNull(riderOut.updatedSource)
        assertTrue("public void positionRider(Entity passenger)" in riderUpdated, riderUpdated)
        assertTrue("passenger.setPos(1.0, 2.0, 3.0);" in riderUpdated, riderUpdated)

        val riderBad = riderOk.replace("move.accept(passenger, 1.0, 2.0, 3.0);", "Object leaked = move;")
        val riderBadOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("CustomBoatBad.java"), typed.parse(riderBad).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(riderBadOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_ENTITY_LEVEL })

        // minecraft:smithing_trim fail-closed refusal
        val resProj = temp.resolve("trim-proj")
        val recDir = resProj.resolve("src/main/resources/data/demo/recipes")
        Files.createDirectories(recDir)
        Files.writeString(recDir.resolve("trim.json"), """{"type":"minecraft:smithing_trim","template":{"item":"minecraft:sentry_armor_trim_smithing_template"},"base":{"tag":"minecraft:trimmable_armor"},"addition":{"tag":"minecraft:trim_materials"}}""")
        val resPass = Forge1201ToForge1192ResourcePass(Forge1201BackportSdkContext())
        val resResult = resPass.analyze(resProj)
        assertTrue(resResult.errors.any { "smithing_trim" in it }, "${resResult.errors}")
    }

    @Test fun `JOML rotation helpers, Vector3f normalize, Matrix4f elem, Button tooltip without this, non-GuiGraphics setY, wildcard BlockPos and GameTestHelper, and ForgeConfigSpec defineListAllowEmpty`() {
        val mathSrc = """
            package test;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            import org.joml.Vector3f;
            public class MathCheck {
                Object rot(float a, float b, float c, Vector3f v, Matrix4f m) {
                    Vector3f u = (new Vector3f(0.5F, 1.0F, 0.5F)).normalize();
                    Quaternionf q1 = (new Quaternionf()).rotationX(a);
                    Quaternionf q2 = (new Quaternionf()).rotationY(b);
                    Quaternionf q3 = (new Quaternionf()).rotationZ(c);
                    Quaternionf q4 = (new Quaternionf()).rotationAxis(a, u);
                    Quaternionf q5 = (new Quaternionf()).rotationXYZ(a, b, c);
                    Quaternionf q6 = (new Quaternionf()).rotationYXZ(b, a, c);
                    float e = m.m30();
                    v.normalize();
                    return e + q1.hashCode() + q2.hashCode() + q3.hashCode() + q4.hashCode() + q5.hashCode() + q6.hashCode();
                }
            }
        """.trimIndent()
        val mathOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("MathCheck.java"), parser.parse(mathSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(mathOut.refusals.isEmpty(), "Unexpected math refusals: ${mathOut.refusals}")
        val mu = assertNotNull(mathOut.updatedSource)
        assertTrue("modporter\$normalizeVec3f(new Vector3f(0.5F, 1.0F, 0.5F))" in mu, mu)
        assertTrue("Vector3f.XP.rotation(a)" in mu, mu)
        assertTrue("Vector3f.YP.rotation(b)" in mu, mu)
        assertTrue("Vector3f.ZP.rotation(c)" in mu, mu)
        assertTrue("modporter\$rotationAxis(a, u)" in mu, mu)
        assertTrue("new Quaternion(a, b, c, false)" in mu, mu)
        assertTrue("Quaternion.fromYXZ(b, a, c)" in mu, mu)
        assertTrue("modporter\$mat4Elem(m, 3, 0)" in mu, mu)
        assertTrue("v.normalize();" in mu, mu)

        // Button subclass tooltip lambda must NOT reference `this` inside super(...)
        val btnSrc = """
            package test;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.Tooltip;
            import net.minecraft.network.chat.Component;
            public class MyTipButton extends Button {
                public MyTipButton(int x, int y, Component msg, Component tip, OnPress onPress) {
                    super(x, y, 20, 20, msg, onPress, DEFAULT_NARRATION);
                    this.setTooltip(Tooltip.create(tip));
                }
            }
        """.trimIndent()
        val btnOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("MyTipButton.java"), parser.parse(btnSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        val bu = assertNotNull(btnOut.updatedSource)
        assertFalse("this.modporter\$tooltip" in bu.substringBefore("this.modporter\$tooltip = tip;"), bu)
        assertTrue("modporter\$btn instanceof MyTipButton" in bu, bu)
        assertTrue("this.modporter\$tooltip = tip;" in bu, bu)

        // Non-GuiGraphics file still rewrites Button.setY(...)
        val evSrc = """
            package test;
            import net.minecraft.client.gui.components.Button;
            public class Ev {
                void move(Button b) { b.setY(42); }
            }
        """.trimIndent()
        val evOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("Ev.java"), parser.parse(evSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue("b.y = 42;" in assertNotNull(evOut.updatedSource))

        // Wildcard BlockPos.containing + ForgeConfigSpec.Builder.defineListAllowEmpty(String, ...)
        val wcSrc = """
            package test;
            import java.util.List;
            import net.minecraft.core.*;
            import net.minecraftforge.common.ForgeConfigSpec;
            public class Wc {
                static final ForgeConfigSpec.Builder B = new ForgeConfigSpec.Builder();
                static final Object C = B.defineListAllowEmpty("items", List.of("a"), o -> o instanceof String);
                static final Object KEEP = B.defineListAllowEmpty(List.of("nested", "items"), () -> List.of("a"), o -> o instanceof String);
                BlockPos pos(double x, double y, double z) { return BlockPos.containing(x, y, z); }
            }
        """.trimIndent()
        val wcOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("Wc.java"), parser.parse(wcSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        val wu = assertNotNull(wcOut.updatedSource)
        assertTrue("new BlockPos(x, y, z)" in wu, wu)
        assertTrue("defineListAllowEmpty(java.util.List.of(\"items\"), () -> List.of(\"a\")" in wu, wu)
        assertTrue("defineListAllowEmpty(List.of(\"nested\", \"items\"), () -> List.of(\"a\")" in wu, wu)

        // Wildcard GameTestHelper.assertTrue
        val gtSrc = """
            package test;
            import net.minecraft.gametest.framework.*;
            public class Gt {
                void t(GameTestHelper h) { h.assertTrue(true, "ok"); }
            }
        """.trimIndent()
        val gtOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("Gt.java"), parser.parse(gtSrc).result.orElseThrow())
        assertTrue("modporter\$checkGameTest(h, true, true, \"ok\")" in assertNotNull(gtOut.updatedSource))

        // Final 5 rules: wildcard makeMockSurvivalPlayer, 3-arg useBlock, anonymous 4-arg Player ctor, NbtUtils.readBlockState, standalone forceSolidOn
        val gt5Src = """
            package test;
            import com.mojang.authlib.GameProfile;
            import java.util.UUID;
            import net.minecraft.core.*;
            import net.minecraft.gametest.framework.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.NbtUtils;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.phys.BlockHitResult;
            import net.minecraftforge.gametest.GameTestHolder;
            @GameTestHolder("demo")
            public class Gt5 {
                void run(GameTestHelper h, BlockHitResult hit, CompoundTag tag) {
                    Player p = h.makeMockSurvivalPlayer();
                    h.useBlock(BlockPos.ZERO, p, hit);
                    var s = NbtUtils.readBlockState(h.getLevel().holderLookup(Registry.BLOCK_REGISTRY), tag);
                    Player anon = new Player(h.getLevel(), BlockPos.ZERO, 0.0F, new GameProfile(UUID.randomUUID(), "t")) {
                        @Override public boolean isSpectator() { return false; }
                        @Override public boolean isCreative() { return false; }
                    };
                }
            }
        """.trimIndent()
        val gt5Cu = parser.parse(gt5Src).result.orElseThrow()
        val wOut = Forge1201WorldAndGameTestRewriters.rewrite(temp.resolve("Gt5.java"), gt5Cu, Forge1201BackportSdkContext())
        val wu5 = assertNotNull(wOut.updatedSource)
        assertTrue("modporter\$survivalActor(h)" in wu5, wu5)
        assertTrue("modporter\$useBlock(h, BlockPos.ZERO, p, hit)" in wu5, wu5)
        assertTrue("new ProfilePublicKey" !in wu5 && "new GameProfile(UUID.randomUUID(), \"t\"), null)" in wu5, wu5)
        val nbtOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("Gt5.java"), parser.parse(wu5).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue("NbtUtils.readBlockState(tag)" in assertNotNull(nbtOut.updatedSource))

        val fsProj = temp.resolve("fs-proj")
        Files.createDirectories(fsProj)
        val fsCtx = Forge1201BackportSdkContext()
        val fsSrc = """
            package test;
            import net.minecraft.world.level.block.Block;
            public class SolidBlock extends Block {
                SolidBlock(Properties p) { super(p.forceSolidOn()); }
            }
        """.trimIndent()
        val fsOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("SolidBlock.java"), parser.parse(fsSrc).result.orElseThrow(), fsCtx, fsProj)
        assertTrue("modporter\$forceSolid(p, true)" in assertNotNull(fsOut.updatedSource))
        assertTrue("public net.minecraft.world.level.block.state.BlockBehaviour\$Properties f_60882_ # material" in fsCtx.atEntries(fsProj))

        // ValidationPass must enable accessTransformer even when build.gradle only has a commented line
        val atProj = temp.resolve("at-comment-proj")
        Files.createDirectories(atProj.resolve("src/main/resources/META-INF"))
        Files.createDirectories(atProj.resolve("src/main/java"))
        Files.writeString(
            atProj.resolve("build.gradle"),
            "minecraft {\n    // accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')\n}\n",
        )
        val atCtx = Forge1201BackportSdkContext()
        atCtx.recordAtEntry(atProj, "public net.minecraft.world.level.block.state.BlockBehaviour\$Properties f_60882_ # material")
        Forge1201ToForge1192ValidationPass(atCtx).apply(atProj)
        val updatedGradle = Files.readString(atProj.resolve("build.gradle"))
        assertTrue(updatedGradle.lineSequence().any { !it.trimStart().startsWith("//") && "accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')" in it }, updatedGradle)
    }

    @Test fun `exact-Material instrument lowering, 1_20-only SoundType refusal, loot datagen lowering, and rule registration`() {
        // Registered rule IDs include previously unregistered IDs plus RULE_LOOT_DATAGEN
        val passIds = Forge1201ToForge1192TypedApiPass(Forge1201BackportSdkContext()).registeredRuleIds
        assertTrue(Forge1201BlockAndItemRewriters.RULE_ITEMSTACK_SAME in passIds)
        assertTrue(Forge1201EntityWorldBlockRewriters.RULE_RECIPE_SIGNATURE in passIds)
        assertTrue(Forge1201DatagenAndGameplayRewriters.RULE_LOOT_DATAGEN in passIds)

        // Exact-Material instrument(...) positive cases
        val instOk = """
            package test;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.RotatedPillarBlock;
            import net.minecraft.world.level.block.SoundType;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
            import net.minecraft.world.level.material.MapColor;
            public class InstOk {
                public static final BlockBehaviour.Properties FLASK = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.HAT).sound(SoundType.GLASS).noOcclusion();
                public static final BlockBehaviour.Properties STONE = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.BASEDRUM).mapColor(MapColor.STONE);
                public static final BlockBehaviour.Properties SAND = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.SNARE);
                public static final BlockBehaviour.Properties WOOD = BlockBehaviour.Properties.of().ignitedByLava().instrument(NoteBlockInstrument.BASS).mapColor(MapColor.WOOD);
                public static final BlockBehaviour.Properties BAMBOO = BlockBehaviour.Properties.of().mapColor(s -> s.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y ? MapColor.SAND : MapColor.PLANT).instrument(NoteBlockInstrument.BASS);
                public static final BlockBehaviour.Properties HARP = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.HARP).noOcclusion();
            }
        """.trimIndent()
        val instOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("InstOk.java"), parser.parse(instOk).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(instOut.refusals.isEmpty(), "Unexpected refusals: ${instOut.refusals}")
        val iu = assertNotNull(instOut.updatedSource)
        assertTrue("Properties.of(Material.GLASS)" in iu, iu)
        assertTrue("Properties.of(Material.STONE, MaterialColor.STONE)" in iu, iu)
        assertTrue("Properties.of(Material.SAND, MaterialColor.NONE)" in iu, iu)
        assertTrue("Properties.of(Material.WOOD, MaterialColor.WOOD)" in iu, iu)
        assertTrue("Properties.of(Material.NETHER_WOOD, s ->" in iu, iu)
        assertTrue("Properties.of(new Material(MaterialColor.NONE, false, true, true, false, false, false, PushReaction.NORMAL))" in iu, iu)
        assertFalse("NoteBlockInstrument" in iu, iu)

        // Negative instrument(...) counterexamples
        val instBadCases = listOf(
            "BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.SNARE).noOcclusion();",
            "BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.FLUTE);",
            "BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.ZOMBIE);",
        )
        for ((idx, expr) in instBadCases.withIndex()) {
            val badSrc = """
                package test;
                import net.minecraft.world.level.block.state.BlockBehaviour;
                import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
                public class InstBad$idx {
                    public static final BlockBehaviour.Properties P = $expr
                }
            """.trimIndent()
            val badOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("InstBad$idx.java"), parser.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
            assertTrue(badOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_BLOCK_PROPERTIES }, "Expected refusal for $expr")
        }
        val instShadow = """
            package test;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public class InstShadow {
                static class NoteBlockInstrument { static final Object HAT = null; }
                public static final BlockBehaviour.Properties P = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.HAT);
            }
        """.trimIndent()
        val instShadowOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("InstShadow.java"), parser.parse(instShadow).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(instShadowOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_BLOCK_PROPERTIES })

        // SoundType.DECORATED_POT refusal vs SoundType.STONE accepted using synthetic bytecode SDK jars
        val javac = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        fun compileJar(name: String, classSrc: String): Path {
            val root = temp.resolve(name)
            val srcFile = root.resolve("net/minecraft/world/level/block/SoundType.java")
            val outDir = root.resolve("out")
            Files.createDirectories(srcFile.parent)
            Files.createDirectories(outDir)
            Files.writeString(srcFile, classSrc)
            assertEquals(0, javac.run(null, null, null, "-d", outDir.toString(), srcFile.toString()))
            val jarPath = temp.resolve("$name.jar")
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                val cls = outDir.resolve("net/minecraft/world/level/block/SoundType.class")
                jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/world/level/block/SoundType.class"))
                jos.write(Files.readAllBytes(cls))
                jos.closeEntry()
            }
            return jarPath
        }
        val st1201 = compileJar("st-1201", "package net.minecraft.world.level.block; public class SoundType { public static final SoundType STONE = null; public static final SoundType DECORATED_POT = null; }")
        val st1192 = compileJar("st-1192", "package net.minecraft.world.level.block; public class SoundType { public static final SoundType STONE = null; }")
        fun sha(p: Path): String = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        val stLock = temp.resolve("st-lock.json")
        Files.writeString(stLock, """{"schema":"modporter.sdk-pair.v1","route":"forge-1.20.1-to-forge-1.19.2","source":{"path":"st-1201.jar","sha256":"${sha(st1201)}"},"target":{"path":"st-1192.jar","sha256":"${sha(st1192)}"},"sourceClasspath":[],"targetClasspath":[]}""")
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        val stPair = SdkPair.resolve(stLock, MigrationEngine.context(MigrationRoutes.planner.plan(route.source, route.target), allowExperimental = true))
        val stCtx = Forge1201BackportSdkContext(sdkPair = stPair)
        val potSrc = """
            package test;
            import net.minecraft.world.level.block.SoundType;
            public class Pot { Object a = SoundType.STONE; Object b = SoundType.DECORATED_POT; }
        """.trimIndent()
        val potOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("Pot.java"), parser.parse(potSrc).result.orElseThrow(), stCtx)
        assertEquals(1, potOut.refusals.size, "Expected exactly 1 refusal for DECORATED_POT: ${potOut.refusals}")
        assertTrue("DECORATED_POT" in potOut.refusals.single().reason, potOut.refusals.single().reason)

        // Loot datagen: BlockLootSubProvider (simple + abstract with addTables + .class)
        val blSimple = """
            package test;
            import java.util.Set;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.world.flag.FeatureFlags;
            public class SimpleBlockLoot extends BlockLootSubProvider {
                protected SimpleBlockLoot() { super(Set.of(), FeatureFlags.REGISTRY.allFlags()); }
                @Override protected void generate() {}
            }
        """.trimIndent()
        val blSimpleOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("SimpleBlockLoot.java"), parser.parse(blSimple).result.orElseThrow())
        assertTrue(blSimpleOut.refusals.isEmpty(), "${blSimpleOut.refusals}")
        val blsu = assertNotNull(blSimpleOut.updatedSource)
        assertTrue("import net.minecraft.data.loot.BlockLoot;" in blsu, blsu)
        assertTrue("extends BlockLoot" in blsu, blsu)
        assertTrue("super();" in blsu, blsu)
        assertTrue("protected void addTables()" in blsu, blsu)
        assertFalse("FeatureFlags" in blsu, blsu)

        val blAbstract = """
            package test;
            import java.util.Set;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.world.flag.FeatureFlags;
            import net.minecraft.world.item.Item;
            public abstract class AbstractLoot extends BlockLootSubProvider {
                protected AbstractLoot(Set<Item> exp) { super(exp, FeatureFlags.REGISTRY.allFlags()); }
                public abstract void addTables();
                @Override protected void generate() { this.addTables(); }
                Class<?> ref() { return BlockLootSubProvider.class; }
            }
        """.trimIndent()
        val blAbsOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("AbstractLoot.java"), parser.parse(blAbstract).result.orElseThrow())
        assertTrue(blAbsOut.refusals.isEmpty(), "${blAbsOut.refusals}")
        val blau = assertNotNull(blAbsOut.updatedSource)
        assertTrue("extends BlockLoot" in blau, blau)
        assertTrue("super();" in blau, blau)
        assertTrue("return BlockLoot.class;" in blau, blau)
        assertFalse("@Override" in blau, blau)

        // Loot datagen negative counterexamples
        val blBadFlag = blSimple.replace("FeatureFlags.REGISTRY.allFlags()", "FeatureFlags.VANILLA_SET.subset()")
        assertTrue(Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("BadFlag.java"), parser.parse(blBadFlag).result.orElseThrow()).refusals.any { it.ruleId == Forge1201DatagenAndGameplayRewriters.RULE_LOOT_DATAGEN })
        val blBadExp = blSimple.replace("Set.of()", "Set.of(net.minecraft.world.item.Items.TNT)")
        assertTrue(Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("BadExp.java"), parser.parse(blBadExp).result.orElseThrow()).refusals.any { it.ruleId == Forge1201DatagenAndGameplayRewriters.RULE_LOOT_DATAGEN })
        val blShadow = """
            package test;
            import net.minecraft.data.loot.BlockLootSubProvider;
            public class Shadow {
                static class BlockLootSubProvider {}
                BlockLootSubProvider f;
            }
        """.trimIndent()
        assertTrue(Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("Shadow.java"), parser.parse(blShadow).result.orElseThrow()).refusals.any { it.ruleId == Forge1201DatagenAndGameplayRewriters.RULE_LOOT_DATAGEN })

        // LootTableProvider builder & subclass lowering
        val ltpBuilder = """
            package test;
            import java.util.List;
            import java.util.Set;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.loot.LootTableProvider;
            import net.minecraft.resources.ResourceLocation;
            public class LootBuilder {
                private List<LootTableProvider.SubProviderEntry> entries = List.of();
                public LootTableProvider build(PackOutput out, Set<ResourceLocation> req) {
                    return new LootTableProvider(out, req, this.entries);
                }
            }
        """.trimIndent()
        val ltpbOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("LootBuilder.java"), parser.parse(ltpBuilder).result.orElseThrow())
        assertTrue(ltpbOut.refusals.isEmpty(), "${ltpbOut.refusals}")
        val ltpbu = assertNotNull(ltpbOut.updatedSource)
        assertTrue("com.mojang.datafixers.util.Pair<" in ltpbu, ltpbu)
        assertTrue("modporter\$lootTableProvider(out, req, this.entries)" in ltpbu, ltpbu)
        assertFalse("SubProviderEntry" in ltpbu, ltpbu)

        val ltpSub = """
            package test;
            import java.util.List;
            import java.util.Set;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.loot.LootTableProvider;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
            public class MyLootProvider extends LootTableProvider {
                public MyLootProvider(PackOutput out) {
                    super(out, Set.of(), List.of(new SubProviderEntry(SimpleBlockLoot::new, LootContextParamSets.BLOCK)));
                }
            }
        """.trimIndent()
        val ltpsOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("MyLootProvider.java"), parser.parse(ltpSub).result.orElseThrow())
        assertTrue(ltpsOut.refusals.isEmpty(), "${ltpsOut.refusals}")
        val ltpsu = assertNotNull(ltpsOut.updatedSource)
        assertTrue("super(out);" in ltpsu, ltpsu)
        assertTrue("modporter\$lootSubProvider(SimpleBlockLoot::new, LootContextParamSets.BLOCK)" in ltpsu, ltpsu)
        assertTrue("protected void validate(" in ltpsu, ltpsu)
        assertTrue("getTables()" in ltpsu, ltpsu)
    }

    @Test fun `joml copy ctor, vec4f ctor and field reads, matrix transform, and rotationZYX lower cleanly with write refusal`() {
        val jomlFile = temp.resolve("JomlOps.java")
        val src = """
            package test;
            import org.joml.Matrix3f;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            import org.joml.Vector3f;
            import org.joml.Vector4f;
            public class JomlOps {
                Vector3f copyOf(Vector3f v) { return new Vector3f(v); }
                Vector3f literal() { return new Vector3f(1f, 2f, 3f); }
                float draw(Matrix3f m3, Matrix4f m4, Vector3f pos, float z, float y, float x) {
                    Vector3f n = m3.transform(new Vector3f(pos));
                    Vector4f v4 = m4.transform(new Vector4f(n, 1.0F));
                    Quaternionf q = new Quaternionf().rotationZYX(z, y, x);
                    return v4.x + v4.y + v4.z + v4.w + q.x();
                }
                Object untouched(String s) { return new CustomTransform().transform(s); }
                static class CustomTransform { Object transform(String s) { return s; } }
            }
        """.trimIndent()
        val out = Forge1201TypeAndMemberRewriters.rewrite(jomlFile, parser.parse(src).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("return v.copy();" in updated, updated)
        assertTrue("new Vector3f(1f, 2f, 3f)" in updated, updated)
        assertTrue("modporter\$transformVec3f(m3, pos.copy())" in updated, updated)
        assertTrue("modporter\$transformVec4f(m4, modporter\$vec4f(n, 1.0F))" in updated, updated)
        assertTrue("modporter\$rotationZYX(z, y, x)" in updated, updated)
        assertTrue("v4.x() + v4.y() + v4.z() + v4.w()" in updated, updated)
        assertTrue("new CustomTransform().transform(s)" in updated, updated)
        assertTrue("private static com.mojang.math.Quaternion modporter\$rotationZYX(" in updated, updated)
        assertTrue("private static com.mojang.math.Vector4f modporter\$vec4f(" in updated, updated)
        assertTrue("private static com.mojang.math.Vector3f modporter\$transformVec3f(" in updated, updated)
        assertTrue("private static com.mojang.math.Vector4f modporter\$transformVec4f(" in updated, updated)

        // Negative: write target on Vector4f.x must be refused
        val writeSrc = """
            package test;
            import org.joml.Vector4f;
            public class JomlWrite {
                void mutate(Vector4f v) { v.x = 1.0F; }
            }
        """.trimIndent()
        val writeOut = Forge1201TypeAndMemberRewriters.rewrite(jomlFile, parser.parse(writeSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(writeOut.refusals.any { it.ruleId == Forge1201TypeAndMemberRewriters.RULE_JOML_MATH }, "${writeOut.refusals}")
    }

    @Test fun `loot context getResolver getLootTable lowers only for owned LootContext`() {
        val file = temp.resolve("LootMod.java")
        val okSrc = """
            package test;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.storage.loot.LootContext;
            public class LootMod {
                Object load(LootContext ctx, ResourceLocation id) {
                    return ctx.getResolver().getLootTable(id);
                }
            }
        """.trimIndent()
        val okOut = Forge1201LootAndRecipeRewriters.rewrite(file, okSrc, parser.parse(okSrc).result.orElseThrow())
        assertTrue(okOut.refusals.isEmpty(), "${okOut.refusals}")
        assertTrue("return ctx.getLootTable(id);" in assertNotNull(okOut.updatedSource))

        val otherSrc = """
            package test;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.storage.loot.LootContext;
            public class LootOther {
                Object load(CustomHolder foo, ResourceLocation id) {
                    return foo.getResolver().getLootTable(id);
                }
                static class CustomHolder { CustomHolder getResolver() { return this; } Object getLootTable(ResourceLocation id) { return id; } }
            }
        """.trimIndent()
        val otherOut = Forge1201LootAndRecipeRewriters.rewrite(file, otherSrc, parser.parse(otherSrc).result.orElseThrow())
        assertNull(otherOut.updatedSource)
        assertTrue(otherOut.refusals.isEmpty())
    }

    @Test fun `ClientboundSoundPacket unwraps Holder while leaving SoundEvent untouched`() {
        val file = temp.resolve("SoundPkt.java")
        val okSrc = """
            package test;
            import net.minecraft.core.Holder;
            import net.minecraft.network.protocol.game.ClientboundSoundPacket;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundSource;
            public class SoundPkt {
                Object a(RegistryObj reg) {
                    return new ClientboundSoundPacket(reg.getHolder().get(), SoundSource.PLAYERS, 0, 0, 0, 1F, 1F, 0L);
                }
                Object b(SoundEvent ev) {
                    return new ClientboundSoundPacket(Holder.direct(ev), SoundSource.PLAYERS, 0, 0, 0, 1F, 1F, 0L);
                }
                Object c(SoundEvent ev) {
                    return new ClientboundSoundPacket(ev, SoundSource.PLAYERS, 0, 0, 0, 1F, 1F, 0L);
                }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(out.refusals.isEmpty(), "${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("reg.getHolder().get().value()" in updated, updated)
        assertTrue("new ClientboundSoundPacket(ev, SoundSource.PLAYERS, 0, 0, 0, 1F, 1F, 0L)" in updated, updated)
        assertFalse("Holder.direct(ev)" in updated, updated)
    }

    @Test fun `DataResult error Supplier and DataProvider run saveStable lower cleanly`() {
        val drFile = temp.resolve("DrSample.java")
        val drSrc = """
            package test;
            import com.mojang.serialization.DataResult;
            import java.util.function.Supplier;
            public class DrSample {
                DataResult<String> a(Exception e) { return DataResult.error(e::getMessage); }
                DataResult<String> b() { return DataResult.error(() -> "boom"); }
                DataResult<String> c() { return DataResult.error("already"); }
                DataResult<String> d() { return DataResult.error(() -> { return "block"; }); }
            }
        """.trimIndent()
        val drOut = Forge1201DatagenAndGameplayRewriters.rewrite(drFile, parser.parse(drSrc).result.orElseThrow())
        assertTrue(drOut.refusals.isEmpty(), "${drOut.refusals}")
        val drUpdated = assertNotNull(drOut.updatedSource)
        assertTrue("DataResult.error(e.getMessage())" in drUpdated, drUpdated)
        assertTrue("DataResult.error(\"boom\")" in drUpdated, drUpdated)
        assertTrue("DataResult.error(\"already\")" in drUpdated, drUpdated)
        assertTrue("((java.util.function.Supplier<String>)" in drUpdated, drUpdated)

        val dpFile = temp.resolve("MyProvider.java")
        val dpSrc = """
            package test;
            import com.google.gson.JsonObject;
            import java.nio.file.Path;
            import java.util.List;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.DataProvider;
            public class MyProvider implements DataProvider {
                @Override
                public String getName() { return "demo"; }
                @Override
                public CompletableFuture<?> run(CachedOutput cache) {
                    return DataProvider.saveStable(cache, new JsonObject(), Path.of("a.json"));
                }
            }
        """.trimIndent()
        val dpOut = Forge1201DatagenAndGameplayRewriters.rewrite(dpFile, parser.parse(dpSrc).result.orElseThrow())
        assertTrue(dpOut.refusals.isEmpty(), "${dpOut.refusals}")
        val dpUpdated = assertNotNull(dpOut.updatedSource)
        assertTrue("protected CompletableFuture<?> modporter\$run(CachedOutput cache)" in dpUpdated, dpUpdated)
        assertTrue("public void run(net.minecraft.data.CachedOutput cache) throws java.io.IOException" in dpUpdated, dpUpdated)
        assertTrue("modporter\$saveStable(cache, new JsonObject(), Path.of(\"a.json\"))" in dpUpdated, dpUpdated)
        assertTrue("private static java.util.concurrent.CompletableFuture<?> modporter\$saveStable(" in dpUpdated, dpUpdated)

        // Negative: non-DataProvider class is left untouched
        val plainDp = """
            package test;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.DataProvider;
            public class NotAProvider {
                public CompletableFuture<?> run(CachedOutput cache) { return null; }
            }
        """.trimIndent()
        assertNull(Forge1201DatagenAndGameplayRewriters.rewrite(dpFile, parser.parse(plainDp).result.orElseThrow()).updatedSource)
    }

    @Test fun `ItemTags VILLAGER_PLANTABLE_SEEDS lowers with tag JSON emission, merge safety, and shadow refusal`() {
        val project = temp.resolve("seed-tag-proj")
        val resDir = project.resolve("src/main/resources")
        Files.createDirectories(resDir)
        val sdkCtx = Forge1201BackportSdkContext()
        val file = project.resolve("src/main/java/test/SeedMixin.java")
        val src = """
            package test;
            import net.minecraft.tags.ItemTags;
            public class SeedMixin {
                Object tag() { return ItemTags.VILLAGER_PLANTABLE_SEEDS; }
            }
        """.trimIndent()
        val out = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), sdkCtx, project)
        assertTrue(out.refusals.isEmpty(), "${out.refusals}")
        assertTrue("ItemTags.create(new net.minecraft.resources.ResourceLocation(\"minecraft\", \"villager_plantable_seeds\"))" in assertNotNull(out.updatedSource))
        val emitted = sdkCtx.generatedJson(project)
        assertEquals(1, emitted.size)
        assertEquals("data/minecraft/tags/items/villager_plantable_seeds.json", emitted[0].relPath)

        // Fresh emission writes all 4 vanilla items
        Forge1201ToForge1192ValidationPass(sdkCtx).apply(project)
        val tagFile = resDir.resolve("data/minecraft/tags/items/villager_plantable_seeds.json")
        assertTrue(Files.isRegularFile(tagFile))
        val tagBody = Files.readString(tagFile)
        assertTrue("minecraft:wheat_seeds" in tagBody && "minecraft:potato" in tagBody && "minecraft:carrot" in tagBody && "minecraft:beetroot_seeds" in tagBody, tagBody)

        // Merge safety: existing mod entries with replace=false are preserved
        Files.writeString(tagFile, """{ "replace": false, "values": [ "demo:custom_seed" ] }""")
        Forge1201ToForge1192ValidationPass(sdkCtx).apply(project)
        val merged = Files.readString(tagFile)
        assertTrue("demo:custom_seed" in merged && "minecraft:wheat_seeds" in merged, merged)

        // Replace=true is preserved untouched
        val replaceTrue = """{ "replace": true, "values": [ "demo:only_this" ] }"""
        Files.writeString(tagFile, replaceTrue)
        Forge1201ToForge1192ValidationPass(sdkCtx).apply(project)
        assertEquals(replaceTrue, Files.readString(tagFile))

        // Shadowed ItemTags is untouched
        val shadowSrc = """
            package test;
            import net.minecraft.tags.ItemTags;
            public class SeedShadow {
                static class ItemTags { static Object VILLAGER_PLANTABLE_SEEDS; }
                Object tag() { return ItemTags.VILLAGER_PLANTABLE_SEEDS; }
            }
        """.trimIndent()
        val shadowOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(shadowSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertNull(shadowOut.updatedSource)
    }

    @Test fun `indirect block subclass props, wildcard recipes, BambooStalkBlock, renderStatic getLevel, and 1_20 biome datagen refusals`() {
        // 1. Indirect Block subclass (e.g., RotatedPillarBlock) enters rewriteBlockProperties via BlockBehaviour subtype
        val blkDir = temp.resolve("blk-sub-src")
        Files.createDirectories(blkDir.resolve("net/minecraft/world/level/block/state"))
        Files.writeString(blkDir.resolve("net/minecraft/world/level/block/state/BlockBehaviour.java"), "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties {} }")
        Files.writeString(blkDir.resolve("net/minecraft/world/level/block/RotatedPillarBlock.java"), "package net.minecraft.world.level.block; import net.minecraft.world.level.block.state.BlockBehaviour; public class RotatedPillarBlock extends BlockBehaviour {}")
        val blkSolver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(blkDir),
        )
        val blkParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(blkSolver)))
        val pillarSrc = """
            package test;
            import net.minecraft.world.level.block.RotatedPillarBlock;
            import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
            import net.minecraft.world.level.material.MapColor;
            public class PillarSample extends RotatedPillarBlock {
                Object props() { return Properties.of().mapColor(s -> MapColor.SAND).instrument(NoteBlockInstrument.BASS).strength(2.0F); }
            }
        """.trimIndent()
        val pillarOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("PillarSample.java"), blkParser.parse(pillarSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(pillarOut.refusals.isEmpty(), "${pillarOut.refusals}")
        assertTrue("Properties.of(Material.NETHER_WOOD," in assertNotNull(pillarOut.updatedSource))

        // 2. Wildcard net.minecraft.data.recipes.* lowers buildRecipes and drops RecipeCategory
        val wildRecipeSrc = """
            package test;
            import java.util.function.Consumer;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.Items;
            public class ModRecipeProvider extends CustomRecipeProvider {
                @Override
                protected void buildRecipes(Consumer<FinishedRecipe> consumer) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.DECORATIONS, Items.STICK, 1).save(consumer);
                }
            }
        """.trimIndent()
        val wrOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("ModRecipeProvider.java"), parser.parse(wildRecipeSrc).result.orElseThrow())
        assertTrue(wrOut.refusals.isEmpty(), "${wrOut.refusals}")
        val wrUpdated = assertNotNull(wrOut.updatedSource)
        assertTrue("protected void buildCraftingRecipes(" in wrUpdated, wrUpdated)
        assertTrue("ShapelessRecipeBuilder.shapeless(Items.STICK, 1)" in wrUpdated, wrUpdated)

        // 3. BambooStalkBlock -> BambooBlock rename
        val bambooSrc = """
            package test;
            import net.minecraft.world.level.block.BambooStalkBlock;
            public class ShootSample {
                Object prop() { return BambooStalkBlock.LEAVES; }
            }
        """.trimIndent()
        val bOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("ShootSample.java"), parser.parse(bambooSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(bOut.refusals.isEmpty(), "${bOut.refusals}")
        assertTrue("BambooBlock.LEAVES" in assertNotNull(bOut.updatedSource))

        // 4. ItemRenderer.renderStatic(..., be.getLevel(), seed) lowers to 7-arg
        val irDir = temp.resolve("ir-src")
        Files.createDirectories(irDir.resolve("net/minecraft/client/renderer/entity"))
        Files.writeString(irDir.resolve("net/minecraft/client/renderer/entity/ItemRenderer.java"), "package net.minecraft.client.renderer.entity; public class ItemRenderer { public void renderStatic(Object a, Object b, int c, int d, Object e, Object f, Object g, int h) {} }")
        val irSolver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(irDir),
        )
        val irParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(irSolver)))
        val irSrc = """
            package test;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            public class RenderSample {
                void draw(ItemRenderer ir, Object be) { ir.renderStatic(null, null, 0, 0, null, null, be.getLevel(), 1); }
            }
        """.trimIndent()
        val irOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("RenderSample.java"), irParser.parse(irSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(irOut.refusals.isEmpty(), "${irOut.refusals}")
        assertTrue("ir.renderStatic(null, null, 0, 0, null, null, 1)" in assertNotNull(irOut.updatedSource))

        // 5. Fail-closed refusal for 1.20-only Biomes.CHERRY_GROVE
        val biomeSrcDir = temp.resolve("biome-sdk-src")
        val biomeCls1201 = temp.resolve("biome-cls-1201")
        val biomeCls1192 = temp.resolve("biome-cls-1192")
        Files.createDirectories(biomeSrcDir.resolve("net/minecraft/world/level/biome"))
        Files.createDirectories(biomeCls1201)
        Files.createDirectories(biomeCls1192)
        val b1201 = biomeSrcDir.resolve("net/minecraft/world/level/biome/Biomes.java")
        Files.writeString(b1201, "package net.minecraft.world.level.biome; public class Biomes { public static final Object PLAINS = new Object(); public static final Object CHERRY_GROVE = new Object(); }")
        val javac = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        assertEquals(0, javac.run(null, null, null, "-d", biomeCls1201.toString(), b1201.toString()))
        Files.writeString(b1201, "package net.minecraft.world.level.biome; public class Biomes { public static final Object PLAINS = new Object(); }")
        assertEquals(0, javac.run(null, null, null, "-d", biomeCls1192.toString(), b1201.toString()))
        val bSrcJar = temp.resolve("biome-1201.jar")
        val bDstJar = temp.resolve("biome-1192.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(bSrcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/world/level/biome/Biomes.class"))
            jos.write(Files.readAllBytes(biomeCls1201.resolve("net/minecraft/world/level/biome/Biomes.class"))); jos.closeEntry()
        }
        java.util.jar.JarOutputStream(Files.newOutputStream(bDstJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/world/level/biome/Biomes.class"))
            jos.write(Files.readAllBytes(biomeCls1192.resolve("net/minecraft/world/level/biome/Biomes.class"))); jos.closeEntry()
        }
        fun sha(p: Path): String = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        val bLock = temp.resolve("biome-lock.json")
        Files.writeString(bLock, """{"schema":"modporter.sdk-pair.v1","route":"forge-1.20.1-to-forge-1.19.2","source":{"path":"biome-1201.jar","sha256":"${sha(bSrcJar)}"},"target":{"path":"biome-1192.jar","sha256":"${sha(bDstJar)}"},"sourceClasspath":[],"targetClasspath":[]}""")
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        val bCtx = Forge1201BackportSdkContext(sdkPair = SdkPair.resolve(bLock, MigrationEngine.context(MigrationRoutes.planner.plan(route.source, route.target), allowExperimental = true)))
        val cherrySrc = """
            package test;
            import net.minecraft.world.level.biome.Biomes;
            public class BiomeRef { Object b = Biomes.CHERRY_GROVE; Object ok = Biomes.PLAINS; }
        """.trimIndent()
        val cherryOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("BiomeRef.java"), parser.parse(cherrySrc).result.orElseThrow(), bCtx)
        assertEquals(1, cherryOut.refusals.count { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_REGISTRY_OWNER && "CHERRY_GROVE" in it.reason })

        // 6. Fail-closed refusal for 1.20-only DatapackBuiltinEntriesProvider & RegistrySetBuilder
        val dpGenSrc = """
            package test;
            import net.minecraft.core.RegistrySetBuilder;
            import net.minecraftforge.common.data.DatapackBuiltinEntriesProvider;
            public class FeatGen extends DatapackBuiltinEntriesProvider {
                Object b = new RegistrySetBuilder();
            }
        """.trimIndent()
        val dpGenOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("FeatGen.java"), parser.parse(dpGenSrc).result.orElseThrow())
        assertEquals(2, dpGenOut.refusals.count { it.ruleId == Forge1201DatagenAndGameplayRewriters.RULE_PACK_OUTPUT })
    }

    @Test fun `target registry availability refuses 1_20-only items and required biome tags but allows optional tags`() {
        val javac = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        fun sha(p: Path): String = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        fun buildJar(jarPath: Path, sources: Map<String, String>) {
            val work = Files.createTempDirectory(temp, "reg-stub")
            val srcDir = work.resolve("src")
            val clsDir = work.resolve("cls")
            Files.createDirectories(clsDir)
            val srcFiles = sources.map { (rel, body) ->
                val f = srcDir.resolve(rel)
                Files.createDirectories(f.parent)
                Files.writeString(f, body)
                f.toString()
            }
            assertEquals(0, javac.run(null, null, null, "-d", clsDir.toString(), *srcFiles.toTypedArray()))
            java.util.jar.JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
                Files.walk(clsDir).use { s ->
                    s.filter { Files.isRegularFile(it) }.forEach { cls ->
                        jos.putNextEntry(java.util.jar.JarEntry(clsDir.relativize(cls).toString().replace('\\', '/')))
                        jos.write(Files.readAllBytes(cls))
                        jos.closeEntry()
                    }
                }
            }
        }
        val srcJar = temp.resolve("reg-1201.jar")
        val dstJar = temp.resolve("reg-1192.jar")
        buildJar(
            srcJar,
            mapOf(
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item OAK_PLANKS = new Item(); public static final Item CHERRY_PLANKS = new Item(); }",
                "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
                "net/minecraft/world/level/biome/Biomes.java" to "package net.minecraft.world.level.biome; import net.minecraft.resources.ResourceKey; public class Biomes { public static final ResourceKey<Biome> PLAINS = new ResourceKey<>(); public static final ResourceKey<Biome> CHERRY_GROVE = new ResourceKey<>(); }",
            ),
        )
        buildJar(
            dstJar,
            mapOf(
                "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item OAK_PLANKS = new Item(); }",
                "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
                "net/minecraft/world/level/biome/Biomes.java" to "package net.minecraft.world.level.biome; import net.minecraft.resources.ResourceKey; public class Biomes { public static final ResourceKey<Biome> PLAINS = new ResourceKey<>(); }",
            ),
        )
        val lock = temp.resolve("reg-lock.json")
        Files.writeString(lock, """{"schema":"modporter.sdk-pair.v1","route":"forge-1.20.1-to-forge-1.19.2","source":{"path":"reg-1201.jar","sha256":"${sha(srcJar)}"},"target":{"path":"reg-1192.jar","sha256":"${sha(dstJar)}"},"sourceClasspath":[],"targetClasspath":[]}""")
        val route = assertNotNull(MigrationRoutes.get("forge-1.20.1-to-forge-1.19.2"))
        val ctx = Forge1201BackportSdkContext(sdkPair = SdkPair.resolve(lock, MigrationEngine.context(MigrationRoutes.planner.plan(route.source, route.target), allowExperimental = true)))
        val pass = Forge1201ToForge1192ResourcePass(ctx)

        val proj = temp.resolve("reg-proj")
        val res = proj.resolve("src/main/resources")
        Files.createDirectories(res.resolve("data/demo/recipes"))
        Files.createDirectories(res.resolve("data/demo/tags/worldgen/biome"))
        Files.writeString(res.resolve("data/demo/recipes/ok.json"), """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:oak_planks"}],"result":{"item":"minecraft:oak_planks"}}""")
        Files.writeString(res.resolve("data/demo/recipes/bad.json"), """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:cherry_planks"}],"result":{"item":"minecraft:oak_planks"}}""")
        Files.writeString(res.resolve("data/demo/recipes/bad_bare.json"), """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"cherry_planks"}],"result":{"item":"oak_planks"}}""")
        Files.writeString(res.resolve("data/demo/tags/worldgen/biome/optional_ok.json"), """{"values":["minecraft:plains",{"id":"minecraft:cherry_grove","required":false}]}""")
        Files.writeString(res.resolve("data/demo/tags/worldgen/biome/required_bad.json"), """{"values":["minecraft:cherry_grove"]}""")

        val analyzed = pass.analyze(proj)
        assertEquals(3, analyzed.errors.size, "Unexpected errors: ${analyzed.errors}")
        assertTrue(analyzed.errors.any { "bad.json" in it && "minecraft:cherry_planks" in it })
        assertTrue(analyzed.errors.any { "bad_bare.json" in it && "minecraft:cherry_planks" in it })
        assertTrue(analyzed.errors.any { "required_bad.json" in it && "minecraft:cherry_grove" in it })
        // Ensure zero recipes were deleted or rewritten
        assertTrue("cherry_planks" in Files.readString(res.resolve("data/demo/recipes/bad.json")))
        assertTrue("cherry_planks" in Files.readString(res.resolve("data/demo/recipes/bad_bare.json")))
    }

    @Test fun `basedrum allows noOcclusion while chime stays refused`() {
        val file = temp.resolve("StoneNoOcc.java")
        val okSrc = """
            package test;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
            public class StoneNoOcc {
                BlockBehaviour.Properties p = BlockBehaviour.Properties.of().instrument(NoteBlockInstrument.BASEDRUM).noOcclusion();
            }
        """.trimIndent()
        val okOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("Material.STONE" in updated && ".noOcclusion()" in updated, updated)

        val badSrc = okSrc.replace("BASEDRUM", "CHIME")
        val badOut = Forge1201EntityWorldBlockRewriters.rewrite(file, parser.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(badOut.refusals.isNotEmpty())
    }

    @Test fun `standalone LootParams lowers when unseeded and refuses direct ctor and seeded LootTable calls`() {
        val file = temp.resolve("LootUse.java")
        val okSrc = """
            package test;
            import net.minecraft.world.level.storage.loot.LootParams;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
            public class LootUse {
                Object use(LootTable table, LootParams params, LootContextParam<Object> p) {
                    table.getRandomItems(params, stack -> {});
                    Object opt = params.getOptionalParameter(p);
                    return params.getParameter(p);
                }
            }
        """.trimIndent()
        val okOut = Forge1201LootAndRecipeRewriters.rewrite(file, okSrc, parser.parse(okSrc).result.orElseThrow())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        val updated = assertNotNull(okOut.updatedSource)
        assertTrue("LootContext params" in updated && "getParamOrNull(p)" in updated && "getParam(p)" in updated, updated)

        val seededSrc = """
            package test;
            import net.minecraft.world.Container;
            import net.minecraft.world.level.storage.loot.LootParams;
            import net.minecraft.world.level.storage.loot.LootTable;
            public class LootSeeded {
                void use(LootTable table, Container c, LootParams params, long seed) {
                    table.fill(c, params, seed);
                }
            }
        """.trimIndent()
        val seededOut = Forge1201LootAndRecipeRewriters.rewrite(file, seededSrc, parser.parse(seededSrc).result.orElseThrow())
        assertTrue(seededOut.refusals.any { "Seeded" in it.reason }, "${seededOut.refusals}")
        assertNull(seededOut.updatedSource)

        val ctorSrc = """
            package test;
            import net.minecraft.world.level.storage.loot.LootParams;
            public class LootCtor {
                Object make() { return new LootParams(null, null, null, 0f); }
            }
        """.trimIndent()
        val ctorOut = Forge1201LootAndRecipeRewriters.rewrite(file, ctorSrc, parser.parse(ctorSrc).result.orElseThrow())
        assertTrue(ctorOut.refusals.any { "constructor" in it.reason }, "${ctorOut.refusals}")
        assertNull(ctorOut.updatedSource)
    }

    @Test fun `12-arg ServerLevel ctor drops trailing randomSequences while standalone call stays refused`() {
        val slDir = temp.resolve("sl-src")
        Files.createDirectories(slDir.resolve("net/minecraft/server/level"))
        Files.writeString(
            slDir.resolve("net/minecraft/server/level/ServerLevel.java"),
            "package net.minecraft.server.level; public class ServerLevel { public Object getRandomSequences() { return null; } }",
        )
        val slSolver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver(true),
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(slDir),
        )
        val slParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(slSolver)))
        val okSrc = """
            package test;
            import net.minecraft.server.level.ServerLevel;
            public class MakeLevel {
                ServerLevel make(ServerLevel parent) {
                    return new ServerLevel(null, null, null, null, null, null, null, false, 0L, null, false, parent.getRandomSequences());
                }
            }
        """.trimIndent()
        val okOut = Forge1201WorldAndGameTestRewriters.rewrite(temp.resolve("MakeLevel.java"), slParser.parse(okSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(okOut.refusals.isEmpty(), "Unexpected refusals: ${okOut.refusals}")
        assertFalse("getRandomSequences" in assertNotNull(okOut.updatedSource))

        val badSrc = """
            package test;
            import net.minecraft.server.level.ServerLevel;
            public class ReadSeq {
                Object read(ServerLevel parent) { return parent.getRandomSequences(); }
            }
        """.trimIndent()
        val badOut = Forge1201WorldAndGameTestRewriters.rewrite(temp.resolve("ReadSeq.java"), slParser.parse(badSrc).result.orElseThrow(), Forge1201BackportSdkContext())
        assertTrue(badOut.refusals.any { "getRandomSequences" in it.reason }, "${badOut.refusals}")
    }

    @Test fun `target-name shadowing emits FQN without conflicting import and refuses when package root is also shadowed`() {
        val ctx = Forge1201BackportSdkContext()

        // (a) Exact reproducer: checks/OldTargetName.java
        val oldTargetFile = temp.resolve("checks/OldTargetName.java")
        val oldTargetSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class OldTargetName {
                static class MaterialColor {}
                public Object check() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val oldTargetOut = Forge1201TypeAndMemberRewriters.rewrite(oldTargetFile, parser.parse(oldTargetSrc).result.orElseThrow(), ctx)
        assertTrue(oldTargetOut.refusals.isEmpty(), "${oldTargetOut.refusals}")
        val oldTargetUpd = assertNotNull(oldTargetOut.updatedSource)
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in oldTargetUpd, oldTargetUpd)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in oldTargetUpd, oldTargetUpd)
        assertFalse("import net.minecraft.world.level.material.MaterialColor;" in oldTargetUpd, oldTargetUpd)

        // (b) Semantic-corruption trap: nested MaterialColor also defines GRASS
        val trapSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class NestedGrassShadow {
                static class MaterialColor { public static final Object GRASS = "wrong"; }
                public Object check() { return MapColor.GRASS; }
                public Object user() { return MaterialColor.GRASS; }
            }
        """.trimIndent()
        val trapOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/NestedGrassShadow.java"), parser.parse(trapSrc).result.orElseThrow(), ctx)
        assertTrue(trapOut.refusals.isEmpty(), "${trapOut.refusals}")
        val trapUpd = assertNotNull(trapOut.updatedSource)
        assertTrue("return net.minecraft.world.level.material.MaterialColor.GRASS;" in trapUpd, trapUpd)
        assertTrue("return MaterialColor.GRASS;" in trapUpd, trapUpd)

        // (c) Same-package shadowing with ProjectTypeIndex AND standalone sibling scan
        val spPkgDir = temp.resolve("checks/samepkg")
        Files.createDirectories(spPkgDir)
        val spColorFile = spPkgDir.resolve("MaterialColor.java")
        val spColorSrc = """
            package checks.samepkg;
            public class MaterialColor { public static final String USER_TAG = "user"; }
        """.trimIndent()
        Files.writeString(spColorFile, spColorSrc)
        val spUserFile = spPkgDir.resolve("SamePkgShadow.java")
        val spUserSrc = """
            package checks.samepkg;
            import net.minecraft.world.level.material.MapColor;
            public class SamePkgShadow {
                public Object check() { return MapColor.GRASS; }
                public Object user() { return MaterialColor.USER_TAG; }
            }
        """.trimIndent()
        Files.writeString(spUserFile, spUserSrc)
        val spIndex = Forge1201NameResolution.ProjectTypeIndex.fromUnits(
            listOf(parser.parse(spColorSrc).result.orElseThrow(), parser.parse(spUserSrc).result.orElseThrow()),
        )
        val spOut = Forge1201TypeAndMemberRewriters.rewrite(spUserFile, parser.parse(spUserSrc).result.orElseThrow(), ctx, spIndex)
        assertTrue(spOut.refusals.isEmpty(), "${spOut.refusals}")
        val spUpd = assertNotNull(spOut.updatedSource)
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in spUpd, spUpd)
        assertFalse("import net.minecraft.world.level.material.MaterialColor;" in spUpd, spUpd)
        assertTrue("MaterialColor.USER_TAG" in spUpd, spUpd)

        // Standalone sibling scan (projectTypeIndex == null) also catches same-package MaterialColor
        val spSiblingOut = Forge1201TypeAndMemberRewriters.rewrite(spUserFile, parser.parse(spUserSrc).result.orElseThrow(), ctx, null)
        assertTrue(spSiblingOut.refusals.isEmpty(), "${spSiblingOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(spSiblingOut.updatedSource))

        // Second file in same package using ONLY MapColor.GRASS must still use FQN
        val spOnlyMcFile = spPkgDir.resolve("OnlyMapColor.java")
        val spOnlyMcSrc = """
            package checks.samepkg;
            import net.minecraft.world.level.material.MapColor;
            public class OnlyMapColor {
                public Object check() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val spOnlyMcOut = Forge1201TypeAndMemberRewriters.rewrite(spOnlyMcFile, parser.parse(spOnlyMcSrc).result.orElseThrow(), ctx, spIndex)
        assertTrue(spOnlyMcOut.refusals.isEmpty(), "${spOnlyMcOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(spOnlyMcOut.updatedSource))

        // (d) Explicit import, wildcard import, and local variable shadowing
        val impShadowSrc = """
            package checks.imp;
            import checks.samepkg.MaterialColor;
            import net.minecraft.world.level.material.MapColor;
            public class ImportShadow {
                public Object check() { return MapColor.GRASS; }
                public Object user() { return MaterialColor.USER_TAG; }
            }
        """.trimIndent()
        val impShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/imp/ImportShadow.java"), parser.parse(impShadowSrc).result.orElseThrow(), ctx, spIndex)
        assertTrue(impShadowOut.refusals.isEmpty(), "${impShadowOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(impShadowOut.updatedSource))

        val wcShadowSrc = """
            package checks.imp;
            import checks.samepkg.*;
            import net.minecraft.world.level.material.MapColor;
            public class WildcardShadow {
                public Object check() { return MapColor.GRASS; }
                public Object user() { return MaterialColor.USER_TAG; }
            }
        """.trimIndent()
        val wcShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/imp/WildcardShadow.java"), parser.parse(wcShadowSrc).result.orElseThrow(), ctx, spIndex)
        assertTrue(wcShadowOut.refusals.isEmpty(), "${wcShadowOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(wcShadowOut.updatedSource))

        val varShadowSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class VarShadow {
                public Object check() {
                    Object MaterialColor = null;
                    return MaterialColor != null ? MaterialColor : MapColor.GRASS;
                }
            }
        """.trimIndent()
        val varShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/VarShadow.java"), parser.parse(varShadowSrc).result.orElseThrow(), ctx)
        assertTrue(varShadowOut.refusals.isEmpty(), "${varShadowOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(varShadowOut.updatedSource))

        // (e) Wildcard source import with nested MaterialColor
        val srcWildcardSrc = """
            package checks;
            import net.minecraft.world.level.material.*;
            public class SrcWildcard {
                static class MaterialColor {}
                public Object check() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val srcWildcardOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/SrcWildcard.java"), parser.parse(srcWildcardSrc).result.orElseThrow(), ctx)
        assertTrue(srcWildcardOut.refusals.isEmpty(), "${srcWildcardOut.refusals}")
        assertTrue("net.minecraft.world.level.material.MaterialColor.GRASS" in assertNotNull(srcWildcardOut.updatedSource))

        // (f) Cross-rewriter target-name shadows emit FQNs cleanly
        val armorSrc = """
            package checks;
            import net.minecraft.world.item.ArmorItem;
            public class ArmorShadow {
                static class EquipmentSlot {}
                Object s() { return ArmorItem.Type.HELMET; }
            }
        """.trimIndent()
        val armorOut = Forge1201BlockAndItemRewriters.rewrite(temp.resolve("checks/ArmorShadow.java"), parser.parse(armorSrc).result.orElseThrow(), ctx)
        assertTrue(armorOut.refusals.isEmpty(), "${armorOut.refusals}")
        assertTrue("net.minecraft.world.entity.EquipmentSlot.HEAD" in assertNotNull(armorOut.updatedSource))

        val lootOrSrc = """
            package checks;
            import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
            public class LootOrShadow {
                static class AlternativeLootItemCondition {}
                Object c() { return AnyOfCondition.anyOf(); }
            }
        """.trimIndent()
        val lootOrOut = Forge1201LootAndRecipeRewriters.rewrite(temp.resolve("checks/LootOrShadow.java"), lootOrSrc, parser.parse(lootOrSrc).result.orElseThrow(), ctx)
        assertTrue(lootOrOut.refusals.isEmpty(), "${lootOrOut.refusals}")
        assertTrue("net.minecraft.world.level.storage.loot.predicates.AlternativeLootItemCondition.alternative()" in assertNotNull(lootOrOut.updatedSource))

        val lootCtxSrc = """
            package checks;
            import net.minecraft.world.level.storage.loot.LootParams;
            public class LootCtxShadow {
                static class LootContext {}
                Object c(LootParams.Builder b) { return b; }
            }
        """.trimIndent()
        val lootCtxOut = Forge1201LootAndRecipeRewriters.rewrite(temp.resolve("checks/LootCtxShadow.java"), lootCtxSrc, parser.parse(lootCtxSrc).result.orElseThrow(), ctx)
        assertTrue(lootCtxOut.refusals.isEmpty(), "${lootCtxOut.refusals}")
        assertTrue("net.minecraft.world.level.storage.loot.LootContext.Builder b" in assertNotNull(lootCtxOut.updatedSource))

        val dgSrc = """
            package checks;
            import net.minecraft.data.PackOutput;
            public class DgShadow {
                static class DataGenerator {}
                Object f(PackOutput p) { return p; }
            }
        """.trimIndent()
        val dgOut = Forge1201DatagenAndGameplayRewriters.rewrite(temp.resolve("checks/DgShadow.java"), parser.parse(dgSrc).result.orElseThrow(), ctx)
        assertTrue(dgOut.refusals.isEmpty(), "${dgOut.refusals}")
        assertTrue("net.minecraft.data.DataGenerator p" in assertNotNull(dgOut.updatedSource))

        val guiSrc = """
            package checks;
            import net.minecraft.client.gui.GuiGraphics;
            public class GuiShadow {
                static class PoseStack {}
                static class GuiComponent {}
                void draw(GuiGraphics g, Object font) { g.fill(0, 0, 1, 1, 0); }
            }
        """.trimIndent()
        val guiOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("checks/GuiShadow.java"), parser.parse(guiSrc).result.orElseThrow(), ctx)
        assertTrue(guiOut.refusals.isEmpty(), "${guiOut.refusals}")
        val guiUpd = assertNotNull(guiOut.updatedSource)
        assertTrue("com.mojang.blaze3d.vertex.PoseStack g" in guiUpd, guiUpd)
        assertTrue("net.minecraft.client.gui.GuiComponent.fill(" in guiUpd, guiUpd)

        val renderableSrc = """
            package checks;
            import net.minecraft.client.gui.components.Renderable;
            public class WidgetShadow implements Renderable {
                static class Widget {}
            }
        """.trimIndent()
        val renderableOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/WidgetShadow.java"), parser.parse(renderableSrc).result.orElseThrow(), ctx)
        assertTrue(renderableOut.refusals.isEmpty(), "${renderableOut.refusals}")
        assertTrue("implements net.minecraft.client.gui.components.Widget" in assertNotNull(renderableOut.updatedSource))

        val displaySrc = """
            package checks;
            import net.minecraft.world.item.ItemDisplayContext;
            public class DisplayShadow {
                static class ItemTransforms {}
                ItemDisplayContext c() { return ItemDisplayContext.GUI; }
            }
        """.trimIndent()
        val displayOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/DisplayShadow.java"), parser.parse(displaySrc).result.orElseThrow(), ctx)
        assertTrue(displayOut.refusals.isEmpty(), "${displayOut.refusals}")
        assertTrue("net.minecraft.client.renderer.block.model.ItemTransforms.TransformType" in assertNotNull(displayOut.updatedSource))

        val bpShadowSrc = """
            package checks;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.material.MapColor;
            public class PropsShadow {
                static class Material {}
                static class MaterialColor {}
                BlockBehaviour.Properties p = BlockBehaviour.Properties.of().mapColor(MapColor.GRASS);
            }
        """.trimIndent()
        val bpShadowOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/PropsShadow.java"), parser.parse(bpShadowSrc).result.orElseThrow(), ctx)
        assertTrue(bpShadowOut.refusals.isEmpty(), "${bpShadowOut.refusals}")
        val bpShadowUpd = assertNotNull(bpShadowOut.updatedSource)
        assertTrue("new net.minecraft.world.level.material.Material(net.minecraft.world.level.material.MaterialColor.GRASS" in bpShadowUpd, bpShadowUpd)

        // (g) Negative refusals when root package segment is ALSO shadowed
        val negNetVar = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class NegNetVar {
                static class MaterialColor {}
                public Object check(int net) { return MapColor.GRASS; }
            }
        """.trimIndent()
        val negNetVarOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/NegNetVar.java"), parser.parse(negNetVar).result.orElseThrow(), ctx)
        assertTrue(negNetVarOut.refusals.isNotEmpty(), "Expected refusal when both MaterialColor and net are shadowed")
        assertNull(negNetVarOut.updatedSource)

        val negNetType = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class NegNetType {
                static class MaterialColor {}
                static class net {}
                MapColor c;
            }
        """.trimIndent()
        val negNetTypeOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/NegNetType.java"), parser.parse(negNetType).result.orElseThrow(), ctx)
        assertTrue(negNetTypeOut.refusals.isNotEmpty())
        assertNull(negNetTypeOut.updatedSource)

        val negComFqn = """
            package checks;
            public class NegComFqn {
                Object make(int com) {
                    org.joml.Quaternionf q = new org.joml.Quaternionf();
                    return q;
                }
            }
        """.trimIndent()
        val negComFqnOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/NegComFqn.java"), parser.parse(negComFqn).result.orElseThrow(), ctx)
        assertTrue(negComFqnOut.refusals.isNotEmpty(), "Expected refusal when com is shadowed on org.joml.Quaternionf")
        assertNull(negComFqnOut.updatedSource)
    }

    @Test fun `custom nested BlockPos containing is preserved untouched while ambiguous shadow stays refused`() {
        val ctx = Forge1201BackportSdkContext()

        // Unrelated nested BlockPos with explicit net.minecraft.core.BlockPos import -> untouched, 0 changes, 0 refusals
        val customExplicit = """
            package checks;
            import net.minecraft.core.BlockPos;
            public class CustomBlockPosContaining {
                static class BlockPos {
                    public static String containing(double x, double y, double z) { return "user-pos"; }
                }
                public String check() { return BlockPos.containing(1.0, 2.0, 3.0); }
            }
        """.trimIndent()
        val ceOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/CustomBlockPosContaining.java"), parser.parse(customExplicit).result.orElseThrow(), ctx)
        assertTrue(ceOut.refusals.isEmpty(), "${ceOut.refusals}")
        assertTrue(ceOut.changes.isEmpty(), "${ceOut.changes}")
        assertNull(ceOut.updatedSource)

        // Wildcard import + unrelated nested BlockPos -> untouched
        val customWildcard = customExplicit.replace("import net.minecraft.core.BlockPos;", "import net.minecraft.core.*;")
        val cwOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/CustomWild.java"), parser.parse(customWildcard).result.orElseThrow(), ctx)
        assertTrue(cwOut.refusals.isEmpty(), "${cwOut.refusals}")
        assertTrue(cwOut.changes.isEmpty(), "${cwOut.changes}")
        assertNull(cwOut.updatedSource)

        // Mixed file: Inner declares nested BlockPos.containing, Outer calls MC BlockPos.containing
        val mixedSrc = """
            package checks;
            import net.minecraft.core.BlockPos;
            public class MixedBlockPos {
                static class Inner {
                    static class BlockPos {
                        public static String containing(double x, double y, double z) { return "inner"; }
                    }
                    String user() { return BlockPos.containing(1.0, 2.0, 3.0); }
                }
                BlockPos mc(double x, double y, double z) { return BlockPos.containing(x, y, z); }
            }
        """.trimIndent()
        val mixOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/MixedBlockPos.java"), parser.parse(mixedSrc).result.orElseThrow(), ctx)
        assertTrue(mixOut.refusals.isEmpty(), "${mixOut.refusals}")
        val mixUpd = assertNotNull(mixOut.updatedSource)
        assertTrue("return BlockPos.containing(1.0, 2.0, 3.0);" in mixUpd, mixUpd)
        assertTrue("return new BlockPos(x, y, z);" in mixUpd, mixUpd)

        // Ambiguous shadow (no matching static containing method) -> still refused!
        val ambigSrc = """
            package checks;
            import net.minecraft.core.BlockPos;
            public class AmbigBlockPos {
                static class BlockPos {}
                Object bad(double x, double y, double z) { return BlockPos.containing(x, y, z); }
            }
        """.trimIndent()
        val ambigOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/AmbigBlockPos.java"), parser.parse(ambigSrc).result.orElseThrow(), ctx)
        assertTrue(ambigOut.refusals.any { it.ruleId == Forge1201EntityWorldBlockRewriters.RULE_BLOCKPOS_CONTAINING })
        assertNull(ambigOut.updatedSource)
    }

    @Test fun `lexical source-name shadowing handles ShadowedColor, mixed scopes, type params, FQN, header vs body, and refuses ambiguity`() {
        val ctx = Forge1201BackportSdkContext()

        // 1. Exact reproducer: checks/ShadowedColor.java
        val scFile = temp.resolve("checks/ShadowedColor.java")
        val scSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class ShadowedColor {
                static class MapColor { int foo; }
                public MapColor test(){ return new MapColor(); }
            }
        """.trimIndent()
        val scOut = Forge1201TypeAndMemberRewriters.rewrite(scFile, parser.parse(scSrc).result.orElseThrow(), ctx)
        assertTrue(scOut.refusals.isEmpty(), "${scOut.refusals}")
        val scUpd = assertNotNull(scOut.updatedSource)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in scUpd, scUpd)
        assertTrue("static class MapColor" in scUpd && "int foo;" in scUpd, scUpd)
        assertTrue("public MapColor test()" in scUpd && "return new MapColor();" in scUpd, scUpd)
        assertFalse("MaterialColor" in scUpd, scUpd)

        // Verify ValidationPass reports 0 forbidden-import errors on migrated ShadowedColor.java
        val valProj = temp.resolve("val-shadowed-color")
        val valJava = valProj.resolve("src/main/java/checks/ShadowedColor.java")
        Files.createDirectories(valJava.parent)
        Files.writeString(valJava, scUpd)
        val valRes = Forge1201ToForge1192ValidationPass(ctx).analyze(valProj)
        assertTrue(valRes.errors.isEmpty(), "Unexpected validation errors: ${valRes.errors}")

        // 2. Same-file mixed nested shadow + real MC reference
        val mixNestedSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class MixedNestedMapColor {
                static class Inner {
                    static class MapColor { int foo; }
                    public MapColor user() { return new MapColor(); }
                }
                public MapColor game() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val mixNestedOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/MixedNestedMapColor.java"), parser.parse(mixNestedSrc).result.orElseThrow(), ctx)
        assertTrue(mixNestedOut.refusals.isEmpty(), "${mixNestedOut.refusals}")
        val mixNestedUpd = assertNotNull(mixNestedOut.updatedSource)
        assertTrue("import net.minecraft.world.level.material.MaterialColor;" in mixNestedUpd, mixNestedUpd)
        assertTrue("public MapColor user()" in mixNestedUpd && "return new MapColor();" in mixNestedUpd, mixNestedUpd)
        assertTrue("public MaterialColor game()" in mixNestedUpd && "return MaterialColor.GRASS;" in mixNestedUpd, mixNestedUpd)

        // 3. Mixed nested source shadow + outer target-name shadow -> FQN for MC, user untouched
        val mixBothSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class MixedNestedPlusTargetShadow {
                static class MaterialColor {}
                static class Inner {
                    static class MapColor { int foo; }
                    public MapColor user() { return new MapColor(); }
                }
                public Object game() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val mixBothOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/MixedNestedPlusTargetShadow.java"), parser.parse(mixBothSrc).result.orElseThrow(), ctx)
        assertTrue(mixBothOut.refusals.isEmpty(), "${mixBothOut.refusals}")
        val mixBothUpd = assertNotNull(mixBothOut.updatedSource)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in mixBothUpd, mixBothUpd)
        assertFalse("import net.minecraft.world.level.material.MaterialColor;" in mixBothUpd, mixBothUpd)
        assertTrue("public MapColor user()" in mixBothUpd && "return new MapColor();" in mixBothUpd, mixBothUpd)
        assertTrue("return net.minecraft.world.level.material.MaterialColor.GRASS;" in mixBothUpd, mixBothUpd)

        // 4. Two top-level classes in same file: Outer with nested MapColor + package-private Sibling using MC MapColor
        val twoTopSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class TwoTopOuter {
                static class MapColor { int x; }
                public MapColor user() { return new MapColor(); }
            }
            class TwoTopSibling {
                public MapColor game() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val twoTopOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/TwoTopOuter.java"), parser.parse(twoTopSrc).result.orElseThrow(), ctx)
        assertTrue(twoTopOut.refusals.isEmpty(), "${twoTopOut.refusals}")
        val twoTopUpd = assertNotNull(twoTopOut.updatedSource)
        assertTrue("public MapColor user()" in twoTopUpd && "return new MapColor();" in twoTopUpd, twoTopUpd)
        assertTrue("public MaterialColor game()" in twoTopUpd && "return MaterialColor.GRASS;" in twoTopUpd, twoTopUpd)

        // 5. Method-level and class-level type parameters <MapColor>
        val tpMethodSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class TypeParamMapColor {
                public <MapColor> MapColor identity(MapColor value) { return value; }
                public MapColor game() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val tpMethodOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/TypeParamMapColor.java"), parser.parse(tpMethodSrc).result.orElseThrow(), ctx)
        assertTrue(tpMethodOut.refusals.isEmpty(), "${tpMethodOut.refusals}")
        val tpMethodUpd = assertNotNull(tpMethodOut.updatedSource)
        assertTrue("public <MapColor> MapColor identity(MapColor value)" in tpMethodUpd, tpMethodUpd)
        assertTrue("public MaterialColor game()" in tpMethodUpd && "return MaterialColor.GRASS;" in tpMethodUpd, tpMethodUpd)

        val tpClassSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class ClassTypeParamOnly<MapColor> {
                private MapColor value;
                public MapColor get() { return value; }
            }
        """.trimIndent()
        val tpClassOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/ClassTypeParamOnly.java"), parser.parse(tpClassSrc).result.orElseThrow(), ctx)
        assertTrue(tpClassOut.refusals.isEmpty(), "${tpClassOut.refusals}")
        val tpClassUpd = assertNotNull(tpClassOut.updatedSource)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in tpClassUpd, tpClassUpd)
        assertTrue("ClassTypeParamOnly<MapColor>" in tpClassUpd && "private MapColor value;" in tpClassUpd, tpClassUpd)
        assertFalse("MaterialColor" in tpClassUpd, tpClassUpd)

        // 6. Explicit FQN alongside shadowed nested MapColor (and negative when net is shadowed)
        val fqnShadowSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class FqnWithShadowedMapColor {
                static class MapColor { int foo; }
                public MapColor user() { return new MapColor(); }
                public Object game() { return net.minecraft.world.level.material.MapColor.GRASS; }
            }
        """.trimIndent()
        val fqnShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/FqnWithShadowedMapColor.java"), parser.parse(fqnShadowSrc).result.orElseThrow(), ctx)
        assertTrue(fqnShadowOut.refusals.isEmpty(), "${fqnShadowOut.refusals}")
        val fqnShadowUpd = assertNotNull(fqnShadowOut.updatedSource)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in fqnShadowUpd, fqnShadowUpd)
        assertTrue("public MapColor user()" in fqnShadowUpd && "return new MapColor();" in fqnShadowUpd, fqnShadowUpd)
        assertTrue("return net.minecraft.world.level.material.MaterialColor.GRASS;" in fqnShadowUpd, fqnShadowUpd)

        val fqnNetShadowSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class FqnWithShadowedNet {
                static class MapColor { int foo; }
                public MapColor user() { return new MapColor(); }
                public Object game(int net) { return net.minecraft.world.level.material.MapColor.GRASS; }
            }
        """.trimIndent()
        val fqnNetShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/FqnWithShadowedNet.java"), parser.parse(fqnNetShadowSrc).result.orElseThrow(), ctx)
        assertTrue(fqnNetShadowOut.refusals.isNotEmpty(), "Expected refusal when net is shadowed on FQN MapColor")

        // 7. Class header implements Renderable outside nested static class Renderable body
        val headerVsBodySrc = """
            package checks;
            import net.minecraft.client.gui.components.Renderable;
            public class HeaderVsBodyRenderable implements Renderable {
                static class Renderable { int tag; }
                public Renderable user() { return new Renderable(); }
            }
        """.trimIndent()
        val hvbOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/HeaderVsBodyRenderable.java"), parser.parse(headerVsBodySrc).result.orElseThrow(), ctx)
        assertTrue(hvbOut.refusals.isEmpty(), "${hvbOut.refusals}")
        val hvbUpd = assertNotNull(hvbOut.updatedSource)
        assertTrue("implements Widget" in hvbUpd, hvbUpd)
        assertTrue("static class Renderable" in hvbUpd && "public Renderable user()" in hvbUpd && "return new Renderable();" in hvbUpd, hvbUpd)

        // 8. Nested shadow with own static member, static import coexistence, local class, parameter shadow
        val ownStaticSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class OwnStaticMapColor {
                static class MapColor {
                    public static final int CUSTOM = 1;
                    public static MapColor make() { return new MapColor(); }
                }
                public int c() { return MapColor.CUSTOM; }
                public MapColor m() { return MapColor.make(); }
            }
        """.trimIndent()
        val ownStaticOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/OwnStaticMapColor.java"), parser.parse(ownStaticSrc).result.orElseThrow(), ctx)
        assertTrue(ownStaticOut.refusals.isEmpty(), "${ownStaticOut.refusals}")
        val ownStaticUpd = assertNotNull(ownStaticOut.updatedSource)
        assertFalse("import net.minecraft.world.level.material.MapColor;" in ownStaticUpd, ownStaticUpd)
        assertTrue("return MapColor.CUSTOM;" in ownStaticUpd && "return MapColor.make();" in ownStaticUpd, ownStaticUpd)

        val staticImpSrc = """
            package checks;
            import static net.minecraft.world.level.material.MapColor.GRASS;
            public class StaticImportWithNested {
                static class MapColor {}
                public Object g() { return GRASS; }
            }
        """.trimIndent()
        val staticImpOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/StaticImportWithNested.java"), parser.parse(staticImpSrc).result.orElseThrow(), ctx)
        assertTrue(staticImpOut.refusals.isEmpty(), "${staticImpOut.refusals}")
        val staticImpUpd = assertNotNull(staticImpOut.updatedSource)
        assertTrue("import static net.minecraft.world.level.material.MaterialColor.GRASS;" in staticImpUpd, staticImpUpd)
        assertTrue("static class MapColor" in staticImpUpd, staticImpUpd)

        val localClassSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class LocalClassShadow {
                public void local() {
                    class MapColor {}
                    MapColor x = new MapColor();
                }
                public Object game() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val localClassOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/LocalClassShadow.java"), parser.parse(localClassSrc).result.orElseThrow(), ctx)
        assertTrue(localClassOut.refusals.isEmpty(), "${localClassOut.refusals}")
        val localClassUpd = assertNotNull(localClassOut.updatedSource)
        assertTrue("MapColor x = new MapColor();" in localClassUpd, localClassUpd)
        assertTrue("return MaterialColor.GRASS;" in localClassUpd, localClassUpd)

        val paramShadowSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class ParamShadow {
                public MapColor f(MapColor MapColor) { return MapColor; }
                public Object g() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val paramShadowOut = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/ParamShadow.java"), parser.parse(paramShadowSrc).result.orElseThrow(), ctx)
        assertTrue(paramShadowOut.refusals.isEmpty(), "${paramShadowOut.refusals}")
        val paramShadowUpd = assertNotNull(paramShadowOut.updatedSource)
        assertTrue("public MaterialColor f(MaterialColor MapColor)" in paramShadowUpd, paramShadowUpd)
        assertTrue("return MapColor;" in paramShadowUpd, paramShadowUpd)
        assertTrue("return MaterialColor.GRASS;" in paramShadowUpd, paramShadowUpd)

        // 9. Sibling rewriters remove provably unused 1.20.1 SDK imports when user class shadows
        val anyOfUserSrc = """
            package checks;
            import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
            public class ShadowedAnyOf {
                static class AnyOfCondition { int v; }
                AnyOfCondition make() { return new AnyOfCondition(); }
            }
        """.trimIndent()
        val anyOfUserOut = Forge1201LootAndRecipeRewriters.rewrite(temp.resolve("checks/ShadowedAnyOf.java"), anyOfUserSrc, parser.parse(anyOfUserSrc).result.orElseThrow(), ctx)
        assertTrue(anyOfUserOut.refusals.isEmpty(), "${anyOfUserOut.refusals}")
        assertFalse("import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;" in assertNotNull(anyOfUserOut.updatedSource))

        val ggUserSrc = """
            package checks;
            import net.minecraft.client.gui.GuiGraphics;
            public class ShadowedGuiGraphics {
                static class GuiGraphics { int v; }
                GuiGraphics make() { return new GuiGraphics(); }
            }
        """.trimIndent()
        val ggUserOut = Forge1201GuiAndClientRewriters.rewrite(temp.resolve("checks/ShadowedGuiGraphics.java"), parser.parse(ggUserSrc).result.orElseThrow(), ctx)
        assertTrue(ggUserOut.refusals.isEmpty(), "${ggUserOut.refusals}")
        assertFalse("import net.minecraft.client.gui.GuiGraphics;" in assertNotNull(ggUserOut.updatedSource))

        val brUserSrc = """
            package checks;
            import net.minecraft.core.registries.BuiltInRegistries;
            public class ShadowedBuiltInRegistries {
                static class BuiltInRegistries { public static final int X = 1; }
                int get() { return BuiltInRegistries.X; }
            }
        """.trimIndent()
        val brUserOut = Forge1201EntityWorldBlockRewriters.rewrite(temp.resolve("checks/ShadowedBuiltInRegistries.java"), parser.parse(brUserSrc).result.orElseThrow(), ctx)
        assertTrue(brUserOut.refusals.isEmpty(), "${brUserOut.refusals}")
        assertFalse("import net.minecraft.core.registries.BuiltInRegistries;" in assertNotNull(brUserOut.updatedSource))

        // 10. Negative ambiguous refusals (MUST refuse with updatedSource == null)
        val ambEmptyMember = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class AmbEmptyMember {
                static class MapColor {}
                public Object bad() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val a1 = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/AmbEmptyMember.java"), parser.parse(ambEmptyMember).result.orElseThrow(), ctx)
        assertTrue(a1.refusals.isNotEmpty() && a1.updatedSource == null, "Expected refusal for empty nested MapColor.GRASS")

        val ambExtMember = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class AmbExtMember {
                static class MapColor extends UnknownBase {}
                public Object bad() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val a2 = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/AmbExtMember.java"), parser.parse(ambExtMember).result.orElseThrow(), ctx)
        assertTrue(a2.refusals.isNotEmpty() && a2.updatedSource == null, "Expected refusal for extending nested MapColor.GRASS")

        val ambTpExpr = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class AmbTpExpr {
                public <MapColor> Object bad() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val a3 = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/AmbTpExpr.java"), parser.parse(ambTpExpr).result.orElseThrow(), ctx)
        assertTrue(a3.refusals.isNotEmpty() && a3.updatedSource == null, "Expected refusal for type param in expression position")

        val ambTpNew = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class AmbTpNew {
                public <MapColor> Object bad() { return new MapColor(); }
            }
        """.trimIndent()
        val a4 = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/AmbTpNew.java"), parser.parse(ambTpNew).result.orElseThrow(), ctx)
        assertTrue(a4.refusals.isNotEmpty() && a4.updatedSource == null, "Expected refusal for type param in new expression")

        val inhBaseSrc = """
            package checks;
            public class InhBase {
                public static class MapColor {}
            }
        """.trimIndent()
        val inhSubSrc = """
            package checks;
            import net.minecraft.world.level.material.MapColor;
            public class InhSub extends InhBase {
                public Object bad() { return MapColor.GRASS; }
            }
        """.trimIndent()
        val inhIdx = Forge1201NameResolution.ProjectTypeIndex.fromUnits(
            listOf(parser.parse(inhBaseSrc).result.orElseThrow(), parser.parse(inhSubSrc).result.orElseThrow()),
        )
        val a5 = Forge1201TypeAndMemberRewriters.rewrite(temp.resolve("checks/InhSub.java"), parser.parse(inhSubSrc).result.orElseThrow(), ctx, inhIdx)
        assertTrue(a5.refusals.isNotEmpty() && a5.updatedSource == null, "Expected refusal for unproved inherited member type MapColor")
    }

    @Test fun `tracked list creative tab collector lowers cleanly and refuses unprovable mutations`() {
        val parser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17),
        )
        val goodSrc = """
            package demo;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class DemoTrackedMod {
                private static final java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> MODPORTER_TAB_ITEMS_0 = new java.util.ArrayList<>();
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public DemoTrackedMod(IEventBus bus) {
                    modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, ITEMS.register("table", () -> new Item(new Item.Properties())));
                    bus.addListener(DemoTrackedMod::addCreativeTabContents);
                }
                private static <T extends net.minecraft.world.item.Item> net.minecraftforge.registries.RegistryObject<T> modporterTrackTabItem(java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> list, net.minecraftforge.registries.RegistryObject<T> obj) {
                    if (obj != null && !list.contains(obj)) {
                        list.add(obj);
                    }
                    return obj;
                }
                private static void addCreativeTabContents(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
                        for (net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item> _mpItem : MODPORTER_TAB_ITEMS_0) {
                            event.accept(_mpItem.get());
                        }
                    }
                }
            }
        """.trimIndent()
        val goodOut = Forge1201BlockAndItemRewriters.rewrite(
            temp.resolve("demo/DemoTrackedMod.java"),
            parser.parse(goodSrc).result.orElseThrow(),
        )
        assertTrue(goodOut.refusals.isEmpty(), goodOut.refusals.toString())
        val updated = assertNotNull(goodOut.updatedSource)
        assertTrue("CreativeModeTab.TAB_REDSTONE" in updated, updated)
        assertFalse("MODPORTER_TAB_ITEMS_0" in updated, updated)
        assertFalse("modporterTrackTabItem" in updated, updated)
        assertFalse("addCreativeTabContents" in updated, updated)

        val badSrc = """
            package demo;
            import net.minecraft.world.item.CreativeModeTabs;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class DemoTrackedBad {
                private static final java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> MODPORTER_TAB_ITEMS_0 = new java.util.ArrayList<>();
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "demo");
                public DemoTrackedBad(boolean flag) {
                    if (flag) {
                        modporterTrackTabItem(MODPORTER_TAB_ITEMS_0, ITEMS.register("table", () -> new Item(new Item.Properties())));
                    }
                    unknownSink(MODPORTER_TAB_ITEMS_0);
                }
                private static void unknownSink(Object o) {}
                private static <T extends net.minecraft.world.item.Item> net.minecraftforge.registries.RegistryObject<T> modporterTrackTabItem(java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> list, net.minecraftforge.registries.RegistryObject<T> obj) {
                    if (obj != null && !list.contains(obj)) {
                        list.add(obj);
                    }
                    return obj;
                }
                private static void addCreativeTabContents(BuildCreativeModeTabContentsEvent event) {
                    if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
                        for (net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item> _mpItem : MODPORTER_TAB_ITEMS_0) {
                            event.accept(_mpItem.get());
                        }
                    }
                }
            }
        """.trimIndent()
        val badOut = Forge1201BlockAndItemRewriters.rewrite(
            temp.resolve("demo/DemoTrackedBad.java"),
            parser.parse(badSrc).result.orElseThrow(),
        )
        assertTrue(badOut.refusals.isNotEmpty() && badOut.updatedSource == null, "Expected refusal for conditional/escaped tracker list")
    }
}
