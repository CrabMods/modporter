package com.modporter.rules

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.rules.neoforge1211to2612.Neo2612ContainerOpenersContracts
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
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

class Neo2612ContainerOpenersContractsTest {
    @TempDir lateinit var temp: Path

    private fun applyReprints(unit: CompilationUnit, expressions: List<Expression>) {
        for (expression in expressions) {
            assertSame(unit, expression.findCompilationUnit().orElseThrow())
            val planned = Neo2612PrintedSource.anonymousCreation(expression)
                ?: StaticJavaParser.parseExpression<Expression>(expression.toString())
            val placeholder = NullLiteralExpr()
            check(expression.replace(placeholder))
            check(placeholder.replace(planned))
        }
    }

    private fun source(escape: Boolean = false) = """
        package example;
        public class Fridge {
            private final net.minecraft.world.level.block.entity.ContainerOpenersCounter counter;
            public Fridge() {
                counter = new net.minecraft.world.level.block.entity.ContainerOpenersCounter() {
                    // retained opener callback comment
                    protected void onOpen(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.world.level.block.state.BlockState state) { mark("open"); }
                    protected void onClose(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.world.level.block.state.BlockState state) { mark("close"); }
                    protected void openerCountChanged(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                            net.minecraft.world.level.block.state.BlockState state, int before, int after) { mark("changed"); }
                    /* retained ownership predicate comment */
                    protected boolean isOwnContainer(net.minecraft.world.entity.player.Player player) { return true; }
                };
            }
            void start(net.minecraft.world.entity.player.Player player, net.minecraft.world.level.Level level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                counter.incrementOpeners(player, level, pos, state);
            }
            void stop(net.minecraft.world.entity.player.Player player, net.minecraft.world.level.Level level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                counter.decrementOpeners(player, level, pos, state);
            }
            void recheck(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                    net.minecraft.world.level.block.state.BlockState state) { counter.recheckOpeners(level, pos, state); }
            ${if (escape) "Object escape() { return counter; }" else ""}
            static void mark(String value) {}
        }
    """

