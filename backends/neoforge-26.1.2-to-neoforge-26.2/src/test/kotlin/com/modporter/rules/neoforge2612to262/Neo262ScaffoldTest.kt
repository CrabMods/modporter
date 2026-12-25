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
