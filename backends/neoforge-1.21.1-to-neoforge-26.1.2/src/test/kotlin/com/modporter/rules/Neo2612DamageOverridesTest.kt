package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ClientDamageAmount
import com.modporter.rules.neoforge1211to2612.Neo2612DamageOverrides
import com.modporter.rules.neoforge1211to2612.Neo2612EntityKill
import com.modporter.rules.neoforge1211to2612.Neo2612EntityHurtDefaults
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.streams.toList
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612DamageOverridesTest {
    @TempDir lateinit var temp: Path

    private data class Project(
        val root: Path,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )
    private data class ProductionPrint(val text: String, val restoredComments: List<String>)

    private fun put(root: Path, relative: String, source: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun project(name: String, api: Map<String, String>, sources: Map<String, String>): Project {
        val root = temp.resolve(name)
        val apiRoot = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        api.forEach { (path, source) -> put(apiRoot, path, source) }
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config))
        solver.add(JavaParserTypeSolver(sourceRoot, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = files.map { file -> LexicalPreservingPrinter.setup(parser.parse(file).result.orElseThrow()) }
        return Project(root, units, solver, parser)
    }

    /** Exercise the exact production print contract: lexical print, lost-comment restoration, then semantic verification. */
    private fun productionPrint(project: Project): Map<String, ProductionPrint> = project.units.associate { unit ->
        val relative = project.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
        val (printed, restored) = Neo2612PrintedSource.restoreLostComments(
            unit, LexicalPreservingPrinter.print(unit), project.parser
        )
        Neo2612PrintedSource.verify(unit, printed, project.parser)
        relative to ProductionPrint(printed, restored)
    }

    private fun print(project: Project): Map<String, String> =
        productionPrint(project).mapValues { (_, printed) -> printed.text }

    private fun compileAndRun(name: String, sources: Map<String, String>, mainClass: String): String {
        val root = temp.resolve("compile-$name")
        sources.forEach { (path, source) -> put(root, path, source) }
        val classes = root.resolve("classes").createDirectories()
        val files = Files.walk(root).use { stream -> stream.filter { it.toString().endsWith(".java") }.map { it.toString() }.toList() }
        val output = ByteArrayOutputStream()
        val compiler = ToolProvider.getSystemJavaCompiler()
        val result = compiler.run(null, output, output, "-d", classes.toString(), *files.toTypedArray())
        assertEquals(0, result, output.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass(mainClass).getMethod("run").invoke(null) as String
        }
    }

    @Test fun `printed split overrides compile and execute like source on both sides with single ordered evaluation`() {
        val source = mapOf("fixture/Cloud.java" to """
            package fixture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.level.Level;
            public class Cloud extends LivingEntity {
                public int goals;
                public Cloud(Level level) { super(level); }
                private Entity receiver(DamageSource source) { Trace.add("receiver"); return source.getEntity(); }
                private DamageSource nextSource() { Trace.add("source"); return this.damageSources().thorns(this); }
                private float nextAmount(float amount) { Trace.add("amount"); return amount; }
                @Deprecated
                @Override
                public boolean hurt(DamageSource source, float amount) {
                    if (this.level().isClientSide) {
                        return false;
                    } else {
                        receiver(source).hurt(nextSource(), nextAmount(amount));
                        goals++;
                        if (amount > 2.0F) {
                            return super.hurt(source, amount * 0.1F);
                        }
                        return super.hurt(source, amount);
                    }
                }
            }
            class Shield extends Entity {
                Shield(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) { return false; }
            }
        """)
        val old = project("override-old", oldApi(), source)
        val original = source + oldApi() + mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to oldOverrideHarness())
        val oldResult = compileAndRun("override-old", original, "fixture.Harness")

        val rule = Neo2612DamageOverrides(old.units, old.solver)
        old.units.flatMap(rule::plan).forEach { it() }
        val printed = print(old)
        val migrated = printed.getValue("fixture/Cloud.java")
        assertContains(migrated, "public boolean hurtServer(net.minecraft.server.level.ServerLevel serverLevel, DamageSource source, float amount)")
        assertContains(migrated, "receiver(source).hurtServer(serverLevel, nextSource(), nextAmount(amount));")
        assertContains(migrated, "return super.hurtServer(serverLevel, source, amount * 0.1F);")
        assertContains(migrated, "public boolean hurtClient(DamageSource source)")
        assertContains(migrated, "@Deprecated")
        assertFalse(migrated.contains("this.level().isClientSide"), migrated)

        val target = printed + targetApi() + mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to targetOverrideHarness())
        val targetResult = compileAndRun("override-target", target, "fixture.Harness")
        assertEquals(oldResult, targetResult)
        assertEquals("receiver,source,amount,entity:5.0,mark,living:0.5,entity:0.5,mark;false;1|;false;0|;false;0", targetResult)
    }

    @Test fun `guarded blocks keep original node identities across either composition order and preserve comments`() {
        val source = mapOf("fixture/Composed.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class Composed extends Entity {
                Composed(Level level) { super(level); }
                private void helper() {}
                public boolean hurt(DamageSource source, float amount) {
                    // body-leading-comment
                    if (/* guard-comment */ this.level().isClientSide) {
                        // client-comment
                        return false;
                    } else {
                        // server-comment
                        helper();
                        return super.hurt(source, amount);
                    }
                    // body-trailing-comment
                }
            }
        """)
        for ((order, renameFirst) in listOf("rename-first" to true, "damage-first" to false)) {
            val project = project("composition-$order", oldApi(), source)
            val unit = project.units.single()
            val split = unit.findAll(IfStmt::class.java).single()
            val originalClient = split.thenStmt.asBlockStmt()
            val originalServer = split.elseStmt.orElseThrow().asBlockStmt()
            val helperDeclaration = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "helper" }
            val helperCall = originalServer.findAll(MethodCallExpr::class.java).single { it.nameAsString == "helper" }
            val transportedHurt = originalServer.findAll(MethodCallExpr::class.java).single { it.nameAsString == "hurt" }
            val damage = Neo2612DamageOverrides(project.units, project.solver)
            assertFalse(damage.owns(helperCall), order)
            assertTrue(damage.owns(transportedHurt), order)
            val damageAction = project.units.flatMap(damage::plan).single()
            val boundRename = {
                helperDeclaration.setName("renamedHelper")
                helperCall.setName("renamedHelper")
            }

            if (renameFirst) {
                boundRename()
                damageAction()
            } else {
                damageAction()
                boundRename()
            }

            val server = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "hurtServer" }.body.orElseThrow()
            val client = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "hurtClient" }.body.orElseThrow()
            assertTrue(server === originalServer, order)
            assertTrue(client === originalClient, order)
            assertTrue(server.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renamedHelper" } === helperCall, order)
            assertTrue(damage.owns(transportedHurt), order)

            val production = productionPrint(project).values.single()
            val printed = production.text
            assertContains(printed, "void renamedHelper()")
            assertContains(printed, "renamedHelper();")
            assertContains(printed, "super.hurtServer(serverLevel, source, amount)")
            assertFalse(printed.contains("this.level().isClientSide"), printed)
            val markers = listOf("body-leading-comment", "guard-comment", "client-comment", "server-comment", "body-trailing-comment")
            for (marker in markers) {
                assertEquals(1, Regex(Regex.escape(marker)).findAll(printed).count(), "$order lost or duplicated $marker:\n$printed")
            }
            val restoredCounts = markers.associateWith { marker ->
                production.restoredComments.count { description -> description.contains(marker) }
            }
            assertTrue(restoredCounts.values.all { it <= 1 }, "$order restored one authored comment more than once: $restoredCounts")
            assertEquals(production.restoredComments.size, restoredCounts.values.sum(),
                "$order restored an unknown or uncounted comment: ${production.restoredComments}")
        }
    }

    @Test fun `amount-independent damage keeps its original effects and kill order on both sides`() {
        val source = mapOf("fixture/Shot.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class Shot extends Entity {
                public Shot(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (this.isInvulnerableTo(source)) return false;
                    Trace.add("pop");
                    kill();
                    return true;
                }
            }
            class Vehicle extends Entity {
                Vehicle(Level level) { super(level); }
                @Override public void kill() { Trace.add("eject"); super.kill(); }
            }
        """)
        val old = project("shared-damage", oldApi(), source)
        val damage = Neo2612DamageOverrides(old.units, old.solver)
        val kill = Neo2612EntityKill(old.units, old.solver)
        old.units.forEach { unit -> (damage.plan(unit) + kill.plan(unit)).forEach { it() } }
        val printed = print(old)
        val extra = mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to """
            package fixture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Harness {
                public static String run() {
                    var level = new ServerLevel();
                    var source = new DamageSource(null);
                    boolean server = new Shot(level).hurtServer(level, source, 4.0F);
                    boolean client = new Shot(new Level(true)).hurtClient(source);
                    new Vehicle(level).kill(level);
                    new Vehicle(new Level(true)).kill();
                    return Trace.value() + ";" + server + ";" + client;
                }
            }
        """)
        assertEquals("pop,killed,die,pop,killed,die,eject,killed,die,eject,killed,die;true;true",
            compileAndRun("shared-damage", printed + targetApi() + extra, "fixture.Harness"))
    }

    @Test fun `fresh server parameter avoids every authored identifier`() {
        val source = mapOf("fixture/Collision.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class Collision extends Entity {
                Collision(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (this.level().isClientSide) { return false; } else {
                        int serverLevel = 1;
                        return super.hurt(source, amount + serverLevel);
                    }
                }
            }
        """)
        val project = project("collision", oldApi(), source)
        val rule = Neo2612DamageOverrides(project.units, project.solver)
        project.units.flatMap(rule::plan).forEach { it() }
        val printed = print(project).values.single()
        assertContains(printed, "ServerLevel serverLevel2")
        assertContains(printed, "super.hurtServer(serverLevel2, source, amount + serverLevel)")
        val parsed = JavaParser().parse(printed).result.orElseThrow()
        val client = parsed.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "hurtClient" }
        assertTrue(client.annotations.single { it.nameAsString == "Override" }.isMarkerAnnotationExpr, printed)
    }

    @Test fun `invulnerable plus negated client guarded hurt splits into identical hurtServer and hurtClient hooks`() {
        val source = mapOf("fixture/GuardedBoat.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class GuardedBoat extends Entity {
                private final boolean removed;
                public GuardedBoat(Level level, boolean removed) {
                    super(level);
                    this.removed = removed;
                }
                public boolean isRemoved() { return removed; }
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (this.isInvulnerableTo(source)) {
                        return false;
                    } else if (!this.level().isClientSide && !this.isRemoved()) {
                        Trace.add("boat:" + amount);
                        return true;
                    } else {
                        return true;
                    }
                }
            }
        """)
        val oldProject = project("guarded-boat-old", oldApi(), source)
        val rule = Neo2612DamageOverrides(oldProject.units, oldProject.solver)
        oldProject.units.flatMap(rule::plan).forEach { it() }
        val printed = print(oldProject)
        val boatPrinted = printed.getValue("fixture/GuardedBoat.java")
        assertContains(boatPrinted, "isInvulnerableToBase(source)")
        assertContains(boatPrinted, "public boolean hurtServer(net.minecraft.server.level.ServerLevel serverLevel, DamageSource source, float amount)")
        assertContains(boatPrinted, "public boolean hurtClient(DamageSource source)")

        val targetHarness = mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to """
            package fixture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Harness {
                public static String run() {
                    var sl = new ServerLevel();
                    var cl = new Level(true);
                    var src = new DamageSource(null);
                    boolean s1 = new GuardedBoat(sl, false).hurtServer(sl, src, 3.0F);
                    boolean s2 = new GuardedBoat(sl, true).hurtServer(sl, src, 5.0F);
                    boolean c1 = new GuardedBoat(cl, false).hurtClient(src);
                    return Trace.value() + ";" + s1 + "," + s2 + "," + c1;
                }
            }
        """)
        assertEquals("boat:3.0;true,true,true",
            compileAndRun("guarded-boat-run", printed + targetApi() + targetHarness, "fixture.Harness"))
    }

    @Test fun `client amount effects and existing split hooks refuse atomically`() {
        val effectful = mapOf("fixture/Bad.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class Bad extends Entity {
                Bad(Level level) { super(level); }
                void observe(float amount) {}
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (this.level().isClientSide) { observe(amount); return false; }
                    else { return super.hurt(source, amount); }
                }
            }
        """)
        val bad = project("bad-client", oldApi(), effectful)
        put(bad.root, "gradle.properties", "mod_id=example\n")
        val before = print(bad)
        val error = assertFailsWith<IllegalArgumentException> { Neo2612DamageOverrides(bad.units, bad.solver) }
        assertContains(error.message.orEmpty(), "client branch")
        assertEquals(before, print(bad))
        val clientBad = assertFailsWith<IllegalArgumentException> {
            Neo2612DamageOverrides(bad.units, bad.solver, clientAmount = Neo2612ClientDamageAmount(bad.root, Neo2612GeneratedMixins()))
        }
        assertContains(clientBad.message.orEmpty(), "client branch")
        assertEquals(before, print(bad))

        val collision = mapOf("fixture/BadHook.java" to """
            package fixture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class BadHook extends Entity {
                BadHook(Level level) { super(level); }
                public boolean hurtClient(DamageSource source) { return true; }
                @Override public boolean hurt(DamageSource source, float amount) { return false; }
            }
        """)
        val hooked = project("bad-hook", oldApi(), collision)
        val hookBefore = print(hooked)
        assertFailsWith<IllegalArgumentException> { Neo2612DamageOverrides(hooked.units, hooked.solver) }
        assertEquals(hookBefore, print(hooked))
    }

    @Test fun `client-amount Entity hurt overrides use DualSideBridge cleanly`() {
        val crystal = mapOf("fixture/Crystal.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class Crystal extends Entity {
                public Crystal(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (source.getEntity() instanceof net.minecraft.world.entity.LivingEntity attacker) {
                        Trace.add("attacker:" + attacker);
                    }
                    if (!this.level().isClientSide) {
                        Trace.add("crystal:" + amount);
                    }
                    return !this.isInvulnerableTo(source) && super.hurt(source, amount);
                }
            }
        """)
        val proj = project("dual-side", oldApi(), crystal)
        put(proj.root, "gradle.properties", "mod_id=example\n")
        val mixins = Neo2612GeneratedMixins()
        val clientAmt = Neo2612ClientDamageAmount(proj.root, mixins)
        val defaults = Neo2612EntityHurtDefaults(proj.units)
        val overrides = Neo2612DamageOverrides(proj.units, proj.solver, clientAmount = clientAmt)
        proj.units.forEach { u -> (defaults.plan(u) + overrides.plan(u) + clientAmt.lateActions(u)).forEach { it() } }
        val printed = proj.units.associate { unit ->
            val relative = proj.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
            val text = clientAmt.printed(unit, LexicalPreservingPrinter.print(unit))
            relative to text
        }
        val code = printed.getValue("fixture/Crystal.java")
        assertContains(code, "LegacyClientDamageAmount")
        assertContains(code, clientAmt.bridge)
        assertContains(code, "public boolean hurtServer(net.minecraft.server.level.ServerLevel")
        assertContains(code, "public boolean hurtClient(DamageSource source)")
        assertContains(code, "this.${clientAmt.bridge}(source, 0.0F)")
        assertContains(code, "super.hurtClient(source)")
        assertContains(code, "this.isInvulnerableToBase(source)")
    }

    @Test fun `multipart entity hurt bridges external LivingEntity invulnerability on server and via invoker on client`() {
        val sources = mapOf(
            "fixture/ParentMob.java" to """
                package fixture;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.level.Level;
                public class ParentMob extends LivingEntity {
                    public ParentMob(Level level) { super(level); }
                    @Override public boolean isInvulnerableTo(DamageSource source) { return super.isInvulnerableTo(source); }
                    public boolean attackPart(DamageSource source, float amount) { return amount > 0; }
                }
            """,
            "fixture/PartBody.java" to """
                package fixture;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.level.Level;
                public class PartBody extends Entity {
                    private final ParentMob parent;
                    public PartBody(Level level, ParentMob parent) { super(level); this.parent = parent; }
                    public ParentMob getParent() { return parent; }
                    @Override public boolean hurt(DamageSource source, float amount) {
                        if (this.level().isClientSide && this.getParent() != null && !this.getParent().isInvulnerableTo(source)) {
                            Trace.add("client-send:" + amount);
                        }
                        return !this.isInvulnerableTo(source) && this.getParent().attackPart(source, amount);
                    }
                }
            """,
            "fixture/SubMob.java" to """
                package fixture;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.level.Level;
                public class SubMob extends ParentMob {
                    public SubMob(Level level) { super(level); }
                    @Override public boolean hurt(DamageSource source, float amount) {
                        if (this.isInvulnerableTo(source)) return false;
                        return super.hurt(source, amount * 0.5F);
                    }
                }
            """
        )
        val proj = project("multipart-invuln", oldApi(), sources)
        put(proj.root, "gradle.properties", "mod_id=example\n")
        val mixins = Neo2612GeneratedMixins()
        val clientAmt = Neo2612ClientDamageAmount(proj.root, mixins)
        val overrides = Neo2612DamageOverrides(proj.units, proj.solver, clientAmount = clientAmt)
        proj.units.forEach { u -> (overrides.plan(u) + clientAmt.lateActions(u)).forEach { it() } }
        val printed = proj.units.associate { unit ->
            val relative = proj.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
            relative to clientAmt.printed(unit, LexicalPreservingPrinter.print(unit))
        }
        val partCode = printed.getValue("fixture/PartBody.java")
        assertContains(partCode, "this.getParent().isInvulnerableTo(serverLevel, source)")
        assertContains(partCode, "LegacyEntityInvulnerabilityAccessor) (Object) (this.getParent())).modporter\$damage\$isInvulnerableToBase(source)")
        assertContains(partCode, "!this.isInvulnerableToBase(source)")
        val subCode = printed.getValue("fixture/SubMob.java")
        assertContains(subCode, "if (this.isInvulnerableTo(serverLevel, source))")
        assertContains(subCode, "if (this.isInvulnerableToBase(source))")
        assertTrue(mixins.registered(proj.root).any { it.name == "LegacyEntityInvulnerabilityAccessor" && it.side == Neo2612GeneratedMixins.Side.COMMON })
    }

    @Test fun `plain non-living Entity subclass overriding isInvulnerableTo still fails closed inside hurt`() {
        val sources = mapOf(
            "fixture/CustomPlain.java" to """
                package fixture;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.level.Level;
                public class CustomPlain extends Entity {
                    public CustomPlain(Level level) { super(level); }
                    @Override public boolean isInvulnerableTo(DamageSource source) { return true; }
                    @Override public boolean hurt(DamageSource source, float amount) {
                        return !this.isInvulnerableTo(source) && super.hurt(source, amount);
                    }
                }
            """
        )
        val proj = project("custom-plain-invuln-neg", oldApi(), sources)
        put(proj.root, "gradle.properties", "mod_id=example\n")
        val mixins = Neo2612GeneratedMixins()
        val clientAmt = Neo2612ClientDamageAmount(proj.root, mixins)
        val before = print(proj)
        assertFailsWith<IllegalArgumentException> {
            Neo2612DamageOverrides(proj.units, proj.solver, clientAmount = clientAmt)
        }
        assertEquals(before, print(proj))
        assertTrue(mixins.registered(proj.root).isEmpty())
    }

    @Test fun `passive mixin entities are excluded and explicit mixin hurt overrides fail closed`() {
        val passiveSource = mapOf("fixture/ProjectileMixin.java" to """
            package fixture;
            import net.minecraft.world.entity.projectile.Projectile;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Projectile.class)
            abstract class ProjectileMixin extends Projectile {
                protected ProjectileMixin(Level level) { super(level); }
            }
        """)
        val passive = project("passive-mixin", oldApi(), passiveSource)
        val passiveBefore = print(passive)
        val defaults = Neo2612EntityHurtDefaults(passive.units)
        assertTrue(passive.units.flatMap(defaults::plan).isEmpty())
        assertEquals(passiveBefore, print(passive))

        val explicitSource = mapOf("fixture/EntityMixin.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Overwrite;
            @Mixin(Entity.class)
            abstract class EntityMixin {
                @Overwrite public boolean hurt(DamageSource source, float amount) { return false; }
            }
        """)
        val explicit = project("explicit-mixin", oldApi(), explicitSource)
        val explicitBefore = print(explicit)
        val error = assertFailsWith<IllegalArgumentException> { Neo2612DamageOverrides(explicit.units, explicit.solver) }
        assertContains(error.message.orEmpty(), "Mixin Entity#hurt")
        assertEquals(explicitBefore, print(explicit))
    }

    @Test fun `default Entity body covers direct Projectile and project base once and preserves mark on both sides`() {
        val source = mapOf("fixture/Defaults.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.projectile.Projectile;
            import net.minecraft.world.level.Level;
            class Direct extends Entity { Direct(Level level) { super(level); } }
            class Shot extends Projectile { Shot(Level level) { super(level); } }
            abstract class Base extends Entity { Base(Level level) { super(level); } }
            class Child extends Base { Child(Level level) { super(level); } }
            class NativeLiving extends LivingEntity { NativeLiving(Level level) { super(level); } }
            class Plain {}
        """)
        val old = project("defaults", oldApi(), source)
        val rule = Neo2612EntityHurtDefaults(old.units)
        old.units.flatMap(rule::plan).forEach { it() }
        val unit = old.units.single()
        fun type(name: String) = unit.findAll(ClassOrInterfaceDeclaration::class.java).single { it.nameAsString == name }
        for (name in listOf("Direct", "Shot", "Base")) {
            val declaration = type(name)
            assertEquals(1, declaration.methods.count { it.nameAsString == "hurtServer" }, name)
            assertEquals(1, declaration.methods.count { it.nameAsString == "hurtClient" }, name)
            assertTrue(declaration.methods.filter { it.nameAsString in setOf("hurtServer", "hurtClient") }
                .all { it.body.orElseThrow().toString().contains("markHurt()") }, name)
        }
        for (name in listOf("Child", "NativeLiving", "Plain")) {
            assertTrue(type(name).methods.none { it.nameAsString == "hurtServer" || it.nameAsString == "hurtClient" }, name)
        }

        val printed = print(old)
        val oldResult = compileAndRun("defaults-old", source + oldApi() + mapOf(
            "fixture/Trace.java" to trace(), "fixture/Harness.java" to oldDefaultsHarness()), "fixture.Harness")
        val targetResult = compileAndRun("defaults-target", printed + targetApi() + mapOf(
            "fixture/Trace.java" to trace(), "fixture/Harness.java" to targetDefaultsHarness()), "fixture.Harness")
        assertEquals(oldResult, targetResult)
        assertEquals("2,2,2", targetResult)
    }

    @Test fun `custom invulnerability and preexisting default hook fail before any class changes`() {
        val invulnerable = mapOf("fixture/Custom.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class Custom extends Entity {
                Custom(Level level) { super(level); }
                @Override public boolean isInvulnerableTo(DamageSource source) { return true; }
            }
        """)
        val custom = project("custom-invulnerable", oldApi(), invulnerable)
        val before = print(custom)
        val error = assertFailsWith<IllegalArgumentException> { Neo2612EntityHurtDefaults(custom.units) }
        assertContains(error.message.orEmpty(), "isInvulnerableTo")
        assertEquals(before, print(custom))

        val hook = mapOf("fixture/DefaultHook.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            class DefaultHook extends Entity {
                DefaultHook(Level level) { super(level); }
                public boolean hurtClient(DamageSource source) { return true; }
            }
        """)
        val hooked = project("default-hook", oldApi(), hook)
        val hookBefore = print(hooked)
        assertFailsWith<IllegalArgumentException> { Neo2612EntityHurtDefaults(hooked.units) }
        assertEquals(hookBefore, print(hooked))
    }

    private fun trace() = """
        package fixture;
        public final class Trace {
            private static final StringBuilder VALUE = new StringBuilder();
            public static void add(String value) { if (VALUE.length() > 0) VALUE.append(','); VALUE.append(value); }
            public static void clear() { VALUE.setLength(0); }
            public static String value() { return VALUE.toString(); }
        }
    """

    private fun oldOverrideHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.level.Level;
        public final class Harness {
            public static String run() {
                ServerLevel server = new ServerLevel(); Entity attacker = new Entity(server); Cloud cloud = new Cloud(server);
                Trace.clear(); boolean serverResult = cloud.hurt(new DamageSource(attacker), 5.0F);
                String a = Trace.value() + ";" + serverResult + ";" + cloud.goals;
                Cloud client = new Cloud(new Level(true)); Trace.clear(); boolean clientResult = client.hurt(new DamageSource(attacker), 5.0F);
                String b = Trace.value() + ";" + clientResult + ";" + client.goals;
                Shield shield = new Shield(server); Trace.clear(); boolean shieldResult = shield.hurt(new DamageSource(attacker), 1.0F);
                return a + "|" + b + "|" + Trace.value() + ";" + shieldResult + ";0";
            }
        }
    """

    private fun targetOverrideHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.level.Level;
        public final class Harness {
            public static String run() {
                ServerLevel server = new ServerLevel(); Entity attacker = new Entity(server); Cloud cloud = new Cloud(server);
                Trace.clear(); boolean serverResult = cloud.hurtServer(server, new DamageSource(attacker), 5.0F);
                String a = Trace.value() + ";" + serverResult + ";" + cloud.goals;
                Cloud client = new Cloud(new Level(true)); Trace.clear(); boolean clientResult = client.hurtClient(new DamageSource(attacker));
                String b = Trace.value() + ";" + clientResult + ";" + client.goals;
                Shield shield = new Shield(server); Trace.clear(); boolean shieldResult = shield.hurtServer(server, new DamageSource(attacker), 1.0F);
                return a + "|" + b + "|" + Trace.value() + ";" + shieldResult + ";0";
            }
        }
    """

    private fun oldDefaultsHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.damagesource.DamageSource;
        public final class Harness {
            private static int run(net.minecraft.world.entity.Entity entity) {
                entity.hurt(new DamageSource(null), 1.0F); entity.hurt(new DamageSource(null), 1.0F); return entity.marks;
            }
            public static String run() { ServerLevel level = new ServerLevel(); return run(new Direct(level)) + "," + run(new Shot(level)) + "," + run(new Child(level)); }
        }
    """

    private fun targetDefaultsHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.damagesource.DamageSource;
        public final class Harness {
            private static int run(net.minecraft.world.entity.Entity entity, ServerLevel level) {
                entity.hurtServer(level, new DamageSource(null), 1.0F); entity.hurtClient(new DamageSource(null)); return entity.marks;
            }
            public static String run() { ServerLevel level = new ServerLevel(); return run(new Direct(level), level) + "," + run(new Shot(level), level) + "," + run(new Child(level), level); }
        }
    """

    private fun oldApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Entity {
                protected final Level level; public int marks;
                public Entity(Level level) { this.level = level; }
                protected Level level() { return level; }
                public boolean hurt(DamageSource source, float amount) { if (isInvulnerableTo(source)) return false; fixture.Trace.add("entity:" + amount); markHurt(); return false; }
                public boolean isInvulnerableTo(DamageSource source) { return false; }
                public void kill() {}
                protected void markHurt() { marks++; fixture.Trace.add("mark"); }
                public DamageSources damageSources() { return new DamageSources(); }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class LivingEntity extends Entity {
                public LivingEntity(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) { fixture.Trace.add("living:" + amount); return super.hurt(source, amount); }
            }
        """,
        "net/minecraft/world/entity/projectile/Projectile.java" to """
            package net.minecraft.world.entity.projectile;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class Projectile extends Entity { public Projectile(Level level) { super(level); } }
        """
    )

    private fun targetApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Entity {
                protected final Level level; public int marks;
                public Entity(Level level) { this.level = level; }
                protected Level level() { return level; }
                public final void hurt(DamageSource source, float amount) { if (level instanceof ServerLevel server) hurtServer(server, source, amount); }
                public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { if (isInvulnerableToBase(source)) return false; fixture.Trace.add("entity:" + amount); markHurt(); return false; }
                public boolean hurtClient(DamageSource source) { return false; }
                public void kill(ServerLevel level) { remove(RemovalReason.KILLED); gameEvent(net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE); }
                public enum RemovalReason { KILLED }
                public void remove(RemovalReason reason) { fixture.Trace.add("killed"); }
                public void gameEvent(net.minecraft.world.level.gameevent.GameEvent event) { fixture.Trace.add("die"); }
                protected final boolean isInvulnerableToBase(DamageSource source) { return false; }
                protected void markHurt() { marks++; fixture.Trace.add("mark"); }
                public DamageSources damageSources() { return new DamageSources(); }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class LivingEntity extends Entity {
                public LivingEntity(Level level) { super(level); }
                @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { fixture.Trace.add("living:" + amount); return super.hurtServer(level, source, amount); }
                @Override public boolean hurtClient(DamageSource source) { fixture.Trace.add("living-client"); return super.hurtClient(source); }
            }
        """,
        "net/minecraft/world/entity/projectile/Projectile.java" to """
            package net.minecraft.world.entity.projectile;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class Projectile extends Entity {
                public Projectile(Level level) { super(level); }
                @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { if (!isInvulnerableToBase(source)) markHurt(); return false; }
            }
        """
    )

    private fun commonApi(): Map<String, String> = mapOf(
        "net/minecraft/world/level/gameevent/GameEvent.java" to """
            package net.minecraft.world.level.gameevent;
            public enum GameEvent { ENTITY_DIE }
        """,
        "net/minecraft/world/level/Level.java" to """
            package net.minecraft.world.level;
            public class Level { public final boolean isClientSide; public Level(boolean client) { this.isClientSide = client; } }
        """,
        "net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel extends net.minecraft.world.level.Level { public ServerLevel() { super(false); } }
        """,
        "net/minecraft/world/damagesource/DamageSource.java" to """
            package net.minecraft.world.damagesource;
            public class DamageSource {
                private final net.minecraft.world.entity.Entity entity;
                public DamageSource(net.minecraft.world.entity.Entity entity) { this.entity = entity; }
                public net.minecraft.world.entity.Entity getEntity() { return entity; }
            }
        """,
        "net/minecraft/world/entity/DamageSources.java" to """
            package net.minecraft.world.entity;
            public class DamageSources { public net.minecraft.world.damagesource.DamageSource thorns(Entity entity) { return new net.minecraft.world.damagesource.DamageSource(entity); } }
        """,
        "org/spongepowered/asm/mixin/Mixin.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Mixin { Class<?>[] value() default {}; }
        """,
        "org/spongepowered/asm/mixin/Overwrite.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Overwrite {}
        """
    )
}
