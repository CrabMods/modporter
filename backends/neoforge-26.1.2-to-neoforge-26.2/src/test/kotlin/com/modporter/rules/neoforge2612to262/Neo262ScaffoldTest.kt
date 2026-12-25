package com.modporter.rules.neoforge2612to262

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo262ScaffoldTest {
    private fun context(): MigrationContext {
        val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-26.2"))
        return MigrationContext(
            route = route,
            source = PlatformProfiles.get(route.source),
            target = PlatformProfiles.get(route.target),
        )
    }

    @Test
    fun providerRegistersExactRouteAndRejectsWrongEndpoints() {
        val provider = Neo262RulePackProvider()
        assertEquals("neoforge2612-neoforge262", provider.id)
        val passes = provider.create(context(), PipelineOptions())
        assertEquals(3, passes.size)

        val wrongRoute = requireNotNull(MigrationRoutes.get("neoforge-1.21.1-to-neoforge-26.1.2"))
        val wrongCtx = MigrationContext(
            route = wrongRoute,
            source = PlatformProfiles.get(wrongRoute.source),
            target = PlatformProfiles.get(wrongRoute.target),
        )
        assertFailsWith<IllegalArgumentException> {
            provider.create(wrongCtx, PipelineOptions())
        }
    }

    @Test
    fun buildPassMigratesPropertiesScriptsAndLiteralToml(@TempDir dir: Path) {
        val tomlDir = dir.resolve("src/main/resources/META-INF").createDirectories()
        val templateDir = dir.resolve("src/main/templates/META-INF").createDirectories()
        dir.resolve("gradle.properties").writeText(
            """
            org.gradle.java.home=/opt/jdks/jdk25
            minecraft_version=26.1.2
            minecraft_version_range=[26.1.2]
            neo_version=26.1.2.126
            neo_version_range=[26.1.2.126,)
            mod_id=examplemod
            custom_version=26.1.2-custom
            """.trimIndent() + "\n"
        )
        dir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.148'
            }
            neoForge {
                version = '26.1.2.126'
            }
            """.trimIndent() + "\n"
        )
        tomlDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.examplemod]]
                modId="neoforge"
                versionRange="[26.1.2.126,)"
            [[dependencies.examplemod]]
                modId="minecraft"
                versionRange="[26.1.2]"
            [[dependencies.examplemod]]
                modId="otherlib"
                versionRange="[26.1.2,)"
            """.trimIndent() + "\n"
        )
        templateDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.${'$'}{mod_id}]]
                modId="minecraft"
                versionRange="${'$'}{minecraft_version_range}"
            """.trimIndent() + "\n"
        )

        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)

        val props = dir.resolve("gradle.properties").readText()
        assertFalse(props.contains("org.gradle.java.home"))
        assertTrue(props.contains("minecraft_version=26.2"))
        assertTrue(props.contains("minecraft_version_range=[26.2]"))
        assertTrue(props.contains("neo_version=26.2.0.95"))
        assertTrue(props.contains("neo_version_range=[26.2.0.95,)"))
        assertTrue(props.contains("custom_version=26.1.2-custom"))

        val build = dir.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.neoforged.moddev' version '2.0.151'"))
        assertTrue(build.contains("version = '26.2.0.95'"))

        dir.resolve("build.gradle").writeText("neoForge { version = '26.1.2.59-beta' }\n")
        val betaRes = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, betaRes.errorCount)
        assertTrue(dir.resolve("build.gradle").readText().contains("version = '26.2.0.95'"))

        val toml = tomlDir.resolve("neoforge.mods.toml").readText()
        assertTrue(toml.contains("versionRange=\"[26.2.0.95,)\""))
        assertTrue(toml.contains("versionRange=\"[26.2]\""))
        assertTrue(toml.contains("modId=\"otherlib\"\n    versionRange=\"[26.1.2,)\""))

        val templateToml = templateDir.resolve("neoforge.mods.toml").readText()
        assertTrue(templateToml.contains("versionRange=\"${'$'}{minecraft_version_range}\""))
    }

    @Test
    fun buildPassRefusesGradle8Wrapper(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.148' }\n")
        dir.resolve("gradle/wrapper").createDirectories().resolve("gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(1, res.refusals.size)
        assertEquals(Neo262BuildPass.RULE_WRAPPER_REFUSED, res.refusals.single().ruleId)
    }

    @Test
    fun resourcesPassMigratesPackFormatsAndRefusesMalformedJson(@TempDir dir: Path) {
        val resDir = dir.resolve("src/main/resources").createDirectories()
        val pack = resDir.resolve("pack.mcmeta")
        pack.writeText(
            """
            {
              "pack": {
                "description": "Test",
                "min_format": [84, 0],
                "max_format": [101, 1]
              }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val updated = pack.readText()
        assertTrue(updated.contains("88"))
        assertTrue(updated.contains("107"))

        pack.writeText("{not valid json")
        val bad = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(1, bad.refusals.size)
        assertEquals(Neo262ResourcesPass.RULE_PACK_MCMETA_REFUSED, bad.refusals.single().ruleId)
    }

    @Test
    fun apiPassParsesJava25AndLeavesUnrelatedSymbolsUntouched(@TempDir dir: Path) {
        val src = dir.resolve("src/main/java/example").createDirectories().resolve("Sample.java")
        val original = """
            package example;
            public class Sample {
                public String label() { return "unchanged"; }
            }
        """.trimIndent() + "\n"
        src.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, src.readText())
    }

    @Test
    fun apiPassMigratesTypesRegistryFieldsBlockPosAndGuiWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val migrated = pkg.resolve("Migrated.java")
        migrated.writeText(
            """
            package example;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.minecraft.advancements.criterion.ItemPredicate;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.monster.MagmaCube;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.phys.Vec3;
            public class Migrated {
                static class MyBox { Vec3 getCenter() { return Vec3.ZERO; } }
                public Object types(MagmaCube cube, ItemPredicate pred, VertexFormat.Mode mode) {
                    Object a = EntityType.CREEPER;
                    Object b = BlockEntityType.CHEST;
                    Object c = VertexFormat.Mode.QUADS;
                    Object s = Minecraft.getInstance().screen;
                    Minecraft.getInstance().gui.setOverlayMessage(null, false);
                    return s;
                }
                public Vec3 center(BlockPos pos) {
                    return pos.getCenter();
                }
                public Vec3 bottom(BlockPos pos) {
                    return pos.getBottomCenter();
                }
                public Vec3 unrelated(MyBox pos) {
                    return pos.getCenter();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = migrated.readText()
        assertTrue(out.contains("import net.minecraft.advancements.predicates.ItemPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.monster.cubemob.MagmaCube;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.EntityTypes;"), out)
        assertTrue(out.contains("import net.minecraft.world.level.block.entity.BlockEntityTypes;"), out)
        assertTrue(out.contains("import com.mojang.blaze3d.PrimitiveTopology;"), out)
        assertTrue(out.contains("EntityTypes.CREEPER"), out)
        assertTrue(out.contains("BlockEntityTypes.CHEST"), out)
        assertTrue(out.contains("PrimitiveTopology.QUADS"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.screen()"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.hud.setOverlayMessage(null, false)"), out)
        assertTrue(out.contains("Vec3.atCenterOf(pos)"), out)
        assertTrue(out.contains("Vec3.atBottomCenterOf(pos)"), out)
        // Negative control: shadowed local parameter `MyBox pos` MUST remain untouched!
        assertTrue(out.contains("public Vec3 unrelated(MyBox pos) {\n        return pos.getCenter();\n    }"), out)
    }

    @Test
    fun apiPassExplicitlyRefusesBreakingTypesWithoutLosslessMapping(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Breaking.java")
        val original = """
            package example;
            import com.mojang.blaze3d.textures.TextureFormat;
            import net.minecraft.util.Tuple;
            public class Breaking {
                public Tuple<String, TextureFormat> bad() { return null; }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == "neo262-refuse-texture-format" }, "Missing texture format refusal")
        assertTrue(res.refusals.any { it.ruleId == "neo262-refuse-tuple" }, "Missing tuple refusal")
        // Refused files must NOT be silently rewritten!
        assertEquals(original, file.readText())
    }

    @Test
    fun apiPassHandlesJava25PatternInstanceOfWithScreenRewriteAndBlockPosZero(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("PatternScreen.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.phys.Vec3;
            public class PatternScreen {
                public boolean check(Minecraft mc) {
                    if (mc.screen instanceof String s) {
                        return !s.isEmpty();
                    }
                    return false;
                }
                public Vec3 originCenter() {
                    return BlockPos.ZERO.getCenter();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("mc.gui.screen() instanceof String s"), out)
        assertTrue(out.contains("Vec3.atCenterOf(BlockPos.ZERO)"), out)
    }

    @Test
    fun buildPassMigratesModdevRepositoriesAndVersionCatalog(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' }\n")
        dir.resolve("settings.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev.repositories' version '2.0.134'
            }
            """.trimIndent() + "\n"
        )
        dir.resolve("gradle").createDirectories().resolve("libs.versions.toml").writeText(
            """
            [versions]
            minecraft = "26.1.2"
            neoforge = "26.1.2.78"
            moddev = "2.0.141"
            other = "1.0.0"
            """.trimIndent() + "\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertTrue(dir.resolve("settings.gradle").readText().contains("version '2.0.151'"))
        val catalog = dir.resolve("gradle/libs.versions.toml").readText()
        assertTrue(catalog.contains("minecraft = \"26.2\""), catalog)
        assertTrue(catalog.contains("neoforge = \"26.2.0.95\""), catalog)
        assertTrue(catalog.contains("moddev = \"2.0.151\""), catalog)
        assertTrue(catalog.contains("other = \"1.0.0\""), catalog)
    }

    @Test
    fun resourcesPassMigratesAccessTransformerTypesAndDescriptors(@TempDir dir: Path) {
        val metaInf = dir.resolve("src/main/resources/META-INF").createDirectories()
        val at = metaInf.resolve("accesstransformer.cfg")
        at.writeText(
            """
            # Kiwi AT example
            public net.minecraft.advancements.criterion.BlockPredicate matchesComponents(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/advancements/criterion/DataComponentMatchers;)Z
            public net.minecraft.world.entity.monster.Slime setSize(IZ)V # keep comment
            public net.minecraft.world.level.Level myUnrelatedField
            """.trimIndent() + "\n"
        )
        val res = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val out = at.readText()
        assertTrue(
            out.contains(
                "public net.minecraft.advancements.predicates.BlockPredicate matchesComponents(" +
                    "Lnet/minecraft/world/level/block/entity/BlockEntity;" +
                    "Lnet/minecraft/advancements/predicates/DataComponentMatchers;)Z"
            ),
            out,
        )
        assertTrue(out.contains("public net.minecraft.world.entity.monster.cubemob.Slime setSize(IZ)V # keep comment"), out)
        assertTrue(out.contains("public net.minecraft.world.level.Level myUnrelatedField"), out)
    }

    @Test
    fun apiPassMigratesThisFieldBlockPosCollectionsGuiToHudAndMobEffectWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("AdvancedMigration.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Gui;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.phys.Vec3;
            public class AdvancedMigration extends MobEffect {
                static class Holder { Vec3 getBottomCenter() { return Vec3.ZERO; } }
                private BlockPos targetPos;
                private Holder otherHolder;
                public AdvancedMigration() { super(null, 0); }
                public Vec3 viaThis() { return this.targetPos.getBottomCenter(); }
                public Vec3 unrelatedThis() { return this.otherHolder.getBottomCenter(); }
                public Object collections() {
                    Block a = Blocks.RED_BED;
                    Block b = Blocks.COPPER_BLOCK;
                    Block c = Blocks.WAXED_EXPOSED_COPPER;
                    Object d = Items.LIGHT_BLUE_DYE;
                    Object e = Items.OXIDIZED_CUT_COPPER_STAIRS;
                    return new Object[] { a, b, c, d, e };
                }
                public void ui(Minecraft mc, Gui.HeartType heart) {
                    mc.setScreen(null);
                    mc.gui.getChat();
                    Object h = Gui.HeartType.NORMAL;
                }
                @Override
                public boolean isInstantenous() { return true; }
                @Override
                public void applyInstantenousEffect(ServerLevel l, Entity s, Entity i, LivingEntity t, int a, double h) {}
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("Vec3.atBottomCenterOf(this.targetPos)"), out)
        assertTrue(out.contains("this.otherHolder.getBottomCenter()"), out)
        assertTrue(out.contains("Blocks.BED.red()"), out)
        assertTrue(out.contains("Blocks.COPPER_BLOCK.weathering().unaffected()"), out)
        assertTrue(out.contains("Blocks.COPPER_BLOCK.waxed().exposed()"), out)
        assertTrue(out.contains("Items.DYE.lightBlue()"), out)
        assertTrue(out.contains("Items.CUT_COPPER_STAIRS.weathering().oxidized()"), out)
        assertTrue(out.contains("import net.minecraft.client.gui.Hud;"), out)
        assertTrue(out.contains("Hud.HeartType heart"), out)
        assertTrue(out.contains("Hud.HeartType.NORMAL"), out)
        assertTrue(out.contains("mc.gui.setScreen(null)"), out)
        assertTrue(out.contains("mc.gui.hud.getChat()"), out)
        assertTrue(out.contains("public boolean isInstantaneous()"), out)
        assertTrue(out.contains("public void applyInstantaneousEffect("), out)

        // Idempotency: re-running pass on already-migrated Blocks.COPPER_BLOCK.weathering().unaffected() must not double-wrap!
        val res2 = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res2.errorCount)
        assertEquals(0, res2.changeCount)
    }

    @Test
    fun apiPassMigratesFullyQualifiedStaticFieldAndMethodScopesOnMovedClasses(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("FqnScope.java")
        file.writeText(
            """
            package example;
            public class FqnScope {
                public Object trigger() {
                    return net.minecraft.advancements.CriteriaTriggers.SUMMONED_ENTITY;
                }
                public Object arg() {
                    return net.minecraft.commands.arguments.ColorArgument.color();
                }
                public Object unrelatedField() {
                    return com.example.CriteriaTriggers.CUSTOM;
                }
                public Object unrelatedCall() {
                    return com.example.ColorArgument.color();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val out = file.readText()
        assertTrue(out.contains("net.minecraft.advancements.triggers.CriteriaTriggers.SUMMONED_ENTITY"), out)
        assertTrue(out.contains("net.minecraft.commands.arguments.TeamColorArgument.color()"), out)
        assertTrue(out.contains("com.example.CriteriaTriggers.CUSTOM"), out)
        assertTrue(out.contains("com.example.ColorArgument.color()"), out)
    }

    @Test
    fun buildPassMigratesDependencyRangePropertyVariants(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.151' }\n")
        dir.resolve("gradle.properties").writeText(
            """
            minecraft_version=26.1.2
            minecraft_dependency=[26.1.2,26.2)
            neoforge_version=26.1.2.22-beta
            neoforge_dependency=[26.1.2.22-beta,)
            other_dependency=[26.1.2,)
            """.trimIndent() + "\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val props = dir.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=26.2"), props)
        assertTrue(props.contains("minecraft_dependency=[26.2]"), props)
        assertTrue(props.contains("neoforge_version=26.2.0.95"), props)
        assertTrue(props.contains("neoforge_dependency=[26.2.0.95,)"), props)
        assertTrue(props.contains("other_dependency=[26.1.2,)"), props)
    }

    @Test
    fun apiPassMigratesBlockItemTagsToastPostSpawnProcessorHolderMobEffectAndRuinedPortalRecord(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Wave2Api.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.Holder;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece;
            public class Wave2Api {
                private RuinedPortalPiece.Properties properties;
                public Object tags() {
                    return new Object[] { BlockTags.DIAMOND_ORES, BlockTags.SAPLINGS, ItemTags.DOORS, BlockTags.DIRT };
                }
                public Object toast(Minecraft mc) {
                    return mc.getToastManager();
                }
                public void spawn(Object frame) {
                    EntityType.createDefaultStackConfig(null, null, null).accept(frame);
                }
                public boolean instant(Holder<MobEffect> holder) {
                    return holder.value().isInstantenous();
                }
                public boolean portal() {
                    return this.properties.overgrown && this.properties.vines;
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("import net.minecraft.tags.BlockItemTags;"), out)
        assertTrue(out.contains("BlockItemTags.DIAMOND_ORES.block()"), out)
        assertTrue(out.contains("BlockItemTags.SAPLINGS.block()"), out)
        assertTrue(out.contains("BlockItemTags.DOORS.item()"), out)
        assertTrue(out.contains("BlockTags.DIRT"), out)
        assertTrue(out.contains("mc.gui.toastManager()"), out)
        assertTrue(out.contains("EntityType.createDefaultStackConfig(null, null, null).apply(frame)"), out)
        assertTrue(out.contains("holder.value().isInstantaneous()"), out)
        assertTrue(out.contains("this.properties.overgrown() && this.properties.vines()"), out)
    }

    @Test
    fun apiPassMigratesIntrinsicTagsProviderAddAndLeavesUnrelatedTagUntouched(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val tagsFile = pkg.resolve("MyTags.java")
        tagsFile.writeText(
            """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            public class MyTags extends BlockTagsProvider {
                public void addTags() {
                    tag(BlockTags.MINEABLE_WITH_PICKAXE).add(Blocks.WHITE_WOOL, customBlock.get());
                    tag(BlockTags.MINEABLE_WITH_SHOVEL).addTag(BlockTags.DIRT).add(alreadyKey.getKey());
                }
            }
            """.trimIndent() + "\n"
        )
        val unrelated = pkg.resolve("NotTags.java")
        val unrelatedSrc = """
            package example;
            public class NotTags {
                public void run() { tag("x").add("literal"); }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = tagsFile.readText()
        assertTrue(out.contains("Blocks.WOOL.white().builtInRegistryHolder().key()"), out)
        assertTrue(out.contains("customBlock.get().builtInRegistryHolder().key()"), out)
        assertTrue(out.contains(".add(alreadyKey.getKey())"), out)
        assertEquals(unrelatedSrc, unrelated.readText())

        // Idempotent on second pass
        val res2 = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res2.errorCount)
        assertEquals(0, res2.changeCount)
    }

    @Test
    fun apiPassMigratesLevelRendererToExtractorAndRefusesSideEffectArgs(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val okFile = pkg.resolve("SyncPacket.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            public class SyncPacket {
                public void handle(BlockPos pos) {
                    Minecraft.getInstance().levelRenderer.blockChanged(null, pos, null, null, 0);
                    Minecraft.getInstance().levelRenderer.setSectionDirty(0, 1, 2);
                    Object d = Minecraft.getInstance().levelRenderer.debugRenderer;
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = okFile.readText()
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.blockChanged(pos, 0)"), out)
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.setSectionDirty(0, 1, 2)"), out)
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.debugRenderer"), out)

        val badFile = pkg.resolve("SideEffectSync.java")
        val badSrc = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            public class SideEffectSync {
                public void handle(BlockPos pos) {
                    Minecraft.getInstance().levelRenderer.blockChanged(getLevel(), pos, null, null, 0);
                }
            }
        """.trimIndent() + "\n"
        badFile.writeText(badSrc)
        val badRes = Neo262ApiPass(context()).apply(dir)
        assertTrue(badRes.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT })
        assertTrue(badRes.refusals.any { it.reason.contains("[EVALUATION_ORDER_UNSAFE]") })
        assertEquals(badSrc, badFile.readText())
    }

    @Test
    fun apiPassDoesNotRenameMobEffectMethodsOnUnrelatedClass(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("UnrelatedEffect.java")
        val original = """
            package example;
            public class UnrelatedEffect {
                public boolean isInstantenous() { return false; }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, file.readText())
    }

    @Test
    fun apiPassIgnoresLocallyShadowedTypeName(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Shadow.java")
        val original = """
            package example;
            import net.minecraft.world.entity.monster.Slime;
            public class Shadow {
                static class Slime {}
                public Slime make() { return new Slime(); }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, file.readText())
    }
}
