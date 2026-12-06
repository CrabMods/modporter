// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612BrushableBlocks
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612BrushableBlocksTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private data class Fixture(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver)
    private fun fixture(name: String, source: String = BrushableExecution.QUERIES, extra: Map<String, String> = emptyMap()): Fixture {
        val root=temp.resolve(name).createDirectories(); val api=root.resolve("api")
        put(root,"gradle.properties","mod_id=example\n")
        mapOf(
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player {}",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP,EAST,WEST }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/level/block/entity/BrushableBlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                public class BrushableBlockEntity {
                    public boolean brush(long time,net.minecraft.world.entity.player.Player player,net.minecraft.core.Direction direction) { return false; }
                    public void unpackLootTable(net.minecraft.world.entity.player.Player player) {}
                }
            """,
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String method(); At at(); }"
        ).forEach { (path,text)->put(api,path,text) }
        val sources=mapOf("probe/Use.java" to source)+extra
        sources.forEach { (path,text)->put(root.resolve("src/main/java"),path,text) }
        val solver=CombinedTypeSolver()
        val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(root.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val parser=JavaParser(config)
        return Fixture(root,sources.values.map { LexicalPreservingPrinter.setup(parser.parse(it.trimIndent()).result.orElseThrow()) },solver)
    }

    @Test fun `old descriptors retain original receiver arguments comments unrelated container calls and printed AST`() {
        val fixture=fixture("nodes");val unit=fixture.units.single()
        val calls=unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString=="brush" || it.nameAsString=="unpackLootTable" && it.scope.orElseThrow().toString()!="container" }
        val receivers=IdentityHashMap<MethodCallExpr,com.github.javaparser.ast.expr.Expression>()
        val args=IdentityHashMap<MethodCallExpr,List<com.github.javaparser.ast.expr.Expression>>()
        calls.forEach { receivers[it]=it.scope.orElseThrow();args[it]=it.arguments.toList() }
        val mixins=Neo2612GeneratedMixins();val rule=Neo2612BrushableBlocks(fixture.root,fixture.units,fixture.solver,mixins)
        assertEquals(2,rule.plan(unit).size)
        rule.plan(unit).forEach { it() }
        calls.forEach { call->
            assertSame(receivers[call],call.getArgument(0))
            args[call]!!.indices.forEach { i->assertSame(args[call]!![i],call.getArgument(i+1)) }
        }
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed=Neo2612PrintedSource.restoreLostComments(unit,LexicalPreservingPrinter.print(unit),parser).first
        Neo2612PrintedSource.verify(unit,printed,parser)
        assertContains(printed,"// Original argument order remains observable")
        assertContains(printed,"container.unpackLootTable(null)")
        val registered=mixins.registered(fixture.root)
        assertEquals(2,registered.size)
        assertEquals("d37024bfff474f53a67858b298a3fe70f2ce33847ecd08cff5ad719e0f65ed13",registered.single { it.name=="LegacyBrushableMixin" }.targetSourceSha256)
        assertEquals("24898ea2e42578785d981239525ac7bc0a6f765c075eae2a1350e32ae58b0cfe",registered.single { it.name=="LegacyBrushLevelRandomMixin" }.targetSourceSha256)
        assertTrue(rule.generated().values.all { it.startsWith("// SPDX-License-Identifier: Apache-2.0") })
        BrushableExecution.verify(temp.resolve("execution"),printed,rule.generated().mapKeys { fixture.root.resolve("src/main/java").relativize(it.key).toString().replace('\\','/') },registered.associate { it.name to it.source })
    }

    @Test fun `source overrides method references bridge collisions and old hook injections refuse before edits`() {
        val cases=listOf(
            Triple("override",BrushableExecution.QUERIES,mapOf("probe/Custom.java" to "package probe; class Custom extends net.minecraft.world.level.block.entity.BrushableBlockEntity { @Override public boolean brush(long t,net.minecraft.world.entity.player.Player p,net.minecraft.core.Direction d) { return false; } }")),
            Triple("reference",BrushableExecution.QUERIES.replace("public static void unpack(","public static java.util.function.Consumer<net.minecraft.world.entity.player.Player> ref(net.minecraft.world.level.block.entity.BrushableBlockEntity b) { return b::unpackLootTable; } public static void unpack("),emptyMap()),
            Triple("hook",BrushableExecution.QUERIES,mapOf("probe/Hook.java" to """
                package probe;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.level.block.entity.BrushableBlockEntity.class)
                class Hook { @org.spongepowered.asm.mixin.injection.Inject(method="brush",at=@org.spongepowered.asm.mixin.injection.At("HEAD")) void oldHook() {} }
            """)),
            Triple("string-hook",BrushableExecution.QUERIES,mapOf("probe/Hook.java" to """
                package probe;
                @org.spongepowered.asm.mixin.Mixin(targets="net.minecraft.world.level.block.entity.BrushableBlockEntity")
                class Hook { @org.spongepowered.asm.mixin.injection.Inject(method="unpackLootTable",at=@org.spongepowered.asm.mixin.injection.At("HEAD")) void oldHook() {} }
            """))
        )
        for ((name,source,extra) in cases) {
            val fixture=fixture(name,source,extra);val before=fixture.units.map(LexicalPreservingPrinter::print)
            assertFailsWith<IllegalArgumentException>(name) { Neo2612BrushableBlocks(fixture.root,fixture.units,fixture.solver,Neo2612GeneratedMixins()) }
            assertEquals(before,fixture.units.map(LexicalPreservingPrinter::print))
        }
        val collision=fixture("collision")
        put(collision.root,"src/main/java/com/modporter/generated/example/v2612/brush/LegacyBrushable.java","// existing user source")
        assertFailsWith<IllegalArgumentException> { Neo2612BrushableBlocks(collision.root,collision.units,collision.solver,Neo2612GeneratedMixins()) }
    }
}
