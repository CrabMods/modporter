package com.modporter.rules

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.rules.neoforge1211to2612.Neo2612BlockCallbacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612BlockCallbacksTest {
    @TempDir lateinit var temp: Path

    private fun source() = """
        package example;
        class Broccoli extends net.minecraft.world.level.block.TntBlock {
            @Override public void onCaughtFire(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.core.Direction direction,
                    net.minecraft.world.entity.LivingEntity entity) { mark("fire"); }
            @Override public void wasExploded(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                    net.minecraft.world.level.Explosion explosion) { mark("explode"); }
            static void mark(String value) {}
        }
        class Frost extends net.minecraft.world.level.block.Block {
            @Override public void entityInside(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.world.entity.Entity entity) {
                Broccoli.mark("inside");
            }
            void update(net.minecraft.world.level.LevelAccessor level, net.minecraft.core.BlockPos pos,
                    net.minecraft.world.level.block.Block block) { level.blockUpdated(pos, block); }
        }
    """

    @Test fun `changed block callbacks retain source nodes and generated helper remains executable`() {
        val fixture = blockMigrationFixture(temp, "callbacks", mapOf("example/Callbacks.java" to source()))
        val unit = fixture.units.single()
        val caught = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "onCaughtFire" }
        val exploded = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "wasExploded" }
        val inside = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "entityInside" }
        val caughtBody = caught.body.orElseThrow()
        val explodedBody = exploded.body.orElseThrow()
        val insideBody = inside.body.orElseThrow()
        val updated = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "blockUpdated" }
        val receiver = updated.scope.orElseThrow()
        val arguments = updated.arguments.toList()

        val planner = Neo2612BlockCallbacks(fixture.root, fixture.units, fixture.solver)
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }
        val printed = fixture.printed().single()
        assertPrintMatches(unit, printed)

        assertEquals("boolean", caught.typeAsString)
        assertSame(caughtBody, caught.body.orElseThrow())
        assertTrue((caughtBody.statements.last() as ReturnStmt).expression.orElseThrow() is BooleanLiteralExpr)
        assertSame(explodedBody, exploded.body.orElseThrow())
        assertFalse(exploded.annotations.any { it.nameAsString == "Override" })
        val targetExplosion = unit.findAll(MethodDeclaration::class.java).single {
            it.nameAsString == "wasExploded" && it.parameters.first().typeAsString == "net.minecraft.server.level.ServerLevel"
        }
        assertContains(targetExplosion.body.orElseThrow().toString(), "this.wasExploded((net.minecraft.world.level.Level)")
        assertSame(insideBody, inside.body.orElseThrow())
        assertFalse(inside.annotations.any { it.nameAsString == "Override" })
        val targetInside = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "entityInside" && it.parameters.size == 6 }
        assertTrue(targetInside.isProtected)
        assertContains(targetInside.body.orElseThrow().toString(), "this.entityInside(")

        assertEquals("com.modporter.generated.example.v2612.block.LegacyLevelCallbacks", updated.scope.orElseThrow().toString())
        assertSame(receiver, updated.arguments[0])
        assertSame(arguments[0], updated.arguments[1])
        assertSame(arguments[1], updated.arguments[2])

        val generated = planner.generated().entries.single()
        assertTrue(generated.value.startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertTrue(generated.value.indexOf("Objects.requireNonNull(level)") < generated.value.indexOf("level instanceof ServerLevel"))
        fixture.root.resolve("src/main/java/example/Callbacks.java").writeText(printed)
        generated.key.parent.createDirectories()
        generated.key.writeText(generated.value)
        fixture.root.resolve("src/main/java/example/CallbackTrace.java").writeText("""
            package example;
            public final class CallbackTrace {
                public static void verify() {
                    var pos=new net.minecraft.core.BlockPos(); var block=new net.minecraft.world.level.block.Block();
                    net.minecraft.world.level.Level.trace=""; net.minecraft.server.level.ServerLevel.debug=false;
                    com.modporter.generated.example.v2612.block.LegacyLevelCallbacks.blockUpdated(new net.minecraft.server.level.ServerLevel(),pos,block);
                    if(!net.minecraft.world.level.Level.trace.equals(",neighbors"))throw new AssertionError(net.minecraft.world.level.Level.trace);
                    net.minecraft.world.level.Level.trace=""; net.minecraft.server.level.ServerLevel.debug=true;
                    com.modporter.generated.example.v2612.block.LegacyLevelCallbacks.blockUpdated(new net.minecraft.server.level.ServerLevel(),pos,block);
                    com.modporter.generated.example.v2612.block.LegacyLevelCallbacks.blockUpdated(new net.minecraft.world.level.LevelAccessor(){},pos,block);
                    if(!net.minecraft.world.level.Level.trace.isEmpty())throw new AssertionError(net.minecraft.world.level.Level.trace);
                    try { com.modporter.generated.example.v2612.block.LegacyLevelCallbacks.blockUpdated(null,pos,block); throw new AssertionError(); }
                    catch(NullPointerException expected) {}
                }
            }
        """.trimIndent())
        val classes = fixture.root.resolve("classes").createDirectories()
        val javaFiles = listOf(fixture.root.resolve("api"), fixture.root.resolve("src/main/java")).flatMap { root ->
            Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() }
        }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + javaFiles.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.CallbackTrace").getMethod("verify").invoke(null)
        }

        val before = fixture.printed().single()
        val second = Neo2612BlockCallbacks(fixture.root, fixture.units, fixture.solver)
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
        assertTrue(second.generated().isEmpty())
        assertEquals(before, fixture.printed().single())
    }

    @Test fun `abrupt onCaughtFire and legacy super calls refuse before mutation`() {
        val abrupt = blockMigrationFixture(temp, "abrupt", mapOf("example/Bad.java" to """
            package example;
            class Bad extends net.minecraft.world.level.block.TntBlock {
                @Override public void onCaughtFire(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.Level l,
                    net.minecraft.core.BlockPos p, net.minecraft.core.Direction d, net.minecraft.world.entity.LivingEntity e) { while(true) {} }
            }
        """))
        val before = abrupt.printed().single()
        assertFailsWith<IllegalArgumentException> { Neo2612BlockCallbacks(abrupt.root, abrupt.units, abrupt.solver) }
        assertEquals(before, abrupt.printed().single())

        val superCall = blockMigrationFixture(temp, "super", mapOf("example/BadInside.java" to """
            package example;
            class BadInside extends net.minecraft.world.level.block.SweetBerryBushBlock {
                @Override public void entityInside(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.Level l,
                    net.minecraft.core.BlockPos p, net.minecraft.world.entity.Entity e) { super.entityInside(s,l,p,e); }
            }
        """))
        assertFailsWith<IllegalArgumentException> { Neo2612BlockCallbacks(superCall.root, superCall.units, superCall.solver) }
    }

    @Test fun `super entityInside hierarchy, state entityInside, block onCaughtFire, and neighborChanged bridge compile and run`() {
        val fixture = blockMigrationFixture(temp, "extended", mapOf(
            "example/BaseFluidBlock.java" to """
                package example;
                public class BaseFluidBlock extends net.minecraft.world.level.block.Block {
                    @Override public void entityInside(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.world.entity.Entity entity) {
                        super.entityInside(state, level, pos, entity);
                        net.minecraft.world.level.Level.trace += ",baseInside";
                    }
                    @Override public void onCaughtFire(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.core.Direction face, net.minecraft.world.entity.LivingEntity igniter) {
                        for (int i = 0; i < 2; i++) {
                            net.minecraft.world.level.Level.trace += ",fire" + i;
                        }
                        super.onCaughtFire(state, level, pos, face, igniter);
                    }
                    @Override public void neighborChanged(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.world.level.block.Block block, net.minecraft.core.BlockPos fromPos, boolean moving) {
                        net.minecraft.world.level.Level.trace += ",baseNeighbor";
                        super.neighborChanged(state, level, pos, block, fromPos, moving);
                    }
                    public void trigger(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.world.entity.Entity entity) {
                        state.entityInside(level, pos, entity);
                        this.neighborChanged(state, level, pos, this, pos, false);
                    }
                }
            """,
            "example/ChildFluidBlock.java" to """
                package example;
                public class ChildFluidBlock extends BaseFluidBlock {
                    @Override public void entityInside(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.world.entity.Entity entity) {
                        super.entityInside(state, level, pos, entity);
                        net.minecraft.world.level.Level.trace += ",childInside";
                    }
                }
            """,
            "example/InPlaceNeighborBlock.java" to """
                package example;
                public class InPlaceNeighborBlock extends net.minecraft.world.level.block.Block {
                    @Override public void neighborChanged(net.minecraft.world.level.block.state.BlockState state,
                            net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.world.level.block.Block block, net.minecraft.core.BlockPos fromPos, boolean moving) {
                        net.minecraft.world.level.Level.trace += ",inPlace";
                        super.neighborChanged(state, level, pos, block, fromPos, moving);
                    }
                }
            """
        ))
        val planner = Neo2612BlockCallbacks(fixture.root, fixture.units, fixture.solver)
        fixture.units.forEach { unit -> planner.plan(unit).forEach { action -> action() } }
        val basePrinted = fixture.printed()[0]
        val childPrinted = fixture.printed()[1]
        val inPlacePrinted = fixture.printed()[2]
        assertPrintMatches(fixture.units[0], basePrinted)
        assertPrintMatches(fixture.units[1], childPrinted)
        assertPrintMatches(fixture.units[2], inPlacePrinted)
        assertContains(basePrinted, "InsideBlockEffectApplier.NOOP, false")
        assertContains(basePrinted, "LegacyLevelCallbacks.entityInside(state, level, pos, entity)")
        assertContains(basePrinted, "public boolean onCaughtFire(")
        assertContains(childPrinted, "super.entityInside(state, level, pos, entity);")
        assertFalse(childPrinted.contains("NOOP"))
        assertContains(inPlacePrinted, "Orientation orientation")
        assertContains(inPlacePrinted, "super.neighborChanged(state, level, pos, block, orientation, moving);")

        fixture.root.resolve("src/main/java/example/BaseFluidBlock.java").writeText(basePrinted)
        fixture.root.resolve("src/main/java/example/ChildFluidBlock.java").writeText(childPrinted)
        fixture.root.resolve("src/main/java/example/InPlaceNeighborBlock.java").writeText(inPlacePrinted)
        planner.generated().forEach { (path, content) ->
            path.parent.createDirectories()
            path.writeText(content)
        }
        fixture.root.resolve("src/main/java/example/ExtendedTrace.java").writeText("""
            package example;
            public final class ExtendedTrace {
                public static void verify() {
                    var state = new net.minecraft.world.level.block.state.BlockState();
                    var level = new net.minecraft.world.level.Level();
                    var pos = new net.minecraft.core.BlockPos();
                    var entity = new net.minecraft.world.entity.Entity();
                    var block = new ChildFluidBlock();
                    net.minecraft.world.level.Level.trace = "";
                    block.entityInside(state, level, pos, entity, net.minecraft.world.entity.InsideBlockEffectApplier.NOOP, true);
                    if (!net.minecraft.world.level.Level.trace.equals(",behaviourInside,baseInside,childInside")) {
                        throw new AssertionError(net.minecraft.world.level.Level.trace);
                    }
                    net.minecraft.world.level.Level.trace = "";
                    if (!block.onCaughtFire(state, level, pos, net.minecraft.core.Direction.UP, null)) {
                        throw new AssertionError("expected true");
                    }
                    if (!net.minecraft.world.level.Level.trace.equals(",fire0,fire1")) {
                        throw new AssertionError(net.minecraft.world.level.Level.trace);
                    }
                    net.minecraft.world.level.Level.trace = "";
                    block.neighborChanged(state, level, pos, block, new net.minecraft.world.level.redstone.Orientation(), false);
                    block.trigger(state, level, pos, entity);
                    if (!net.minecraft.world.level.Level.trace.equals(",baseNeighbor,behaviourNeighbor,step0,stateInside,clear,baseNeighbor,behaviourNeighbor")) {
                        throw new AssertionError(net.minecraft.world.level.Level.trace);
                    }
                }
            }
        """.trimIndent())
        val classes = fixture.root.resolve("classes").createDirectories()
        val javaFiles = listOf(fixture.root.resolve("api"), fixture.root.resolve("src/main/java")).flatMap { root ->
            Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() }
        }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + javaFiles.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.ExtendedTrace").getMethod("verify").invoke(null)
        }

        val second = Neo2612BlockCallbacks(fixture.root, fixture.units, fixture.solver)
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
        assertTrue(second.generated().isEmpty())
    }

    @Test fun `project blockUpdated override and wrong argument order fail closed`() {
        val override = blockMigrationFixture(temp, "override", mapOf("example/Custom.java" to """
            package example;
            class Custom implements net.minecraft.world.level.LevelAccessor {
                public void blockUpdated(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.Block b) {}
                void call(net.minecraft.core.BlockPos p, net.minecraft.world.level.block.Block b) { this.blockUpdated(p,b); }
            }
        """))
        assertFailsWith<IllegalArgumentException> { Neo2612BlockCallbacks(override.root, override.units, override.solver) }

        val wrong = blockMigrationFixture(temp, "wrong", mapOf("example/Wrong.java" to """
            package example;
            class Wrong { void call(net.minecraft.world.level.LevelAccessor l, net.minecraft.core.BlockPos p,
                net.minecraft.world.level.block.Block b) { l.blockUpdated(b,p); } }
        """))
        assertFailsWith<IllegalArgumentException> { Neo2612BlockCallbacks(wrong.root, wrong.units, wrong.solver) }
    }

    @Test fun `unrelated project does not require a mod id`() {
        val fixture = blockMigrationFixture(temp, "library", mapOf("example/Library.java" to "package example; class Library {}"))
        Files.delete(fixture.root.resolve("gradle.properties"))
        val planner = Neo2612BlockCallbacks(fixture.root, fixture.units, fixture.solver)
        assertTrue(planner.generated().isEmpty())
    }
}
