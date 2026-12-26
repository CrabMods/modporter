package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityHurtDefaults
import com.modporter.rules.neoforge1211to2612.Neo2612EntityPhysicalContracts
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
import kotlin.io.path.writeText
import kotlin.streams.toList
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612EntityContractsTest {
    @TempDir lateinit var temp: Path

    private data class Project(
        val root: Path,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )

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
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="Apache-2.0"
            [[mods]]
            modId="contracts"
            version="1"
            displayName="Contracts"
        """)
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

    private fun print(project: Project): Map<String, String> = project.units.associate { unit ->
        val relative = project.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
        val (printed, _) = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), project.parser)
        Neo2612PrintedSource.verify(unit, printed, project.parser)
        relative to printed
    }

    private fun generated(project: Project, mixins: Neo2612GeneratedMixins): Map<String, String> =
        mixins.javaSources(project.root).mapKeys { (path, _) -> project.root.relativize(path).toString().replace('\\', '/') }

    private fun compileAndRun(name: String, sources: Map<String, String>, mainClass: String): String {
        val root = temp.resolve("compile-$name")
        sources.forEach { (path, source) -> put(root, path, source) }
        val classes = root.resolve("classes").createDirectories()
        val files = Files.walk(root).use { stream -> stream.filter { it.toString().endsWith(".java") }.map { it.toString() }.toList() }
        val output = ByteArrayOutputStream()
        val result = ToolProvider.getSystemJavaCompiler().run(null, output, output, "-d", classes.toString(), *files.toTypedArray())
        assertEquals(0, result, output.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL())).use { loader ->
            loader.loadClass(mainClass).getMethod("run").invoke(null).toString()
        }
    }

    @Test fun `final PrimedTnt emits guarded server mixin and runnable client override shape`() {
        val source = mapOf("fixture/Bomb.java" to """
            package fixture;
            import net.minecraft.world.entity.item.PrimedTnt;
            import net.minecraft.world.level.Level;
            class Bomb extends PrimedTnt { Bomb(Level level) { super(level); } }
        """)
        val old = project("primed-default", oldDamageApi(), source)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityHurtDefaults(old.units, old.root, mixins)
        old.units.flatMap(rule::plan).forEach { it() }
        val bomb = old.units.single().findAll(ClassOrInterfaceDeclaration::class.java).single { it.nameAsString == "Bomb" }
        assertTrue(bomb.methods.any { it.nameAsString == "hurtClient" })
        assertFalse(bomb.methods.any { it.nameAsString == "hurtServer" })

        val printed = print(old)
        val generated = generated(old, mixins)
        assertEquals(1, generated.size)
        val mixin = generated.values.single()
        assertContains(mixin, "name.equals(\"fixture.Bomb\")")
        assertContains(mixin, "this.isInvulnerableToBase(source)")
        assertContains(mixin, "this.markHurt()")
        assertContains(mixin, "hurtServer(Lnet/minecraft/server/level/ServerLevel;")
        assertEquals(
            "60d1d1bf3bb5e4628c814567be0bf40e4a3d088ac81b2157f79e215ef5a976eb",
            mixins.registered(old.root).single().targetSourceSha256
        )
        generated.values.forEach { assertTrue(JavaParser().parse(it).isSuccessful, it) }

        val oldResult = compileAndRun("primed-old", source + oldDamageApi() + mapOf("fixture/Harness.java" to oldDamageHarness()), "fixture.Harness")
        val targetResult = compileAndRun(
            "primed-target",
            printed + generated + targetDamageApi() + mixinApi() + mapOf("fixture/Harness.java" to targetDamageHarness()),
            "fixture.Harness"
        )
        assertEquals("1,1", oldResult)
        assertEquals("0,1", targetResult)
    }

    @Test fun `guarded PrimedTnt ancestor refuses explicit legacy hurt descendant`() {
        val source = mapOf("fixture/Bombs.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.item.PrimedTnt;
            import net.minecraft.world.level.Level;
            class BaseBomb extends PrimedTnt { BaseBomb(Level level) { super(level); } }
            class CustomBomb extends BaseBomb {
                CustomBomb(Level level) { super(level); }
                @Override public boolean hurt(DamageSource source, float amount) { return true; }
            }
        """)
        val old = project("primed-explicit-descendant", oldDamageApi(), source)
        val before = print(old)
        val mixins = Neo2612GeneratedMixins()
        val error = assertFailsWith<IllegalArgumentException> { Neo2612EntityHurtDefaults(old.units, old.root, mixins) }
        assertContains(error.message.orEmpty(), "explicit 1.21.1 hurt overrides")
        assertEquals(before, print(old))
        assertTrue(mixins.registered(old.root).isEmpty())
    }

    @Test fun `final FallingBlockEntity keeps equivalent native hurtServer and emits only hurtClient without mixin`() {
        val source = mapOf("fixture/Sand.java" to """
            package fixture;
            import net.minecraft.world.entity.item.FallingBlockEntity;
            import net.minecraft.world.level.Level;
            class Sand extends FallingBlockEntity { Sand(Level level) { super(level); } }
        """)
        val api = oldDamageApi() + mapOf(
            "net/minecraft/world/entity/item/FallingBlockEntity.java" to """
                package net.minecraft.world.entity.item;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.level.Level;
                public class FallingBlockEntity extends Entity { public FallingBlockEntity(Level level) { super(level); } }
            """
        )
        val old = project("falling-default", api, source)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityHurtDefaults(old.units, old.root, mixins)
        old.units.flatMap(rule::plan).forEach { it() }
        val sand = old.units.single().findAll(ClassOrInterfaceDeclaration::class.java).single { it.nameAsString == "Sand" }
        assertTrue(sand.methods.any { it.nameAsString == "hurtClient" })
        assertFalse(sand.methods.any { it.nameAsString == "hurtServer" })
        assertTrue(mixins.registered(old.root).isEmpty(), "FallingBlockEntity already performs markHurt on 26.1.2 server; no mixin needed")
    }

    @Test fun `custom source invulnerability refuses final bridge before mutation`() {
        val source = mapOf("fixture/CustomBomb.java" to """
            package fixture;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.item.PrimedTnt;
            import net.minecraft.world.level.Level;
            class CustomBomb extends PrimedTnt {
                CustomBomb(Level level) { super(level); }
                @Override public boolean isInvulnerableTo(DamageSource source) { return true; }
            }
        """)
        val old = project("primed-custom-invulnerability", oldDamageApi(), source)
        val before = print(old)
        val mixins = Neo2612GeneratedMixins()
        val error = assertFailsWith<IllegalArgumentException> { Neo2612EntityHurtDefaults(old.units, old.root, mixins) }
        assertContains(error.message.orEmpty(), "isInvulnerableTo")
        assertEquals(before, print(old))
        assertTrue(mixins.registered(old.root).isEmpty())
    }

    @Test fun `physical contracts retain owned nodes and match old target model traces`() {
        val source = physicalSource()
        val old = project("physical-contracts", oldPhysicalApi(), source)
        val unit = old.units.single()
        fun method(name: String) = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == name }
        val fluidBody = method("updateInWaterStateAndDoFluidPushing").body.orElseThrow()
        val experienceSuper = method("getBaseExperienceReward").findAll(MethodCallExpr::class.java).single { it.scope.orElse(null)?.toString() == "super" }
        val collisionBody = method("canBeCollidedWith").body.orElseThrow()
        val damageCall = method("boost").findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBaseDamage" }
        val damageReceiver = damageCall.scope.orElseThrow()
        val unrelated = unit.findAll(ClassOrInterfaceDeclaration::class.java).single { it.nameAsString == "Other" }

        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityPhysicalContracts(old.root, old.units, old.solver, mixins)
        val evidence = rule.notes().joinToString("\n") { it.text }
        assertContains(evidence, "net/minecraft/world/entity/Entity.java")
        assertContains(evidence, "8e4d7b36eeea5de997d064ae7f9863d22b702eb650fd7eb22982ebdf76907839")
        assertContains(evidence, "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd")
        assertContains(evidence, "63098392c95d86eba2dd9a3fc03030555f2c8e0ed11057d7b7659b24b5ff67a9")
        assertContains(evidence, "a459d590ad0a5ff8e78df221779b41b500daafcf35b5271a0ae33a0837ae9fe9")
        assertContains(evidence, "d68105115150056f1a2bcea1ead6ffa5416e6b030c0213cc8228fec4d7efbc96")
        old.units.flatMap(rule::plan).forEach { it() }
        old.units.flatMap(rule::lateActions).forEach { it() }

        assertSame(fluidBody, method("updateFluidInteraction").body.orElseThrow())
        assertSame(experienceSuper, method("getBaseExperienceReward").findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBaseExperienceReward" })
        assertEquals("net.minecraft.server.level.ServerLevel", method("getBaseExperienceReward").getParameter(0).typeAsString)
        assertSame(collisionBody, method("canBeCollidedWith").body.orElseThrow())
        assertEquals("net.minecraft.world.entity.Entity", method("canBeCollidedWith").getParameter(0).typeAsString)
        assertSame(damageCall, method("boost").findAll(MethodCallExpr::class.java).single { it.nameAsString.contains("baseDamage") })
        assertTrue(damageReceiver.parentNode.isPresent)
        assertTrue(unit.findAll(MethodDeclaration::class.java).none { it.nameAsString == "checkInsideBlocks" })
        assertContains(unrelated.toString(), "boolean hasImpulse")
        assertContains(unrelated.toString(), "hasImpulse = true")

        val printed = print(old)
        val generated = generated(old, mixins)
        assertEquals(1, generated.size)
        assertContains(generated.values.single(), "@Accessor(\"baseDamage\")")
        assertContains(generated.values.single(), "modporter\$contracts\$baseDamage")
        generated.values.forEach { assertTrue(JavaParser().parse(it).isSuccessful, it) }
        val migrated = printed.values.single()
        assertContains(migrated, "updateFluidInteraction")
        assertContains(migrated, "getBaseExperienceReward(net.minecraft.server.level.ServerLevel serverLevel)")
        assertContains(migrated, "canBeCollidedWith(net.minecraft.world.entity.Entity other)")
        assertContains(migrated, "needsSync = true")
        assertContains(migrated, "isInGround()")
        assertFalse(migrated.contains("2.0"))

        val oldResult = compileAndRun(
            "physical-old",
            source + oldPhysicalApi() + mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to oldPhysicalHarness()),
            "fixture.Harness"
        )
        val targetResult = compileAndRun(
            "physical-target",
            printed + generated + targetPhysicalApi() + mixinApi() +
                mapOf("fixture/Trace.java" to trace(), "fixture/Harness.java" to targetPhysicalHarness()),
            "fixture.Harness"
        )
        assertEquals(oldResult, targetResult)
        assertEquals("fluid|true|5|false|true|3.0|true", targetResult)
    }

    @Test fun `water animal air override forwards the server context and leaves unrelated methods alone`() {
        val waterAnimal = "net/minecraft/world/entity/animal/WaterAnimal.java"
        val api = mapOf(waterAnimal to """
            package net.minecraft.world.entity.animal;
            public class WaterAnimal {
                protected void handleAirSupply(int air) {}
            }
        """)
        val candidate = project("water-air-supply", api, mapOf("fixture/Fish.java" to """
            package fixture;
            import net.minecraft.world.entity.animal.WaterAnimal;
            public class Fish extends WaterAnimal {
                @Override protected void handleAirSupply(int air) {
                    int serverLevel = 2;
                    super.handleAirSupply(air + serverLevel);
                }
            }
        """, "fixture/Other.java" to """
            package fixture;
            class Other {
                void handleAirSupply(int air) {}
                void preserve() { handleAirSupply(9); }
            }
        """))
        val rule = Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
        candidate.units.flatMap(rule::plan).forEach { it() }
        val printed = print(candidate)
        assertContains(printed.getValue("fixture/Fish.java"), "super.handleAirSupply(serverLevel2, air + serverLevel)")
        assertContains(printed.getValue("fixture/Other.java"), "handleAirSupply(9)")
        val targetApi = mapOf(
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel { public int air; }
            """,
            waterAnimal to """
                package net.minecraft.world.entity.animal;
                import net.minecraft.server.level.ServerLevel;
                public class WaterAnimal {
                    protected void handleAirSupply(ServerLevel level, int air) { level.air = air; }
                    public final void tick(ServerLevel level) { handleAirSupply(level, 8); }
                }
            """,
            "fixture/Harness.java" to """
                package fixture;
                import net.minecraft.server.level.ServerLevel;
                public class Harness {
                    public static String run() {
                        ServerLevel level = new ServerLevel();
                        new Fish().tick(level);
                        return Integer.toString(level.air);
                    }
                }
            """
        )
        assertEquals("10", compileAndRun("water-air-supply-target", printed + targetApi, "fixture.Harness"))
    }

    @Test fun `two-entity vehicle collision helper threads other Entity into canBeCollidedWith`() {
        val source = mapOf("fixture/BoatHelper.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            public class BoatHelper {
                public static boolean canVehicleCollide(Entity vehicle, Entity entity) {
                    return entity.canBeCollidedWith() && !vehicle.isPassengerOfSameVehicle(entity);
                }
            }
        """)
        val api = oldPhysicalApi().toMutableMap()
        api["net/minecraft/world/entity/Entity.java"] = api.getValue("net/minecraft/world/entity/Entity.java")
            .replace("public final boolean collide() { return canBeCollidedWith(); }",
                "public final boolean collide() { return canBeCollidedWith(); }\n                public boolean isPassengerOfSameVehicle(Entity other) { return false; }")
        val candidate = project("vehicle-collide", api, source)
        val rule = Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
        candidate.units.flatMap(rule::plan).forEach { it() }
        candidate.units.flatMap(rule::lateActions).forEach { it() }
        val text = print(candidate).values.single()
        assertContains(text, "entity.canBeCollidedWith(vehicle)")
    }

    @Test fun `entity collision override passes its counterpart into the migrated predicate`() {
        val path = "fixture/OwnCollision.java"
        val source = mapOf(path to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            public class OwnCollision extends Entity {
                @Override public boolean canBeCollidedWith() { return !noPhysics; }
                @Override public boolean canCollideWith(Entity peer) {
                    return peer instanceof OwnCollision && canBeCollidedWith() && super.canCollideWith(peer);
                }
                void syncPeer(Entity peer) {
                    if (peer instanceof OwnCollision checked) checked.hasImpulse = true;
                }
            }
        """)
        val api = oldPhysicalApi().toMutableMap()
        val entity = "net/minecraft/world/entity/Entity.java"
        api[entity] = api.getValue(entity).replace("public boolean canBeCollidedWith()",
            "public boolean canCollideWith(Entity other) { return other != this; } public boolean canBeCollidedWith()")
        val candidate = project("entity-collision", api, source)
        val rule = Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
        candidate.units.flatMap(rule::plan).forEach { it() }
        candidate.units.flatMap(rule::lateActions).forEach { it() }
        val text = print(candidate).getValue(path)
        assertContains(text, "peer instanceof OwnCollision && canBeCollidedWith(peer) && super.canCollideWith(peer)")
        assertContains(text, "checked.needsSync = true")
    }

    @Test fun `single-entity canBeCollidedWith query passes null while ambiguous second Entity refuses`() {
        val api = oldPhysicalApi().toMutableMap()
        val entity = "net/minecraft/world/entity/Entity.java"
        api[entity] = api.getValue(entity).replace(
            "public boolean canBeCollidedWith()",
            "public boolean canCollideWith(Entity other) { return other != this; } public boolean canBeCollidedWith()"
        )
        val positive = mapOf(
            "fixture/ExpandEntity.java" to """
                package fixture;
                import net.minecraft.world.entity.Entity;
                public class ExpandEntity {
                    public static boolean canBeCollidedWith(Entity internal) {
                        return internal.canBeCollidedWith();
                    }
                }
            """,
            "fixture/PeerCollision.java" to """
                package fixture;
                import net.minecraft.world.entity.Entity;
                public class PeerCollision extends Entity {
                    @Override public boolean canBeCollidedWith() {
                        return super.canBeCollidedWith();
                    }
                    @Override public boolean canCollideWith(Entity other) {
                        return other.canBeCollidedWith();
                    }
                }
            """
        )
        val ok = project("collision-null-and-peer", api, positive)
        val rule = Neo2612EntityPhysicalContracts(ok.root, ok.units, ok.solver, Neo2612GeneratedMixins())
        ok.units.flatMap(rule::plan).forEach { it() }
        ok.units.flatMap(rule::lateActions).forEach { it() }
        val printed = print(ok)
        assertContains(printed.getValue("fixture/ExpandEntity.java"), "internal.canBeCollidedWith(null)")
        assertContains(printed.getValue("fixture/PeerCollision.java"), "super.canBeCollidedWith(other)")
        assertContains(printed.getValue("fixture/PeerCollision.java"), "other.canBeCollidedWith(this)")

        val ambiguous = mapOf("fixture/AmbiguousCollision.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            public class AmbiguousCollision {
                public static boolean check(Entity first, Entity second) {
                    return first.canBeCollidedWith();
                }
            }
        """)
        val bad = project("collision-ambiguous", api, ambiguous)
        val err = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(bad.root, bad.units, bad.solver, Neo2612GeneratedMixins())
        }
        assertContains(err.message.orEmpty(), "no proven 26.1.2 other entity")
    }

    @Test fun `non-empty checkInsideBlocks overrides and entity calls rename to applyEffectsFromBlocks`() {
        val source = mapOf("fixture/InsideCaller.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            public class InsideCaller extends Entity {
                @Override
                protected void checkInsideBlocks() {
                    Trace.add("inside");
                }
                public void tick() {
                    this.checkInsideBlocks();
                }
            }
            class SimpleProjectile extends Entity {
                public void tick() {
                    this.checkInsideBlocks();
                }
            }
        """)
        val candidate = project("inside-effects", oldPhysicalApi(), source)
        val rule = Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
        candidate.units.flatMap(rule::plan).forEach { it() }
        candidate.units.flatMap(rule::lateActions).forEach { it() }
        val text = print(candidate).values.single()
        assertContains(text, "protected void applyEffectsFromBlocks()")
        assertContains(text, "this.applyEffectsFromBlocks();")
        assertFalse(text.contains("checkInsideBlocks"))
    }

    @Test fun `this getBaseExperienceReward inside ServerLevel instanceof guard threads ServerLevel`() {
        val source = mapOf("fixture/Boss.java" to """
            package fixture;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.LivingEntity;
            public class Boss extends LivingEntity {
                private net.minecraft.world.level.Level level;
                public net.minecraft.world.level.Level level() { return level; }
                void drop(boolean ready) {
                    if (this.level() instanceof ServerLevel && ready) {
                        int reward = this.getBaseExperienceReward();
                        Trace.add("xp=" + reward);
                    }
                }
            }
        """)
        val candidate = project("guarded-xp", oldPhysicalApi(), source)
        val rule = Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
        candidate.units.flatMap(rule::plan).forEach { it() }
        candidate.units.flatMap(rule::lateActions).forEach { it() }
        val text = print(candidate).values.single()
        assertContains(text, "this.getBaseExperienceReward((net.minecraft.server.level.ServerLevel) this.level())")

        val unguardedSource = mapOf("fixture/UnsafeBoss.java" to """
            package fixture;
            import net.minecraft.world.entity.LivingEntity;
            public class UnsafeBoss extends LivingEntity {
                int drop() { return this.getBaseExperienceReward(); }
            }
        """)
        val unsafe = project("unguarded-xp", oldPhysicalApi(), unguardedSource)
        assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(unsafe.root, unsafe.units, unsafe.solver, Neo2612GeneratedMixins())
        }
    }

    @Test fun `unsafe noPhysics false and arrow state writes refuse without partial edits`() {
        val unsafeNoPhysics = mapOf("fixture/Unsafe.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class Unsafe extends Entity {
                Unsafe() { this.noPhysics = false; }
                @Override protected void checkInsideBlocks() {}
            }
        """)
        val noPhysics = project("unsafe-no-physics", oldPhysicalApi(), unsafeNoPhysics)
        val beforeNoPhysics = print(noPhysics)
        val noPhysicsError = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(noPhysics.root, noPhysics.units, noPhysics.solver, Neo2612GeneratedMixins())
        }
        assertContains(noPhysicsError.message.orEmpty(), "noPhysics=true")
        assertEquals(beforeNoPhysics, print(noPhysics))

        val targetGateCollision = mapOf("fixture/GateCollision.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class GateGhost extends Entity {
                GateGhost() { this.noPhysics = true; }
                @Override protected void checkInsideBlocks() {}
            }
            class GateOverride extends GateGhost {
                protected boolean isAffectedByBlocks() { return true; }
            }
        """)
        val gate = project("target-gate-collision", oldPhysicalApi(), targetGateCollision)
        val beforeGate = print(gate)
        val gateError = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(gate.root, gate.units, gate.solver, Neo2612GeneratedMixins())
        }
        assertContains(gateError.message.orEmpty(), "project isAffectedByBlocks hook")
        assertEquals(beforeGate, print(gate))

        fun assertAncestorRefusal(
            name: String,
            api: Map<String, String>,
            source: Map<String, String>,
            expected: String,
            ancestor: String
        ) {
            assertTrue(api.values.none { it.contains("isAffectedByBlocks") }, "old fixture must not define the target-only gate")
            val candidate = project(name, api, source)
            val before = print(candidate)
            val error = assertFailsWith<IllegalArgumentException> {
                Neo2612EntityPhysicalContracts(candidate.root, candidate.units, candidate.solver, Neo2612GeneratedMixins())
            }
            assertContains(error.message.orEmpty(), expected)
            assertContains(error.message.orEmpty(), ancestor)
            assertEquals(before, print(candidate))
        }

        assertAncestorRefusal(
            "vex-native-gate",
            oldPhysicalApi() + mapOf("net/minecraft/world/entity/monster/Vex.java" to """
                package net.minecraft.world.entity.monster;
                public class Vex extends net.minecraft.world.entity.Entity {}
            """),
            mapOf("fixture/VexGhost.java" to """
                package fixture;
                import net.minecraft.world.entity.monster.Vex;
                class VexGhost extends Vex {
                    VexGhost() { this.noPhysics = true; }
                    @Override protected void checkInsideBlocks() {}
                }
            """),
            "target-native isAffectedByBlocks override",
            "net.minecraft.world.entity.monster.Vex"
        )
        assertAncestorRefusal(
            "shulker-bullet-native-gate",
            oldPhysicalApi() + mapOf("net/minecraft/world/entity/projectile/ShulkerBullet.java" to """
                package net.minecraft.world.entity.projectile;
                public class ShulkerBullet extends net.minecraft.world.entity.Entity {}
            """),
            mapOf("fixture/ShulkerGhost.java" to """
                package fixture;
                import net.minecraft.world.entity.projectile.ShulkerBullet;
                class ShulkerGhost extends ShulkerBullet {
                    ShulkerGhost() { this.noPhysics = true; }
                    @Override protected void checkInsideBlocks() {}
                }
            """),
            "target-native isAffectedByBlocks override",
            "net.minecraft.world.entity.projectile.ShulkerBullet"
        )
        assertAncestorRefusal(
            "dependency-native-gate-unproven",
            oldPhysicalApi() + mapOf("dependency/ForeignEntity.java" to """
                package dependency;
                public class ForeignEntity extends net.minecraft.world.entity.Entity {}
            """),
            mapOf("fixture/DependencyGhost.java" to """
                package fixture;
                import dependency.ForeignEntity;
                class DependencyGhost extends ForeignEntity {
                    DependencyGhost() { this.noPhysics = true; }
                    @Override protected void checkInsideBlocks() {}
                }
            """),
            "non-Minecraft dependency superclass",
            "dependency.ForeignEntity"
        )

        val arrowWrite = mapOf("fixture/BadArrow.java" to """
            package fixture;
            import net.minecraft.world.entity.projectile.AbstractArrow;
            class BadArrow extends AbstractArrow { void land() { this.inGround = true; } }
        """)
        val arrow = project("unsafe-arrow-write", oldPhysicalApi(), arrowWrite)
        val beforeArrow = print(arrow)
        val arrowError = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(arrow.root, arrow.units, arrow.solver, Neo2612GeneratedMixins())
        }
        assertContains(arrowError.message.orEmpty(), "writes need a separate setter transport")
        assertEquals(beforeArrow, print(arrow))
    }

    @Test fun `project Entity updateInWaterStateAndDoFluidPushing calls rename to updateFluidInteraction and mixin calls refuse`() {
        val source = mapOf("fixture/CallFluid.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class CallFluid extends Entity {
                boolean step() {
                    return this.updateInWaterStateAndDoFluidPushing() && super.updateInWaterStateAndDoFluidPushing();
                }
            }
        """)
        val old = project("fluid-call", oldPhysicalApi(), source)
        val unit = old.units.single()
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityPhysicalContracts(old.root, old.units, old.solver, mixins)
        rule.plan(unit).forEach { it() }
        rule.lateActions(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "this.updateFluidInteraction() && super.updateFluidInteraction()")

        val mixinUnit = mapOf("fixture/MixinFluid.java" to """
            package fixture;
            import org.spongepowered.asm.mixin.Mixin;
            import net.minecraft.world.entity.Entity;
            @Mixin(Entity.class)
            abstract class MixinFluid extends Entity {
                void probe() { this.updateInWaterStateAndDoFluidPushing(); }
            }
        """)
        val mixinProj = project("fluid-mixin-call", oldPhysicalApi() + mixinApi(), mixinUnit)
        val err = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityPhysicalContracts(mixinProj.root, mixinProj.units, mixinProj.solver, Neo2612GeneratedMixins())
        }
        assertContains(err.message.orEmpty(), "Mixin updateInWaterStateAndDoFluidPushing call")
    }

    private fun physicalSource() = mapOf("fixture/Contracts.java" to """
        package fixture;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.projectile.AbstractArrow;
        class FluidEntity extends Entity {
            @Override protected boolean updateInWaterStateAndDoFluidPushing() {
                Trace.add("fluid"); this.hasImpulse = true; return true;
            }
        }
        class ExperienceEntity extends LivingEntity {
            @Override protected int getBaseExperienceReward() { return super.getBaseExperienceReward() + 2; }
        }
        class CollisionEntity extends Entity {
            @Override public boolean canBeCollidedWith() { return false; }
        }
        class Ghost extends Entity {
            Ghost() { this.noPhysics = true; }
            @Override protected void checkInsideBlocks() {}
        }
        class FrostArrow extends AbstractArrow {
            boolean flying() { return !this.inGround; }
            void boost() { this.setBaseDamage(this.getBaseDamage() + 1.0); }
        }
        class Other {
            boolean hasImpulse;
            void set() { hasImpulse = true; }
        }
    """)

    private fun trace() = """
        package fixture;
        public final class Trace {
            private static final StringBuilder VALUE = new StringBuilder();
            public static void add(String value) { if (VALUE.length() > 0) VALUE.append(','); VALUE.append(value); }
            public static String value() { return VALUE.toString(); }
        }
    """

    private fun oldDamageApi(): Map<String, String> = commonDamageApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Entity {
                protected final Level level; public int marks;
                public Entity(EntityType<?> type, Level level) { this.level = level; }
                public Entity(Level level) { this(new EntityType<>(), level); }
                public boolean hurt(DamageSource source, float amount) {
                    if (this.isInvulnerableTo(source)) return false;
                    this.markHurt(); return false;
                }
                public boolean isInvulnerableTo(DamageSource source) { return false; }
                protected void markHurt() { marks++; }
            }
        """,
        "net/minecraft/world/entity/item/PrimedTnt.java" to """
            package net.minecraft.world.entity.item;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class PrimedTnt extends Entity { public PrimedTnt(Level level) { super(level); } }
        """
    )

    private fun targetDamageApi(): Map<String, String> = commonDamageApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.level.Level;
            public class Entity {
                protected final Level level; public int marks;
                public Entity(EntityType<?> type, Level level) { this.level = level; }
                public Entity(Level level) { this(new EntityType<>(), level); }
                public final void hurt(DamageSource source, float amount) {
                    if (level instanceof ServerLevel server) hurtServer(server, source, amount); else hurtClient(source);
                }
                public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
                public boolean hurtClient(DamageSource source) { return false; }
                protected final boolean isInvulnerableToBase(DamageSource source) { return false; }
                protected void markHurt() { marks++; }
            }
        """,
        "net/minecraft/world/entity/item/PrimedTnt.java" to """
            package net.minecraft.world.entity.item;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            public class PrimedTnt extends Entity {
                public PrimedTnt(Level level) { super(level); }
                @Override public final boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
            }
        """
    )

    private fun commonDamageApi(): Map<String, String> = mapOf(
        "net/minecraft/world/level/Level.java" to """
            package net.minecraft.world.level;
            public class Level { public final boolean isClientSide; public Level(boolean client) { isClientSide = client; } }
        """,
        "net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel extends net.minecraft.world.level.Level { public ServerLevel() { super(false); } }
        """,
        "net/minecraft/world/damagesource/DamageSource.java" to """
            package net.minecraft.world.damagesource;
            public class DamageSource {}
        """,
        "net/minecraft/world/entity/EntityType.java" to """
            package net.minecraft.world.entity;
            public class EntityType<T> {}
        """
    )

    private fun oldDamageHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.level.Level;
        public final class Harness {
            public static String run() {
                Bomb server = new Bomb(new ServerLevel()); server.hurt(new DamageSource(), 1.0F);
                Bomb client = new Bomb(new Level(true)); client.hurt(new DamageSource(), 1.0F);
                return server.marks + "," + client.marks;
            }
        }
    """

    private fun targetDamageHarness() = oldDamageHarness()

    private fun oldPhysicalApi(): Map<String, String> = mapOf(
        "net/neoforged/neoforge/attachment/AttachmentHolder.java" to """
            package net.neoforged.neoforge.attachment;
            public abstract class AttachmentHolder {}
        """,
        "net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel {}
        """,
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            public class Entity extends net.neoforged.neoforge.attachment.AttachmentHolder {
                protected boolean noPhysics; public boolean hasImpulse;
                protected boolean updateInWaterStateAndDoFluidPushing() { return false; }
                public final boolean tickFluid() { return updateInWaterStateAndDoFluidPushing(); }
                protected void checkInsideBlocks() { fixture.Trace.add("blocks"); }
                public final void tickBlocks() { checkInsideBlocks(); }
                public boolean canBeCollidedWith() { return true; }
                public final boolean collide() { return canBeCollidedWith(); }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity {
                protected int getBaseExperienceReward() { return 3; }
                public final int reward() { return getBaseExperienceReward(); }
            }
        """,
        "net/minecraft/world/entity/projectile/AbstractArrow.java" to """
            package net.minecraft.world.entity.projectile;
            public class AbstractArrow extends net.minecraft.world.entity.Entity {
                protected boolean inGround; private double baseDamage = 2.0;
                protected double getBaseDamage() { return baseDamage; }
                public void setBaseDamage(double value) { baseDamage = value; }
                public double modelDamage() { return baseDamage; }
                public void setInGround(boolean value) { inGround = value; }
            }
        """
    )

    private fun targetPhysicalApi(): Map<String, String> = mapOf(
        "net/neoforged/neoforge/attachment/AttachmentHolder.java" to """
            package net.neoforged.neoforge.attachment;
            public abstract class AttachmentHolder {}
        """,
        "net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel {}
        """,
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            public class Entity extends net.neoforged.neoforge.attachment.AttachmentHolder {
                protected boolean noPhysics; public boolean needsSync;
                protected boolean updateFluidInteraction() { return false; }
                public final boolean tickFluid() { return updateFluidInteraction(); }
                protected boolean isAffectedByBlocks() { return !noPhysics; }
                public final void tickBlocks() { if (isAffectedByBlocks()) fixture.Trace.add("blocks"); }
                public boolean canBeCollidedWith(Entity other) { return true; }
                public final boolean collide(Entity other) { return canBeCollidedWith(other); }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.server.level.ServerLevel;
            public class LivingEntity extends Entity {
                protected int getBaseExperienceReward(ServerLevel level) { return 3; }
                public final int reward(ServerLevel level) { return getBaseExperienceReward(level); }
            }
        """,
        "net/minecraft/world/entity/projectile/arrow/AbstractArrow.java" to """
            package net.minecraft.world.entity.projectile.arrow;
            public class AbstractArrow extends net.minecraft.world.entity.Entity
                implements com.modporter.generated.contracts.v2612.mixin.LegacyAbstractArrowBaseDamageAccessor {
                private boolean inGround; private double baseDamage = 2.0;
                protected boolean isInGround() { return inGround; }
                public void setInGround(boolean value) { inGround = value; }
                public void setBaseDamage(double value) { baseDamage = value; }
                public double modelDamage() { return baseDamage; }
                @Override public double modporter${'$'}contracts${'$'}baseDamage() { return baseDamage; }
            }
        """,
        "net/minecraft/world/entity/projectile/AbstractArrow.java" to """
            package net.minecraft.world.entity.projectile;
            public class AbstractArrow extends net.minecraft.world.entity.projectile.arrow.AbstractArrow {}
        """
    )

    private fun oldPhysicalHarness() = """
        package fixture;
        public final class Harness {
            public static String run() {
                FluidEntity fluid = new FluidEntity(); boolean fluidResult = fluid.tickFluid();
                ExperienceEntity experience = new ExperienceEntity(); int reward = experience.reward();
                CollisionEntity collision = new CollisionEntity(); boolean collided = collision.collide();
                Ghost ghost = new Ghost(); ghost.tickBlocks();
                FrostArrow arrow = new FrostArrow(); arrow.setInGround(false); boolean flying = arrow.flying(); arrow.boost();
                Other other = new Other(); other.set();
                return Trace.value() + "|" + fluid.hasImpulse + "|" + reward + "|" + collided + "|" + flying + "|" + arrow.modelDamage() + "|" + other.hasImpulse;
            }
        }
    """

    private fun targetPhysicalHarness() = """
        package fixture;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.entity.Entity;
        public final class Harness {
            public static String run() {
                FluidEntity fluid = new FluidEntity(); boolean fluidResult = fluid.tickFluid();
                ExperienceEntity experience = new ExperienceEntity(); int reward = experience.reward(new ServerLevel());
                CollisionEntity collision = new CollisionEntity(); boolean collided = collision.collide(new Entity());
                Ghost ghost = new Ghost(); ghost.tickBlocks();
                FrostArrow arrow = new FrostArrow(); arrow.setInGround(false); boolean flying = arrow.flying(); arrow.boost();
                Other other = new Other(); other.set();
                return Trace.value() + "|" + fluid.needsSync + "|" + reward + "|" + collided + "|" + flying + "|" + arrow.modelDamage() + "|" + other.hasImpulse;
            }
        }
    """

    private fun mixinApi(): Map<String, String> = mapOf(
        "org/spongepowered/asm/mixin/Mixin.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Mixin { Class<?>[] value() default {}; }
        """,
        "org/spongepowered/asm/mixin/Unique.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Unique {}
        """,
        "org/spongepowered/asm/mixin/gen/Accessor.java" to """
            package org.spongepowered.asm.mixin.gen;
            public @interface Accessor { String value(); }
        """,
        "org/spongepowered/asm/mixin/injection/At.java" to """
            package org.spongepowered.asm.mixin.injection;
            public @interface At { String value(); }
        """,
        "org/spongepowered/asm/mixin/injection/Inject.java" to """
            package org.spongepowered.asm.mixin.injection;
            public @interface Inject { String method(); At at(); boolean cancellable() default false; }
        """,
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to """
            package org.spongepowered.asm.mixin.injection.callback;
            public class CallbackInfoReturnable<T> { public void setReturnValue(T value) {} }
        """
    )
}
