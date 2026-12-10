package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BlockLayers
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA17ContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `anonymous class creation reparses pattern instanceof under Java 25`() {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val unit = parser.parse("""
            package example;
            public class Chest {
                final Object counter = new OldCounter() {
                    @Override
                    protected boolean isOwnContainer(Object menu) {
                        // preserve comment
                        if (menu instanceof String label && !label.isEmpty()) {
                            return true;
                        }
                        return false;
                    }
                };
            }
        """.trimIndent()).result.orElseThrow()
        LexicalPreservingPrinter.setup(unit)
        val creation = unit.findFirst(ObjectCreationExpr::class.java).orElseThrow()
        creation.setType("NewCounter")
        val updated = assertNotNull(Neo2612PrintedSource.anonymousCreation(creation))
        val printed = LexicalPreservingPrinter.print(updated)
        assertTrue(printed.contains("new NewCounter()"), printed)
        assertTrue(printed.contains("// preserve comment"), printed)
        assertTrue(printed.contains("menu instanceof String label"), printed)
    }

    @Test fun `cutout blocks pointing directly to vanilla models resolve through vanilla model chains and still refuse alpha in 26_127`() {
        val root = temp.resolve("vanilla-direct").createDirectories()
        fun put(path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
        put("settings.gradle", "rootProject.name = 'Example'\n")
        put("src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[2,)"
            [[mods]]
            modId="example"
        """)
        put("src/main/resources/assets/example/blockstates/wild_grass.json", """{"variants":{"":{"model":"minecraft:block/grass_block"}}}""")
        put("src/main/java/example/Client.java", """
            package example;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.level.block.Block;
            public class Client {
                static void setup(Block block) { ItemBlockRenderTypes.setRenderLayer(block, RenderType.cutout()); }
            }
        """)
        val api = temp.resolve("api").createDirectories()
        fun putApi(path: String, text: String) = api.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
        putApi("net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        putApi("net/minecraft/client/renderer/RenderType.java", "package net.minecraft.client.renderer; public class RenderType { public static RenderType cutout() { return null; } }")
        putApi("net/minecraft/client/renderer/ItemBlockRenderTypes.java", "package net.minecraft.client.renderer; public class ItemBlockRenderTypes { public static void setRenderLayer(net.minecraft.world.level.block.Block b, RenderType t) {} }")

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val ok = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())

        put("src/main/resources/assets/example/blockstates/tinted_glass.json", """{"variants":{"":{"model":"minecraft:block/tripwire_hook_attached"}}}""")
        put("src/main/resources/assets/example/blockstates/unlisted_glass.json", """{"variants":{"":{"model":"minecraft:block/black_stained_glass"}}}""")
        val refused = Neo2612BlockLayers().apply { link("example.Lib", "CUTOUT", null) }.projectErrors(root)
        assertTrue(refused.any { "minecraft:block/tripwire" in it && "107" in it }, refused.joinToString())
        assertTrue(refused.any { "minecraft:block/black_stained_glass" in it }, refused.joinToString())
    }
}