    @Test fun `counter allocation and increment retain nodes while generated base owns the complete source sequence`() {
        val fixture = blockMigrationFixture(temp, "counter", mapOf("example/Fridge.java" to source()))
        val unit = fixture.units.single()
        val field = unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "counter" }
        val creation = unit.findAll(ObjectCreationExpr::class.java).single()
        val increment = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "incrementOpeners" }
        val originalArguments = increment.arguments.toList()
        val onOpen = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "onOpen" }
        val own = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "isOwnContainer" }
        val body = onOpen.body.orElseThrow()

        val planner = Neo2612ContainerOpenersContracts(fixture.root, fixture.units, fixture.solver)
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }

        assertEquals("net.minecraft.world.level.block.entity.ContainerOpenersCounter", field.typeAsString)
        assertSame(body, onOpen.body.orElseThrow())
        assertSame(creation, planner.reprints(unit).single())
        assertTrue(own.isPublic)
        assertFalse(own.isProtected)
        assertEquals("com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter", increment.scope.orElseThrow().toString())
        assertSame(originalArguments[0], increment.arguments[1])
        assertEquals("counter", increment.arguments[0].toString())

        applyReprints(unit, planner.reprints(unit))
        val printed = fixture.printed().single()
        assertPrintMatches(unit, printed)
        assertEquals("com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter",
            unit.findAll(ObjectCreationExpr::class.java).single().typeAsString)
        assertContains(printed, "// retained opener callback comment")
        assertContains(printed, "/* retained ownership predicate comment */")
        assertFalse(printed.contains("protected public"), printed)
        val printedOwn = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "isOwnContainer" }
        assertTrue(printedOwn.isPublic)
        assertFalse(printedOwn.isProtected)

        val generated = planner.generated().entries.single()
        assertContains(generated.value, "private int openCount;")
        assertContains(generated.value, "int previous = this.openCount++;")
        val open = generated.value.indexOf("this.onOpen(level, pos, state);")
        val event = generated.value.indexOf("level.gameEvent(player, GameEvent.CONTAINER_OPEN, pos);")
        val changed = generated.value.indexOf("this.openerCountChanged(level, pos, state, previous, this.openCount);")
        val range = generated.value.indexOf("player.blockInteractionRange()")
        assertTrue(open < event && event < changed && changed < range, generated.value)
        assertContains(generated.value, "EntityTypeTest.forClass(Player.class)")
        assertContains(generated.value, "throw new IllegalStateException(\"Target five-argument increment")

        fixture.root.resolve("src/main/java/example/Fridge.java").writeText(printed)
        generated.key.parent.createDirectories()
        generated.key.writeText(generated.value)
        val harness = fixture.root.resolve("src/main/java/example/CounterTrace.java").also {
            it.parent.createDirectories()
            it.writeText("""
                package example;
                public final class CounterTrace extends com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter {
                    int openObserved=-1, closeObserved=-1, changedObserved=-1;
                    protected void onOpen(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s){openObserved=getOpenerCount();net.minecraft.world.level.Level.trace += ",open";}
                    protected void onClose(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s){closeObserved=getOpenerCount();net.minecraft.world.level.Level.trace += ",close";}
                    protected void openerCountChanged(net.minecraft.world.level.Level l, net.minecraft.core.BlockPos p, net.minecraft.world.level.block.state.BlockState s,int a,int b){changedObserved=getOpenerCount();net.minecraft.world.level.Level.trace += ",changed";}
                    public boolean isOwnContainer(net.minecraft.world.entity.player.Player p){return p.owns;}
                    static final class OtherUser extends net.minecraft.world.entity.Entity implements net.minecraft.world.entity.ContainerUser {
                        public boolean hasContainerOpen(net.minecraft.world.level.block.entity.ContainerOpenersCounter c,net.minecraft.core.BlockPos p){return true;}
                        public double getContainerInteractionRange(){return 100.0;}
                    }
                    static void equal(String expected,String actual){if(!expected.equals(actual))throw new AssertionError(expected+" != "+actual);}
                    static void close(double expected,double actual){if(Math.abs(expected-actual)>0.0001)throw new AssertionError(expected+" != "+actual);}
                    public static void verify(){
                        var level=new net.minecraft.world.level.Level(); var pos=new net.minecraft.core.BlockPos(); var state=new net.minecraft.world.level.block.state.BlockState();
                        var counter=new CounterTrace(); net.minecraft.world.level.Level.trace="";
                        counter.incrementLegacy(new net.minecraft.world.entity.player.Player(),level,pos,state);
                        equal(",open,event,tick,changed,range",net.minecraft.world.level.Level.trace);

                        net.minecraft.world.level.Level.entities.clear();
                        net.minecraft.world.level.Level.entities.add(new net.minecraft.world.entity.player.Player(3.0,true,false));
                        net.minecraft.world.level.Level.entities.add(new net.minecraft.world.entity.player.Player(9.0,true,true));
                        net.minecraft.world.level.Level.entities.add(new net.minecraft.world.entity.player.Player(50.0,false,false));
                        net.minecraft.world.level.Level.entities.add(new OtherUser());
                        net.minecraft.world.level.Level.trace=""; counter.recheckOpeners(level,pos,state);
                        close(11.0,net.minecraft.world.phys.AABB.lastInflate);
                        equal(",range,range,changed,tick",net.minecraft.world.level.Level.trace);
                        if(counter.getOpenerCount()!=2 || counter.changedObserved!=2)throw new AssertionError("player-only recheck");
                        net.minecraft.world.level.Level.trace=""; counter.recheckOpeners(level,pos,state);
                        close(13.0,net.minecraft.world.phys.AABB.lastInflate);
                        equal(",range,range,changed,tick",net.minecraft.world.level.Level.trace);

                        var reopened=new CounterTrace(); net.minecraft.world.level.Level.entities.clear();
                        net.minecraft.world.level.Level.entities.add(new net.minecraft.world.entity.player.Player(4.0,true,true));
                        net.minecraft.world.level.Level.trace=""; reopened.recheckOpeners(level,pos,state);
                        close(4.0,net.minecraft.world.phys.AABB.lastInflate);
                        equal(",range,open,event,changed,tick",net.minecraft.world.level.Level.trace);
                        if(reopened.openObserved!=0 || reopened.changedObserved!=1)throw new AssertionError("recheck assignment order");
                        net.minecraft.world.level.Level.entities.clear(); net.minecraft.world.level.Level.trace=""; reopened.recheckOpeners(level,pos,state);
                        close(8.0,net.minecraft.world.phys.AABB.lastInflate);
                        equal(",close,event,changed",net.minecraft.world.level.Level.trace);
                        if(reopened.closeObserved!=1 || reopened.changedObserved!=0)throw new AssertionError("close assignment order");

                        var nullable=new CounterTrace(); nullable.incrementLegacy(new net.minecraft.world.entity.player.Player(),level,pos,state);
                        net.minecraft.world.level.Level.trace=""; nullable.decrementOpeners(null,level,pos,state);
                        equal(",close,event,changed",net.minecraft.world.level.Level.trace);
                    }
                }
            """.trimIndent())
        }
        val classes = fixture.root.resolve("classes").createDirectories()
        val javaFiles = listOf(fixture.root.resolve("api"), fixture.root.resolve("src/main/java")).flatMap { root ->
            Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() }
        }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + javaFiles.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.CounterTrace").getMethod("verify").invoke(null)
        }
        assertTrue(harness.toFile().isFile)
    }

    @Test fun `field initializer counter allocation works with chained constructors`() {
        val fieldInitSource = """
            package example;
            public class ChestEntity {
                private final net.minecraft.world.level.block.entity.ContainerOpenersCounter counter =
                    new net.minecraft.world.level.block.entity.ContainerOpenersCounter() {
                        protected void onOpen(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state) {}
                        protected void onClose(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state) {}
                        protected void openerCountChanged(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state, int before, int after) {}
                        protected boolean isOwnContainer(net.minecraft.world.entity.player.Player player) { return true; }
                    };
                public ChestEntity() { this(0); }
                public ChestEntity(int mode) {}
                void start(net.minecraft.world.entity.player.Player player, net.minecraft.world.level.Level level,
                        net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    this.counter.incrementOpeners(player, level, pos, state);
                }
            }
        """
        val fixture = blockMigrationFixture(temp, "field-init", mapOf("example/ChestEntity.java" to fieldInitSource))
        val unit = fixture.units.single()
        val planner = Neo2612ContainerOpenersContracts(fixture.root, fixture.units, fixture.solver)
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }
        applyReprints(unit, planner.reprints(unit))
        val printed = fixture.printed().single()
        assertPrintMatches(unit, printed)
        assertContains(printed, "com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter() {")
        assertContains(printed, "com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter.incrementOpeners(this.counter, player, level, pos, state)")
        val printedOwn = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "isOwnContainer" }
        assertTrue(printedOwn.isPublic)
        assertFalse(printedOwn.isProtected)

        fixture.root.resolve("src/main/java/example/ChestEntity.java").writeText(printed)
        val generated = planner.generated().entries.single()
        generated.key.parent.createDirectories()
        generated.key.writeText(generated.value)
        val classes = fixture.root.resolve("classes").createDirectories()
        val javaFiles = listOf(fixture.root.resolve("api"), fixture.root.resolve("src/main/java")).flatMap { root ->
            Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() }
        }
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + javaFiles.map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
    }

    @Test fun `counter field escape refuses before mutation`() {
        val fixture = blockMigrationFixture(temp, "escape", mapOf("example/Fridge.java" to source(escape = true)))
        assertFailsWith<IllegalArgumentException> {
            Neo2612ContainerOpenersContracts(fixture.root, fixture.units, fixture.solver)
        }
        assertContains(fixture.printed().single(), "return counter;")
    }
    @Test fun `unrelated project does not require a mod id`() {
        val fixture = blockMigrationFixture(temp, "library", mapOf("example/Library.java" to "package example; class Library {}"))
        Files.delete(fixture.root.resolve("gradle.properties"))
        val planner = Neo2612ContainerOpenersContracts(fixture.root, fixture.units, fixture.solver)
        assertTrue(planner.generated().isEmpty())
    }

    @Test fun `effectively final non-final field initializer counter migrates while reassigned non-final refuses`() {
        val effectivelyFinalSource = """
            package example;
            public class CabinetEntity {
                private net.minecraft.world.level.block.entity.ContainerOpenersCounter counter =
                    new net.minecraft.world.level.block.entity.ContainerOpenersCounter() {
                        protected void onOpen(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state) {}
                        protected void onClose(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state) {}
                        protected void openerCountChanged(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                net.minecraft.world.level.block.state.BlockState state, int before, int after) {}
                        protected boolean isOwnContainer(net.minecraft.world.entity.player.Player player) { return true; }
                    };
                void start(net.minecraft.world.entity.player.Player player, net.minecraft.world.level.Level level,
                        net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    this.counter.incrementOpeners(player, level, pos, state);
                }
            }
        """
        val fixture = blockMigrationFixture(temp, "effectively-final", mapOf("example/CabinetEntity.java" to effectivelyFinalSource))
        val unit = fixture.units.single()
        val planner = Neo2612ContainerOpenersContracts(fixture.root, fixture.units, fixture.solver)
        fixture.units.forEach { planner.plan(it).forEach { action -> action() } }
        applyReprints(unit, planner.reprints(unit))
        val printed = fixture.printed().single()
        assertContains(printed, "com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter() {")
        assertContains(printed, "com.modporter.generated.example.v2612.container.LegacyContainerOpenersCounter.incrementOpeners(this.counter, player, level, pos, state)")

        val reassignedSource = effectivelyFinalSource.replace(
            "this.counter.incrementOpeners(player, level, pos, state);",
            "this.counter = null; this.counter.incrementOpeners(player, level, pos, state);"
        )
        val bad = blockMigrationFixture(temp, "reassigned", mapOf("example/CabinetEntity.java" to reassignedSource))
        assertFailsWith<IllegalArgumentException> {
            Neo2612ContainerOpenersContracts(bad.root, bad.units, bad.solver)
        }
    }

}
