package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189FmlImports
import com.modporter.rules.legacy.Forge1710To189FmlPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189FmlImportsTest {
    @TempDir lateinit var project: Path

    @Test fun mapsExactOwnersAndKeepsCommentsAndLiterals() {
        val old = """
            package example;
            // import cpw.mods.fml.common.Mod;
            import cpw.mods.fml.common.Mod;
            import cpw.mods.fml.common.event.FMLInitializationEvent;
            @Mod(modid = "demo")
            class Demo {
                String docs = "cpw.mods.fml.common.Mod";
                @Mod.EventHandler void init(FMLInitializationEvent event) {}
            }
        """.trimIndent()
        val result = Forge1710To189FmlImports.rewrite(old)
        assertEquals(listOf("net.minecraftforge.fml.common.Mod", "net.minecraftforge.fml.common.event.FMLInitializationEvent"),
            result.edits.map { it.newOwner })
        assertTrue(result.unresolved.isEmpty())
        assertTrue(result.source.contains("// import cpw.mods.fml.common.Mod;"))
        assertTrue(result.source.contains("\"cpw.mods.fml.common.Mod\""))
        val rerun = Forge1710To189FmlImports.rewrite(result.source)
        assertEquals(result.source, rerun.source)
        assertTrue(rerun.edits.isEmpty())
    }

    @Test fun mapsPublicNestedTypesAndAdditionalLegacyOwners() {
        val legacy = """
            import cpw.mods.fml.common.Mod.EventHandler;
            import cpw.mods.fml.common.gameevent.TickEvent.PlayerTickEvent;
            import cpw.mods.fml.common.registry.LanguageRegistry;
            import cpw.mods.fml.common.network.simpleimpl.IMessage;
            class Sample {}
        """.trimIndent()
        val result = Forge1710To189FmlImports.rewrite(legacy)
        assertEquals(4, result.edits.size)
        assertTrue(result.unresolved.isEmpty())
        assertEquals(legacy.replace("cpw.mods.fml.", "net.minecraftforge.fml."), result.source)
    }

    @Test fun mapsQualifiedPackageAnnotationsWithoutChangingTheirArguments() {
        val legacy = """
            @cpw.mods.fml.common.API(owner = "cpw.mods.fml.common.API", provides = "sample", apiVersion = "1")
            package example.api;
        """.trimIndent()
        val result = Forge1710To189FmlImports.rewrite(legacy)
        assertEquals(legacy.replaceFirst("@cpw.mods.fml.", "@net.minecraftforge.fml."), result.source)
        assertEquals(1, result.edits.size)
        assertTrue(result.unresolved.isEmpty())
        assertTrue(Forge1710To189FmlImports.rewrite(result.source).edits.isEmpty())
    }

    @Test fun relocatesOnlyWildcardsWithTheSamePublicPackageSurface() {
        val input = """
            import cpw.mods.fml.common.event.*;
            import cpw.mods.fml.relauncher.*;
            import cpw.mods.fml.common.registry.*;
            import static cpw.mods.fml.common.event.Bare.*;
            class Demo {}
        """.trimIndent()
        val result = Forge1710To189FmlImports.rewrite(input)
        assertEquals(2, result.edits.size)
        assertTrue("import net.minecraftforge.fml.common.event.*;" in result.source)
        assertTrue("import net.minecraftforge.fml.relauncher.*;" in result.source)
        assertTrue("cpw.mods.fml.common.registry.*" in result.unresolved)
        assertTrue("static cpw.mods.fml.common.event.Bare.*" in result.unresolved)
    }

    @Test fun explicitlyUnresolvedImportsLeaveWholePassUnchanged() {
        val known = project.resolve("src/main/java/Demo.java")
        known.parent.createDirectories()
        val old = "import cpw.mods.fml.common.Mod; class Demo {}"
        known.writeText(old)
        val unknown = project.resolve("src/api/java/Legacy.java")
        unknown.parent.createDirectories()
        unknown.writeText("import cpw.mods.fml.client.registry.ISimpleBlockRenderingHandler; class Legacy {}")
        val pass = Forge1710To189FmlPass()
        assertEquals(1, pass.analyze(project).changes.size)
        val applied = pass.apply(project)
        assertEquals(old, known.readText())
        assertTrue(applied.changes.isEmpty())
        assertTrue(applied.errors.single().contains("cpw.mods.fml.client.registry.ISimpleBlockRenderingHandler"))
    }
}
