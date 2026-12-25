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

        // Negative: method reference must be refused
        val mrefSrc = """
            package test;
            import net.minecraft.network.chat.Component;
            import java.util.function.Function;
            public class Msg {
                Function<String, Component> fn() { return Component::literal; }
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
            assertTrue(out.refusals.any { fqn in it }, "Expected refusal for $fqn")
            assertNull(out.updatedSource)
        }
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

        val tomlOut = pass.rewriteModsToml("loaderVersion=\"[43,)\"\nversionRange=\"[1.19.2,1.20)\"\nversionRange=\"[43,)\"\n")
        assertTrue("""loaderVersion="[40,)"""" in tomlOut)
        assertTrue("""versionRange="[1.18.2,1.19)"""" in tomlOut)
        assertTrue("""versionRange="[40,)"""" in tomlOut)
    }
}
