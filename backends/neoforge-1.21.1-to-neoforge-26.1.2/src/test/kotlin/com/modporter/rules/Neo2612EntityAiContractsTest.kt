package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityAiContracts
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

class Neo2612EntityAiContractsTest {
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
        val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        return Project(root, units, solver, parser)
    }

    private fun print(project: Project): Map<String, String> = project.units.associate { unit ->
        val relative = project.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path)
            .toString().replace('\\', '/')
        val (printed, _) = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), project.parser)
        Neo2612PrintedSource.verify(unit, printed, project.parser)
        relative to printed
    }

    private fun generated(project: Project, contracts: Neo2612EntityAiContracts, mixins: Neo2612GeneratedMixins): Map<String, String> =
        (contracts.generated() + mixins.javaSources(project.root)).mapKeys { (path, _) ->
            project.root.relativize(path).toString().replace('\\', '/')
        }

    private fun compileAndRun(name: String, sources: Map<String, String>, mainClass: String, method: String = "run"): String {
        val root = temp.resolve("compile-$name")
        sources.forEach { (path, source) -> put(root, path, source) }
        val classes = root.resolve("classes").createDirectories()
        val files = Files.walk(root).use { stream ->
            stream.filter { it.toString().endsWith(".java") }.map { it.toString() }.toList()
        }
        val output = ByteArrayOutputStream()
        val result = requireNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, output, output, "-proc:none", "-d", classes.toString(), *files.toTypedArray()
        )
        assertEquals(0, result, output.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL())).use { loader ->
            loader.loadClass(mainClass).getMethod(method).invoke(null).toString()
        }
    }

    @Test fun `nearby filtering keeps the native server query and refuses extra predicate constraints`() {
        val api = mapOf(
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to """
                package net.minecraft.world.entity.ai.targeting;
                public class TargetingConditions {
                    public static TargetingConditions forNonCombat() {return new TargetingConditions();}
                    public TargetingConditions ignoreLineOfSight() {return this;}
                    public TargetingConditions ignoreInvisibilityTesting() {return this;}
                    public TargetingConditions range(double d) {return this;}
                }
            """,
            "net/minecraft/world/level/EntityGetter.java" to """
                package net.minecraft.world.level;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                public interface EntityGetter {
                    <T extends LivingEntity> java.util.List<T> getNearbyEntities(Class<T> type, TargetingConditions conditions, LivingEntity origin, net.minecraft.world.phys.AABB bounds);
                }
            """
        )
        val source = """
            package sample;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.level.EntityGetter;
            class Nearby {
                void search(EntityGetter world, LivingEntity entity) {
                    TargetingConditions any = TargetingConditions.forNonCombat().ignoreLineOfSight().ignoreInvisibilityTesting();
                    world.getNearbyEntities(LivingEntity.class, any, entity, null);
                    TargetingConditions limited = TargetingConditions.forNonCombat().range(3.0).ignoreLineOfSight();
                    world.getNearbyEntities(LivingEntity.class, limited, entity, null);
                }
            }
        """
        val input = project("nearby", api, mapOf("sample/Nearby.java" to source))
        val mixins = Neo2612GeneratedMixins()
        val contract = Neo2612EntityAiContracts(input.root, input.units, input.solver, mixins)
        input.units.forEach { unit -> contract.plan(unit).forEach { it() } }
        val output = print(input).getValue("sample/Nearby.java")
        assertContains(output, "LegacyNearbyEntities.find(world, LivingEntity.class, any, entity, null)")
        assertContains(output, "world.getNearbyEntities(LivingEntity.class, limited, entity, null)")
        val helper = generated(input, contract, mixins).values.single()
        assertContains(helper, "server.getNearbyEntities(type, conditions, origin, bounds)")
        assertContains(helper, "candidate != origin && candidate.canBeSeenByAnyone()")
    }

    @Test fun `mob type predicates preserve virtual dispatch and compose with native living eligibility`() {
        val base = "net/minecraft/world/entity"
        val api = mapOf(
            "$base/EntityType.java" to """
                package net.minecraft.world.entity;
                public final class EntityType<T> {
                    public static final EntityType<?> PLAYER = new EntityType<>(), CREEPER = new EntityType<>(),
                        GHAST = new EntityType<>(), IRON_GOLEM = new EntityType<>();
                }
            """,
            "$base/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity {
                    public EntityType<?> getType() { return EntityType.IRON_GOLEM; }
                    public boolean canAttackType(EntityType<?> other) { return true; }
                    public boolean canBeSeenAsEnemy() { return true; }
                    public boolean canAttack(LivingEntity target) { return target.canBeSeenAsEnemy(); }
                    public LivingEntity level() { return this; }
                    public net.minecraft.world.Difficulty getDifficulty() { return net.minecraft.world.Difficulty.NORMAL; }
                }
            """,
            "net/minecraft/world/Difficulty.java" to "package net.minecraft.world; public enum Difficulty { PEACEFUL, NORMAL }",
            "$base/Mob.java" to """
                package net.minecraft.world.entity;
                public class Mob extends LivingEntity {
                    @Override public boolean canAttackType(EntityType<?> type) { return type != EntityType.GHAST; }
                    protected boolean isSunBurnTick() {return false;}
                }
            """,
            "$base/player/Player.java" to """
                package net.minecraft.world.entity.player;
                public class Player extends net.minecraft.world.entity.LivingEntity {
                    @Override public net.minecraft.world.entity.EntityType<?> getType() { return net.minecraft.world.entity.EntityType.PLAYER; }
                }
            """,
            "$base/animal/IronGolem.java" to """
                package net.minecraft.world.entity.animal;
                import net.minecraft.world.entity.*;
                public class IronGolem extends Mob {
                    public boolean isPlayerCreated() { return true; }
                    public boolean canAttackType(EntityType<?> target) { return target != EntityType.PLAYER && target != EntityType.CREEPER && super.canAttackType(target); }
                }
            """
        )
        val scenario = """
            package example;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.animal.IronGolem;
            public class Pet extends IronGolem {
                @Override public boolean canAttackType(EntityType<?> type) {
                    if (type == EntityType.PLAYER) return true;
                    if (type == EntityType.IRON_GOLEM) return false;
                    return super.canAttackType(type);
                }
                static boolean check(Mob actor, EntityType<?> type) { return actor.canAttackType(type); }
            }
        """.trimIndent()
        val input = project("type-predicate", api, mapOf("example/Pet.java" to scenario))
        val mixins = Neo2612GeneratedMixins()
        val contract = Neo2612EntityAiContracts(input.root, input.units, input.solver, mixins)
        input.units.forEach { unit -> contract.plan(unit).forEach { it() } }
        val result = print(input).getValue("example/Pet.java")
        assertContains(result, "LegacyMobTypeFilter.test(actor, type)")
        assertContains(result, "LegacyMobTypeFilter.inherited(this, type)")
        val target = api.filterKeys { it != "$base/animal/IronGolem.java" }.toMutableMap()
        target["$base/LivingEntity.java"] = api.getValue("$base/LivingEntity.java")
            .replace("public boolean canAttackType(EntityType<?> other) { return true; }", "")
        target["$base/Mob.java"] = "package net.minecraft.world.entity; public class Mob extends LivingEntity {}"
        target["$base/animal/golem/IronGolem.java"] = "package net.minecraft.world.entity.animal.golem; public class IronGolem extends net.minecraft.world.entity.Mob { public boolean isPlayerCreated(){return true;} }"
        target["$base/monster/breeze/Breeze.java"] = "package net.minecraft.world.entity.monster.breeze; public class Breeze extends net.minecraft.world.entity.Mob {}"
        target["$base/monster/Phantom.java"] = "package net.minecraft.world.entity.monster; public class Phantom extends net.minecraft.world.entity.Mob {}"
        target["example/Pet.java"] = result.replace("entity.animal.IronGolem", "entity.animal.golem.IronGolem")
        target["example/Probe.java"] = """
            package example;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.player.Player;
            public class Probe {
                public static String run() {
                    Pet pet = new Pet();
                    Pet peaceful = new Pet() { @Override public net.minecraft.world.Difficulty getDifficulty() {return net.minecraft.world.Difficulty.PEACEFUL;} };
                    if (!pet.canAttack(new Player()) || peaceful.canAttack(new Player())) throw new AssertionError();
                    if (pet.canAttack(new Player() { @Override public boolean canBeSeenAsEnemy(){return false;} })) throw new AssertionError();
                    if (Pet.check(pet, EntityType.GHAST) || Pet.check(pet, EntityType.CREEPER) ||
                            Pet.check(pet, EntityType.IRON_GOLEM) || !Pet.check(pet, EntityType.PLAYER)) throw new AssertionError();
                    if (Pet.check(new Mob(), EntityType.GHAST) || !Pet.check(new net.minecraft.world.entity.monster.Phantom(), EntityType.GHAST)) throw new AssertionError();
                    if (Pet.check(new net.minecraft.world.entity.monster.breeze.Breeze(), EntityType.CREEPER)) throw new AssertionError();
                    return "ok";
                }
            }
        """
        assertEquals("ok", compileAndRun("compiled-type-predicate", target + generated(input, contract, mixins), "example.Probe"))
        val mixed = project("conflicting-predicates", api, mapOf("example/Pet.java" to scenario.replace(
            "static boolean check", "public boolean canAttack(LivingEntity other) { return false; } static boolean check")))
        assertFailsWith<IllegalArgumentException> { Neo2612EntityAiContracts(mixed.root, mixed.units, mixed.solver, Neo2612GeneratedMixins()) }
        val sunlight = project("sun", api, mapOf("example/Sun.java" to """
            package example;
            class Sun extends net.minecraft.world.entity.Mob { boolean checks() {return this.isSunBurnTick();} }
            class Other { boolean isSunBurnTick() {return true;} boolean checks(){return this.isSunBurnTick();} }
        """))
        val sunMixins = Neo2612GeneratedMixins()
        val sunContract = Neo2612EntityAiContracts(sunlight.root, sunlight.units, sunlight.solver, sunMixins)
        sunlight.units.forEach { unit -> sunContract.plan(unit).forEach { it() } }
        val printed = print(sunlight).getValue("example/Sun.java")
        assertContains(printed, "modporter\$sunBurnTick()")
        assertContains(printed, "return this.isSunBurnTick()")
        assertTrue(sunMixins.registered(sunlight.root).any { it.target == "net.minecraft.world.entity.Mob" })
    }

    @Test fun `only animal factories inherit native temptation range and retain explicit overrides`() {
        val api = oldApi() + mapOf(
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier.java" to """
                package net.minecraft.world.entity.ai.attributes;
                public class AttributeSupplier {
                    public static class Builder {
                        public Builder add(String name, double value) { return this; }
                    }
                }
            """,
            "net/minecraft/world/entity/Mob.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Mob extends LivingEntity {
                    public static AttributeSupplier.Builder createMobAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/animal/Animal.java" to """
                package net.minecraft.world.entity.animal;
                public class Animal extends net.minecraft.world.entity.Mob {}
            """
        )
        val project = project("animal-defaults", api, mapOf("sample/Pet.java" to """
            package sample;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.animal.Animal;
            import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
            abstract class Companion extends Animal {}
            class Pet extends Companion {
                static AttributeSupplier.Builder attributes() {
                    return Mob.createMobAttributes().add("health", 8).add("speed", 0.23);
                }
            }
            class SubScopedPet extends Companion {
                static AttributeSupplier.Builder attributes() {
                    return Companion.createMobAttributes().add("health", 10);
                }
                static AttributeSupplier.Builder bareAttributes() {
                    return createMobAttributes().add("health", 4);
                }
            }
            class OtherMob extends Mob {
                static AttributeSupplier.Builder attributes() { return Mob.createMobAttributes(); }
                static AttributeSupplier.Builder subAttributes() { return OtherMob.createMobAttributes(); }
            }
        """))
        val planner = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.flatMap(planner::plan).forEach { it() }
        val printed = print(project).getValue("sample/Pet.java")
        assertContains(printed, """return net.minecraft.world.entity.animal.Animal.createAnimalAttributes().add("health", 8).add("speed", 0.23);""")
        assertContains(printed, """return net.minecraft.world.entity.animal.Animal.createAnimalAttributes().add("health", 10);""")
        assertContains(printed, """return net.minecraft.world.entity.animal.Animal.createAnimalAttributes().add("health", 4);""")
        assertContains(printed, "return Mob.createMobAttributes();")
        assertContains(printed, "return OtherMob.createMobAttributes();")
        assertTrue(planner.notes().any { it.section == "Animal attributes" })
        assertTrue(Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
            .plan(project.units.single()).isEmpty())
    }

    @Test fun `all families retain source nodes and printed source reparses`() {
        val project = project("bound", oldApi(), scenario())
        val unit = project.units.single()
        val creations = unit.findAll(ObjectCreationExpr::class.java)
            .filter { it.type.nameAsString == "NearestAttackableTargetGoal" }
        val predicateNodes = creations.associateWith { it.arguments.last() }
        val selector = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "selector" }
        val selectorPredicate = selector.arguments.single()
        val doorCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "setCanPassDoors" }
        val doorNodes = doorCalls.associateWith { it.scope.orElseThrow() to it.arguments.single() }
        val authorityCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "isControlledByLocalInstance" }
        assertEquals(9, authorityCalls.size)

        val mixins = Neo2612GeneratedMixins()
        val contracts = Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        project.units.flatMap(contracts::plan).forEach { it() }
        project.units.flatMap(contracts::lateActions).forEach { it() }

        predicateNodes.forEach { (creation, original) ->
            val wrapper = creation.arguments.last().asMethodCallExpr()
            assertEquals("selector", wrapper.nameAsString)
            assertSame(original, wrapper.arguments.single())
        }
        val selectorWrapper = selector.arguments.single().asMethodCallExpr()
        assertSame(selectorPredicate, selectorWrapper.arguments.single())
        doorNodes.forEach { (call, nodes) ->
            assertContains(call.scope.orElseThrow().toString(), "LegacyFlyingNavigation")
            assertSame(nodes.first, call.arguments[0])
            assertSame(nodes.second, call.arguments[1])
        }
        authorityCalls.forEach { call ->
            assertContains(call.scope.orElseThrow().toString(), "LegacyEntityAuthority")
        }
        assertTrue(contracts.lateActions(unit).isEmpty())

        val printed = print(project).values.single()
        assertContains(printed, "LegacyTargetSelectors.selector")
        assertContains(printed, "LegacyFlyingNavigation.setCanPassDoors")
        assertContains(printed, "LegacyEntityAuthority.isControlledByLocalInstance(this)")
        val generated = generated(project, contracts, mixins)
        assertEquals(6, generated.size)
        generated.values.forEach { source ->
            val parsed = project.parser.parse(source)
            assertTrue(parsed.isSuccessful, parsed.problems.joinToString("\n") + "\n" + source)
        }
        val authority = generated.values.single { it.contains("class LegacyEntityAuthority {") }
        val authorityUnit = project.parser.parse(authority).result.orElseThrow()
        val authorityMethod = authorityUnit.getClassByName("LegacyEntityAuthority").orElseThrow()
            .getMethodsByName("isControlledByLocalInstance").single()
        val authorityStatements = authorityMethod.body.orElseThrow().statements
        assertEquals(3, authorityStatements.size)

        val controllerBranch = authorityStatements[0].asIfStmt()
        assertEquals(
            "entity.getControllingPassenger() instanceof Player player",
            controllerBranch.condition.toString()
        )
        assertFalse(controllerBranch.elseStmt.isPresent)
        val controllerReturn = controllerBranch.thenStmt.asBlockStmt().statements.single()
            .asReturnStmt().expression.orElseThrow().asMethodCallExpr()
        assertEquals("isLocalPlayer", controllerReturn.nameAsString)
        assertEquals("player", controllerReturn.scope.orElseThrow().toString())
        assertTrue(controllerReturn.arguments.isEmpty())

        val frameDeclaration = authorityStatements[1].asExpressionStmt().expression
            .asVariableDeclarationExpr().variables.single()
        assertEquals("Frame", frameDeclaration.type.toString())
        assertEquals("frame", frameDeclaration.nameAsString)
        val enterCall = frameDeclaration.initializer.orElseThrow().asMethodCallExpr()
        assertEquals("enter", enterCall.nameAsString)
        assertFalse(enterCall.scope.isPresent)
        assertEquals("entity", enterCall.arguments.single().toString())

        val scopedTry = authorityStatements[2].asTryStmt()
        assertTrue(scopedTry.resources.isEmpty())
        assertTrue(scopedTry.catchClauses.isEmpty())
        val scopedCall = scopedTry.tryBlock.statements.single().asReturnStmt()
            .expression.orElseThrow().asMethodCallExpr()
        assertEquals("isEffectiveAi", scopedCall.nameAsString)
        assertEquals("entity", scopedCall.scope.orElseThrow().toString())
        assertTrue(scopedCall.arguments.isEmpty())
        val exitCall = scopedTry.finallyBlock.orElseThrow().statements.single()
            .asExpressionStmt().expression.asMethodCallExpr()
        assertEquals("exit", exitCall.nameAsString)
        assertFalse(exitCall.scope.isPresent)
        assertEquals("frame", exitCall.arguments.single().toString())

        assertContains(authority, "ThreadLocal<Frame>")
        assertContains(authority, "frame.receiver == entity")
        assertContains(authority, "new Frame(receiver, ACTIVE.get())")
        assertContains(authority, "ACTIVE.remove()")
        assertContains(authority, "ACTIVE.set(frame.previous)")
        assertContains(authority, "net.minecraft.client.player.LocalPlayer")
        assertContains(generated.values.single { it.contains("class LegacyEntityAuthorityEntityMixin") },
            "@Inject(method = \"isEffectiveAi()Z\", at = @At(\"HEAD\")")
        assertContains(generated.values.single { it.contains("class LegacyEntityAuthorityPlayerMixin") },
            "LegacyEntityAuthority.legacyPlayerDefault(self)")
        assertEquals(
            mapOf(
                "net.minecraft.world.entity.ai.navigation.PathNavigation" to
                    "841fe99a015939ccc5dc5059e91314a299d249404be510c44cf81ade4e5accfa",
                "net.minecraft.world.entity.Entity" to
                    "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
                "net.minecraft.world.entity.player.Player" to
                    "b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef"
            ),
            mixins.registered(project.root).associate { it.target to it.targetSourceSha256 }
        )
        assertEquals(3, contracts.notes().size)
    }

    @Test fun `ToolProvider differential models explicit authority gates pending native weaving`() {
        val old = project("differential", oldApi(), scenario())
        val mixins = Neo2612GeneratedMixins()
        val contracts = Neo2612EntityAiContracts(old.root, old.units, old.solver, mixins)
        old.units.flatMap(contracts::plan).forEach { it() }
        old.units.flatMap(contracts::lateActions).forEach { it() }
        val migrated = print(old)
        val generated = generated(old, contracts, mixins)

        val oldResult = compileAndRun("entity-ai-old", oldApi() + scenario(), "fixture.Scenario")
        val targetResult = compileAndRun(
            "entity-ai-target",
            targetApi() + mixinApi() + migrated + generated,
            "fixture.Scenario"
        )
        assertEquals(oldResult, targetResult)
        val (values, trace) = targetResult.split("|", limit = 2)
        assertEquals(
            "true,true,true,true,false,true,true,false,false,true,false,false,false,true,false,true",
            values
        )
        listOf(
            "make-state", "test-state", "make-four", "test-four", "make-bound", "test-bound", "make-direct",
            "navigation,door-false,null-navigation,door-false,npe", "controller", "project-ai", "project-super",
            "nested-inner-false", "nested-outer-false", "flaky", "caught"
        ).forEach { assertContains(trace, it) }

        // ToolProvider compiles explicit fixture branches corresponding to the generated HEAD injections; it does not weave
        // mixins. Native weaving and target-byte verification remain a separate runtime gate.
        val targetProbe = compileAndRun(
            "entity-ai-target-probe",
            targetApi() + mixinApi() + migrated + generated,
            "fixture.Scenario",
            "targetProbe"
        )
        assertEquals("true,true,false,true,true", targetProbe)
    }

    @Test fun `unsupported overrides refuse before source or mixin mutation`() {
        val source = mapOf("fixture/BadNavigation.java" to """
            package fixture;
            import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
            class BadNavigation extends FlyingPathNavigation {
                @Override public void setCanPassDoors(boolean value) {}
            }
        """)
        val project = project("override-refusal", oldApi(), source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "overrides need a separate target hook")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    @Test fun `super authority dispatch refuses before mutation`() {
        val source = mapOf("fixture/SpecialEntity.java" to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class SpecialEntity extends Entity {
                boolean check() { return super.isControlledByLocalInstance(); }
            }
        """)
        val project = project("super-refusal", oldApi(), source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "special dispatch")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    @Test fun `constant local control on an entity with no controlling passenger keeps the authority split`() {
        val path = "fixture/Carriage.java"
        val source = mapOf(path to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class Carriage extends Entity {
                @Override public boolean isControlledByLocalInstance() { return true; }
            }
        """)
        val api = oldApi().toMutableMap()
        val entity = "net/minecraft/world/entity/Entity.java"
        api[entity] = api.getValue(entity).replace("public class Entity {", "public class Entity extends fixtureapi.AttachmentHolder {")
        assertContains(api.getValue(entity), "extends fixtureapi.AttachmentHolder")
        api["fixtureapi/AttachmentHolder.java"] = "package fixtureapi; public class AttachmentHolder {}"
        val project = project("constant-control", api, source)
        val family = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.forEach { unit -> family.plan(unit).forEach { it() } }
        val output = print(project).getValue(path)
        val unit = project.parser.parse(output).result.orElseThrow()
        val carriage = unit.getClassByName("Carriage").orElseThrow()
        assertTrue(carriage.getMethodsByName("isControlledByLocalInstance").single().annotations.isEmpty())
        assertContains(output, "protected boolean isLocalClientAuthoritative()")
        assertContains(output, "return this.isControlledByLocalInstance();")
        assertContains(output, "return !this.level().isClientSide();")
        assertTrue(carriage.getMethodsByName("isClientAuthoritative").isEmpty())
        assertTrue(family.generated().isEmpty())
    }

    @Test fun `constant false local control on a rideable plain entity disables both side authority hooks and bridges base calls`() {
        val path = "fixture/Board.java"
        val source = mapOf(path to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            class Board extends Entity {
                private final LivingEntity rider;
                Board(boolean client, LivingEntity rider) { super(client); this.rider = rider; }
                @Override public LivingEntity getControllingPassenger() { return rider; }
                @Override public boolean isControlledByLocalInstance() { return false; }
                boolean checkSelf() { return this.isControlledByLocalInstance(); }
                boolean checkViaBase(Entity other) { return other.isControlledByLocalInstance(); }
            }
        """)
        val api = oldApi().toMutableMap()
        val entity = "net/minecraft/world/entity/Entity.java"
        api[entity] = api.getValue(entity).replace("public class Entity {", "public class Entity extends fixtureapi.AttachmentHolder {")
        api["fixtureapi/AttachmentHolder.java"] = "package fixtureapi; public class AttachmentHolder {}"
        val project = project("never-local-control", api, source)
        val family = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.forEach { unit -> family.plan(unit).forEach { it() } }
        val output = print(project).getValue(path)
        val unit = project.parser.parse(output).result.orElseThrow()
        val board = unit.getClassByName("Board").orElseThrow()
        assertTrue(board.getMethodsByName("isControlledByLocalInstance").single().annotations.isEmpty())
        assertContains(output, "implements com.modporter.generated.contracts.v2612.entityai.LegacyEntityAuthority.Override")
        assertContains(output, "protected boolean isLocalClientAuthoritative()")
        assertContains(output, "public boolean isClientAuthoritative()")
        assertContains(output, "this.level().isClientSide() ? false : !this.isControlledByLocalInstance()")
        assertContains(output, "public boolean isEffectiveAi()")
        assertContains(output, "return !this.level().isClientSide();")
        assertContains(output, "LegacyEntityAuthority.isControlledByLocalInstance(other)")
        val generated = family.generated().values.joinToString("\n")
        assertContains(generated, "entity instanceof Override custom")
    }

    @Test fun `constant false local control on LivingEntity still refuses before mutation`() {
        val source = mapOf("fixture/PuppetLiving.java" to """
            package fixture;
            import net.minecraft.world.entity.LivingEntity;
            class PuppetLiving extends LivingEntity {
                @Override public boolean isControlledByLocalInstance() { return false; }
            }
        """)
        val project = project("never-local-living-refusal", oldApi(), source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "needs a separate target authority bridge")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    @Test fun `super-guarded local control override splits client and server authority and bridges base calls`() {
        val path = "fixture/GuardedBoat.java"
        val source = mapOf(path to """
            package fixture;
            import net.minecraft.world.entity.Entity;
            class GuardedBoat extends Entity {
                private final boolean suppressed;
                GuardedBoat(boolean client, boolean suppressed) { super(client); this.suppressed = suppressed; }
                @Override public boolean isControlledByLocalInstance() { return super.isControlledByLocalInstance() && !suppressed; }
                boolean checkViaBase(Entity other) { return other.isControlledByLocalInstance(); }
            }
        """)
        val api = oldApi().toMutableMap()
        val entity = "net/minecraft/world/entity/Entity.java"
        api[entity] = api.getValue(entity).replace("public class Entity {", "public class Entity extends fixtureapi.AttachmentHolder {")
        api["fixtureapi/AttachmentHolder.java"] = "package fixtureapi; public class AttachmentHolder {}"
        val project = project("guarded-control", api, source)
        val family = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.forEach { unit -> family.plan(unit).forEach { it() } }
        val output = print(project).getValue(path)
        assertContains(output, "implements com.modporter.generated.contracts.v2612.entityai.LegacyEntityAuthority.Override")
        assertContains(output, "protected boolean isLocalClientAuthoritative()")
        assertContains(output, "return super.isLocalClientAuthoritative() && (!suppressed);")
        assertContains(output, "public boolean isClientAuthoritative()")
        assertContains(output, "return super.isClientAuthoritative() || !(!suppressed);")
        assertContains(output, "LegacyEntityAuthority.isControlledByLocalInstance(other)")
        val generated = family.generated().values.joinToString("\n")
        assertContains(generated, "entity instanceof Override custom")
    }

    @Test fun `conditional Mob control preserves virtual calls and the side split`() {
        val path = "fixture/ControlledMob.java"
        val source = mapOf(path to """
            package fixture;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.player.Player;

            public class ControlledMob extends Mob {
                private final boolean scripted;
                private final Player pilot;

                ControlledMob(boolean client, boolean noAi, boolean scripted, Player pilot) {
                    super(client, noAi);
                    this.scripted = scripted;
                    this.pilot = pilot;
                }

                @Override public LivingEntity getControllingPassenger() { return pilot; }

                @Override public boolean isControlledByLocalInstance() {
                    if (!level().isClientSide() && scripted) return true;
                    Entity passenger = getControllingPassenger();
                    if (passenger instanceof Player player) return player.isLocalPlayer();
                    return super.isControlledByLocalInstance();
                }

                private static String control(Entity entity) {
                    return entity.isControlledByLocalInstance() + ":" + entity.isEffectiveAi();
                }

                public static String run() {
                    return control(new ControlledMob(false, true, true, null)) + "," +
                            control(new ControlledMob(false, true, false, null)) + "," +
                            control(new ControlledMob(false, false, false, null)) + "," +
                            control(new ControlledMob(true, true, false, new Player(true, true))) + "," +
                            control(new ControlledMob(true, true, false, new Player(true, false)));
                }
            }
        """)
        val fixture = project("mob-control", oldApi(), source)
        val mixins = Neo2612GeneratedMixins()
        val family = Neo2612EntityAiContracts(fixture.root, fixture.units, fixture.solver, mixins)
        fixture.units.forEach { unit -> family.plan(unit).forEach { it() } }
        val migrated = print(fixture)
        val output = migrated.getValue(path)
        assertContains(output, "LegacyEntityAuthority.LegacyMobTravel")
        assertContains(output, "return this.modporter\$legacyMobControl();")
        val generated = generated(fixture, family, mixins)
        val travelMixin = generated.values.single { it.contains("class LegacyMobControlTravelMixin") }
        assertContains(travelMixin, "canSimulateMovement()Z\", ordinal = 1")
        assertContains(travelMixin, "isEffectiveAi()Z\", ordinal = 1")
        assertContains(travelMixin, "callback.cancel();")
        assertTrue(fixture.parser.parse(travelMixin).isSuccessful)

        val target = targetApi().toMutableMap()
        target.remove("net/minecraft/world/entity/ai/navigation/FlyingPathNavigation.java")
        val entity = "net/minecraft/world/entity/Entity.java"
        target[entity] = target.getValue(entity).replace(
            "public final boolean isLocalInstanceAuthoritative() { return localAuthoritative; }",
            """
            public final boolean isLocalInstanceAuthoritative() {
                return level().isClientSide() ? isLocalClientAuthoritative() : !isClientAuthoritative();
            }
            protected boolean isLocalClientAuthoritative() { return false; }
            public boolean isClientAuthoritative() { return false; }
            """.trimIndent()
        ).also { assertContains(it, "? isLocalClientAuthoritative() : !isClientAuthoritative()") }

        val helper = generated.filterKeys { it.endsWith("/LegacyEntityAuthority.java") }
        val expected = "true:false,false:false,true:true,true:false,false:false"
        assertEquals(expected, compileAndRun("mob-control-source", oldApi() + source, "fixture.ControlledMob"))
        assertEquals(expected, compileAndRun("mob-control-target", target + migrated + helper, "fixture.ControlledMob"))
        val sideSplit = mapOf("fixture/SideSplit.java" to """
            package fixture;
            import net.minecraft.world.entity.player.Player;
            public class SideSplit {
                public static String run() {
                    return new ControlledMob(false, true, true, null).isLocalInstanceAuthoritative() + "," +
                            new ControlledMob(false, true, false, null).isLocalInstanceAuthoritative() + "," +
                            new ControlledMob(true, true, false, new Player(true, true)).isLocalInstanceAuthoritative() + "," +
                            new ControlledMob(true, true, false, new Player(true, false)).isLocalInstanceAuthoritative();
                }
            }
        """)
        assertEquals("true,false,true,false",
            compileAndRun("mob-control-side-split", target + migrated + helper + sideSplit, "fixture.SideSplit"))
    }

    @Test fun `legacy method references refuse before mutation`() {
        val source = mapOf("fixture/NavigationReference.java" to """
            package fixture;
            import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
            interface BooleanSink { void accept(boolean value); }
            class NavigationReference {
                BooleanSink reference(FlyingPathNavigation navigation) { return navigation::setCanPassDoors; }
            }
        """)
        val project = project("method-reference-refusal", oldApi(), source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "method reference")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    @Test fun `unknown six argument selector descriptor refuses before mutation`() {
        val api = oldApi().toMutableMap()
        api["net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java"] = """
            package net.minecraft.world.entity.ai.goal.target;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            public class NearestAttackableTargetGoal<T extends LivingEntity> {
                public NearestAttackableTargetGoal(Mob mob, Class<T> type, int interval, boolean see, boolean reach,
                                                   Object unknown) {}
            }
        """
        val source = mapOf("fixture/UnknownSelector.java" to """
            package fixture;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
            class UnknownSelector {
                Object goal() { return new NearestAttackableTargetGoal<>(new Mob(), LivingEntity.class, 10, true, false, new Object()); }
            }
        """)
        val project = project("unknown-selector", api, source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "Unknown NearestAttackableTargetGoal legacy selector descriptor")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    @Test fun `generated helper collision refuses before registration`() {
        val source = scenario() + mapOf(
            "com/modporter/generated/contracts/v2612/entityai/LegacyTargetSelectors.java" to """
                package com.modporter.generated.contracts.v2612.entityai;
                public final class LegacyTargetSelectors {}
            """
        )
        val project = project("collision", oldApi(), source)
        val before = print(project)
        val mixins = Neo2612GeneratedMixins()
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612EntityAiContracts(project.root, project.units, project.solver, mixins)
        }
        assertContains(failure.message.orEmpty(), "collides with project type")
        assertEquals(before, print(project))
        assertTrue(mixins.registered(project.root).isEmpty())
    }

    private fun scenario() = mapOf("fixture/Scenario.java" to """
        package fixture;

        import java.util.function.Predicate;
        import net.minecraft.client.player.LocalPlayer;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
        import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
        import net.minecraft.world.entity.ai.targeting.TargetingConditions;
        import net.minecraft.world.entity.decoration.ArmorStand;
        import net.minecraft.world.entity.player.Player;

        public final class Scenario extends Entity {
            private static final StringBuilder TRACE = new StringBuilder();
            private final LivingEntity controller;
            private final boolean effective;

            private Scenario(LivingEntity controller, boolean effective) {
                super(false);
                this.controller = controller;
                this.effective = effective;
            }

            private static void trace(String value) {
                if (TRACE.length() > 0) TRACE.append(',');
                TRACE.append(value);
            }

            private static Predicate<LivingEntity> predicate(String name) {
                trace("make-" + name);
                int[] calls = {0};
                return target -> { trace("test-" + name); return ++calls[0] == 1; };
            }

            private static Holder holder(String name) { trace("make-" + name); return new Holder(name); }
            private static final class Holder {
                private final String name;
                private Holder(String name) { this.name = name; }
                private boolean test(LivingEntity target) { trace("test-" + name); return true; }
            }

            private static FlyingPathNavigation navigation() { trace("navigation"); return new FlyingPathNavigation(); }
            private static FlyingPathNavigation nullNavigation() { trace("null-navigation"); return null; }
            private static boolean doorFlag() { trace("door-false"); return false; }

            @Override public LivingEntity getControllingPassenger() { trace("controller"); return controller; }
            @Override public boolean isEffectiveAi() { trace("project-ai"); return effective; }
            private boolean controlled() { return this.isControlledByLocalInstance(); }

            private static final class ExposedMob extends Mob {
                private ExposedMob(boolean client, boolean noAi) { super(client, noAi); }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class ExposedArmorStand extends ArmorStand {
                private ExposedArmorStand(boolean client, boolean hasPhysics) { super(client, hasPhysics); }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class ExposedPlayer extends Player {
                private ExposedPlayer(boolean client, boolean local) { super(client, local); }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class ProjectLocalPlayer extends LocalPlayer {
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static class ProjectSuperEntity extends Entity {
                private ProjectSuperEntity(boolean client) { super(client); }
                @Override public boolean isEffectiveAi() { trace("project-super"); return super.isEffectiveAi(); }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class NestedEntity extends Entity {
                private final ProjectSuperEntity nested = new ProjectSuperEntity(true);
                private NestedEntity() { super(true); }
                @Override public boolean isEffectiveAi() {
                    boolean inner = nested.controlled();
                    trace("nested-inner-" + inner);
                    boolean outer = super.isEffectiveAi();
                    trace("nested-outer-" + outer);
                    return inner || outer;
                }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class FlakyEntity extends Entity {
                private boolean fail = true;
                private FlakyEntity(boolean client) { super(client); }
                @Override public boolean isEffectiveAi() {
                    trace("flaky");
                    if (fail) { fail = false; throw new IllegalStateException("expected"); }
                    return super.isEffectiveAi();
                }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            private static final class CrossEntity extends Entity {
                private final Entity other;
                private boolean otherDuringScope;
                private CrossEntity(Entity other) { super(true); this.other = other; }
                @Override public boolean isEffectiveAi() {
                    otherDuringScope = other.isEffectiveAi();
                    return otherDuringScope && super.isEffectiveAi();
                }
                private boolean controlled() { return this.isControlledByLocalInstance(); }
            }

            public static String run() {
                TRACE.setLength(0);
                NearestAttackableTargetGoal<LivingEntity> stateful = new NearestAttackableTargetGoal<>(
                    new Mob(), LivingEntity.class, 10, true, false, predicate("state"));
                boolean state = stateful.matches(new LivingEntity());
                NearestAttackableTargetGoal<LivingEntity> four = new NearestAttackableTargetGoal<>(
                    new Mob(), LivingEntity.class, true, predicate("four"));
                boolean fourArguments = four.matches(new LivingEntity());
                NearestAttackableTargetGoal<LivingEntity> bound = new NearestAttackableTargetGoal<>(
                    new Mob(), LivingEntity.class, 10, true, false, holder("bound")::test);
                boolean captured = bound.matches(new LivingEntity());
                NearestAttackableTargetGoal<LivingEntity> absent = new NearestAttackableTargetGoal<>(
                    new Mob(), LivingEntity.class, 10, true, false, null);
                boolean nullSelector = absent.matches(new LivingEntity());
                TargetingConditions.forCombat().selector(predicate("direct"));

                FlyingPathNavigation navigation = navigation();
                navigation.setCanPassDoors(doorFlag());
                boolean door = navigation.canPassDoors();
                try { nullNavigation().setCanPassDoors(doorFlag()); }
                catch (NullPointerException expected) { trace("npe"); }

                boolean controller = new Scenario(new Player(true, true), false).controlled();
                boolean projectVirtual = new Scenario(null, true).controlled();
                boolean mobNoAi = new ExposedMob(false, true).controlled();
                boolean armorNoPhysics = new ExposedArmorStand(false, false).controlled();
                boolean armorPhysics = new ExposedArmorStand(false, true).controlled();
                boolean projectSuper = new ProjectSuperEntity(true).controlled();
                boolean playerLocalMethodOnly = new ExposedPlayer(true, true).controlled();
                boolean playerNonLocal = new ExposedPlayer(true, false).controlled();
                boolean localPlayer = new ProjectLocalPlayer().controlled();
                boolean nested = new NestedEntity().controlled();
                boolean exception = false;
                try { new FlakyEntity(true).controlled(); }
                catch (IllegalStateException expected) { exception = true; trace("caught"); }
                return state + "," + fourArguments + "," + captured + "," + nullSelector + "," + door + "," +
                    controller + "," + projectVirtual + "," + mobNoAi + "," + armorNoPhysics + "," + armorPhysics + "," +
                    projectSuper + "," + playerLocalMethodOnly + "," + playerNonLocal + "," + localPlayer + "," + nested + "," +
                    exception + "|" + TRACE;
            }

            public static String targetProbe() {
                TRACE.setLength(0);
                FlakyEntity flaky = new FlakyEntity(true);
                try { flaky.controlled(); } catch (IllegalStateException expected) {}
                boolean exceptionCleanupAndUnscopedTarget = flaky.isEffectiveAi();
                Entity other = new Entity(true);
                CrossEntity cross = new CrossEntity(other);
                boolean scopedCross = cross.controlled();
                boolean unscopedOther = other.isEffectiveAi();
                boolean unscopedTargetPlayer = new ExposedPlayer(true, true).isEffectiveAi();
                return exceptionCleanupAndUnscopedTarget + "," + cross.otherDuringScope + "," + scopedCross + "," +
                    unscopedOther + "," + unscopedTargetPlayer;
            }
        }
    """)

    private fun oldApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            public class Entity {
                private final Level level;
                public Entity() { this(false); }
                public Entity(boolean client) { this.level = new Level(client); }
                public Level level() { return level; }
                public LivingEntity getControllingPassenger() { return null; }
                public boolean isControlledByLocalInstance() {
                    return this.getControllingPassenger() instanceof Player player ? player.isLocalPlayer() : this.isEffectiveAi();
                }
                public boolean isEffectiveAi() { return !this.level().isClientSide(); }
            }
        """,
        "net/minecraft/world/entity/Mob.java" to """
            package net.minecraft.world.entity;
            public class Mob extends LivingEntity {
                private final boolean noAi;
                public Mob() { this(false, false); }
                public Mob(boolean client, boolean noAi) { super(client); this.noAi = noAi; }
                public boolean isNoAi() { return noAi; }
                @Override public boolean isEffectiveAi() { return super.isEffectiveAi() && !this.isNoAi(); }
            }
        """,
        "net/minecraft/world/entity/decoration/ArmorStand.java" to """
            package net.minecraft.world.entity.decoration;
            import net.minecraft.world.entity.LivingEntity;
            public class ArmorStand extends LivingEntity {
                private final boolean hasPhysics;
                public ArmorStand(boolean client, boolean hasPhysics) { super(client); this.hasPhysics = hasPhysics; }
                public boolean hasPhysics() { return hasPhysics; }
                @Override public boolean isEffectiveAi() { return super.isEffectiveAi() && this.hasPhysics(); }
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player;
            import net.minecraft.world.entity.LivingEntity;
            public class Player extends LivingEntity {
                private final boolean local;
                public Player(boolean client, boolean local) { super(client); this.local = local; }
                public boolean isLocalPlayer() { return local; }
            }
        """,
        "net/minecraft/client/player/LocalPlayer.java" to """
            package net.minecraft.client.player;
            import net.minecraft.world.entity.player.Player;
            public class LocalPlayer extends Player {
                public LocalPlayer() { super(true, true); }
                @Override public boolean isEffectiveAi() { return true; }
            }
        """,
        "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to """
            package net.minecraft.world.entity.ai.targeting;
            import java.util.function.Predicate;
            import net.minecraft.world.entity.LivingEntity;
            public class TargetingConditions {
                private Predicate<LivingEntity> selector;
                public static TargetingConditions forCombat() { return new TargetingConditions(); }
                public TargetingConditions selector(Predicate<LivingEntity> predicate) { this.selector = predicate; return this; }
                public boolean test(LivingEntity attacker, LivingEntity target) { return selector == null || selector.test(target); }
            }
        """,
        "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java" to """
            package net.minecraft.world.entity.ai.goal.target;
            import java.util.function.Predicate;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            public class NearestAttackableTargetGoal<T extends LivingEntity> {
                private final Predicate<LivingEntity> predicate;
                public NearestAttackableTargetGoal(Mob mob, Class<T> type, boolean see, Predicate<LivingEntity> predicate) {
                    this(mob, type, 10, see, false, predicate);
                }
                public NearestAttackableTargetGoal(Mob mob, Class<T> type, int interval, boolean see, boolean reach,
                                                   Predicate<LivingEntity> predicate) { this.predicate = predicate; }
                public boolean matches(LivingEntity target) { return predicate == null || predicate.test(target); }
            }
        """,
        "net/minecraft/world/entity/ai/navigation/FlyingPathNavigation.java" to """
            package net.minecraft.world.entity.ai.navigation;
            public class FlyingPathNavigation extends PathNavigation {
                public void setCanPassDoors(boolean value) { this.nodeEvaluator.setCanPassDoors(value); }
            }
        """
    )

    private fun targetApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import com.modporter.generated.contracts.v2612.entityai.LegacyEntityAuthority;
            import net.minecraft.world.level.Level;
            public class Entity {
                private final Level level;
                private final boolean localAuthoritative;
                public Entity() { this(false); }
                public Entity(boolean client) { this.level = new Level(client); this.localAuthoritative = true; }
                public Level level() { return level; }
                public LivingEntity getControllingPassenger() { return null; }
                public final boolean isLocalInstanceAuthoritative() { return localAuthoritative; }
                public boolean isEffectiveAi() {
                    // Explicit model of LegacyEntityAuthorityEntityMixin's HEAD gate. ToolProvider does not weave Mixins.
                    if (LegacyEntityAuthority.isScoped(this)) return LegacyEntityAuthority.legacyEntityDefault(this);
                    return this.isLocalInstanceAuthoritative();
                }
            }
        """,
        "net/minecraft/world/entity/Mob.java" to """
            package net.minecraft.world.entity;
            public class Mob extends LivingEntity {
                private final boolean noAi;
                public Mob() { this(false, false); }
                public Mob(boolean client, boolean noAi) { super(client); this.noAi = noAi; }
                public boolean isNoAi() { return noAi; }
                @Override public boolean isEffectiveAi() { return super.isEffectiveAi() && !this.isNoAi(); }
            }
        """,
        "net/minecraft/world/entity/decoration/ArmorStand.java" to """
            package net.minecraft.world.entity.decoration;
            import net.minecraft.world.entity.LivingEntity;
            public class ArmorStand extends LivingEntity {
                private final boolean hasPhysics;
                public ArmorStand(boolean client, boolean hasPhysics) { super(client); this.hasPhysics = hasPhysics; }
                public boolean hasPhysics() { return hasPhysics; }
                @Override public boolean isEffectiveAi() { return super.isEffectiveAi() && this.hasPhysics(); }
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player;
            import com.modporter.generated.contracts.v2612.entityai.LegacyEntityAuthority;
            import net.minecraft.world.entity.LivingEntity;
            public class Player extends LivingEntity {
                private final boolean local;
                public Player(boolean client, boolean local) { super(client); this.local = local; }
                public boolean isLocalPlayer() { return local; }
                @Override public boolean isEffectiveAi() {
                    // Explicit model of LegacyEntityAuthorityPlayerMixin's HEAD gate. ToolProvider does not weave Mixins.
                    if (LegacyEntityAuthority.isScoped(this)) return LegacyEntityAuthority.legacyPlayerDefault(this);
                    return !this.level().isClientSide() || this.isLocalPlayer();
                }
            }
        """,
        "net/minecraft/client/player/LocalPlayer.java" to """
            package net.minecraft.client.player;
            import net.minecraft.world.entity.player.Player;
            public class LocalPlayer extends Player {
                public LocalPlayer() { super(true, true); }
            }
        """,
        "net/minecraft/world/entity/decoration/Mannequin.java" to """
            package net.minecraft.world.entity.decoration;
            import net.minecraft.world.entity.LivingEntity;
            public class Mannequin extends LivingEntity {
                private final boolean immovable;
                public Mannequin(boolean client, boolean immovable) { super(client); this.immovable = immovable; }
                public boolean getImmovable() { return immovable; }
                @Override public boolean isEffectiveAi() { return !this.getImmovable() && super.isEffectiveAi(); }
            }
        """,
        "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to """
            package net.minecraft.world.entity.ai.targeting;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.LivingEntity;
            public class TargetingConditions {
                private Selector selector;
                public static TargetingConditions forCombat() { return new TargetingConditions(); }
                public TargetingConditions selector(Selector selector) { this.selector = selector; return this; }
                public boolean test(ServerLevel level, LivingEntity attacker, LivingEntity target) {
                    return selector == null || selector.test(target, level);
                }
                @FunctionalInterface public interface Selector { boolean test(LivingEntity target, ServerLevel level); }
            }
        """,
        "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java" to """
            package net.minecraft.world.entity.ai.goal.target;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            public class NearestAttackableTargetGoal<T extends LivingEntity> {
                private final TargetingConditions.Selector selector;
                public NearestAttackableTargetGoal(Mob mob, Class<T> type, boolean see, TargetingConditions.Selector selector) {
                    this(mob, type, 10, see, false, selector);
                }
                public NearestAttackableTargetGoal(Mob mob, Class<T> type, int interval, boolean see, boolean reach,
                                                   TargetingConditions.Selector selector) { this.selector = selector; }
                public boolean matches(LivingEntity target) {
                    return selector == null || selector.test(target, new ServerLevel());
                }
            }
        """,
        "net/minecraft/world/entity/ai/navigation/FlyingPathNavigation.java" to """
            package net.minecraft.world.entity.ai.navigation;
            import com.modporter.generated.contracts.v2612.mixin.LegacyPathNavigationNodeEvaluatorAccessor;
            import net.minecraft.world.level.pathfinder.NodeEvaluator;
            public class FlyingPathNavigation extends PathNavigation implements LegacyPathNavigationNodeEvaluatorAccessor {
                @Override public NodeEvaluator modporter${'$'}ai${'$'}nodeEvaluator() { return this.nodeEvaluator; }
            }
        """
    )

    private fun commonApi(): Map<String, String> = mapOf(
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
        "net/minecraft/world/level/Level.java" to """
            package net.minecraft.world.level;
            public class Level {
                private final boolean client;
                public Level(boolean client) { this.client = client; }
                public boolean isClientSide() { return client; }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity {
                public LivingEntity() { super(); }
                public LivingEntity(boolean client) { super(client); }
            }
        """,
        "net/minecraft/world/level/pathfinder/NodeEvaluator.java" to """
            package net.minecraft.world.level.pathfinder;
            public class NodeEvaluator {
                protected boolean canPassDoors = true;
                public void setCanPassDoors(boolean value) { this.canPassDoors = value; }
                public boolean canPassDoors() { return canPassDoors; }
            }
        """,
        "net/minecraft/world/entity/ai/navigation/PathNavigation.java" to """
            package net.minecraft.world.entity.ai.navigation;
            import net.minecraft.world.level.pathfinder.NodeEvaluator;
            public class PathNavigation {
                protected NodeEvaluator nodeEvaluator = new NodeEvaluator();
                public boolean canPassDoors() { return nodeEvaluator.canPassDoors(); }
            }
        """
    )

    private fun mixinApi(): Map<String, String> = mapOf(
        "org/spongepowered/asm/mixin/Mixin.java" to """
            package org.spongepowered.asm.mixin;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE)
            public @interface Mixin { Class<?>[] value(); }
        """,
        "org/spongepowered/asm/mixin/gen/Accessor.java" to """
            package org.spongepowered.asm.mixin.gen;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD)
            public @interface Accessor { String value(); }
        """,
        "org/spongepowered/asm/mixin/injection/At.java" to """
            package org.spongepowered.asm.mixin.injection;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
            public @interface At { String value(); }
        """,
        "org/spongepowered/asm/mixin/injection/Inject.java" to """
            package org.spongepowered.asm.mixin.injection;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD)
            public @interface Inject {
                String method(); At at(); boolean cancellable() default false; int require() default -1;
            }
        """,
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to """
            package org.spongepowered.asm.mixin.injection.callback;
            public class CallbackInfoReturnable<T> {
                public void setReturnValue(T value) {}
            }
        """
    )

    @Test fun `Animal and TemptGoal mob Monster and Mob attribute factories supply TEMPT_RANGE cleanly and idempotently`() {
        val api = mapOf(
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public abstract class Entity {}
            """,
            "net/minecraft/world/entity/EntityType.java" to """
                package net.minecraft.world.entity;
                public class EntityType<T extends Entity> {}
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class LivingEntity extends Entity {
                    public static AttributeSupplier.Builder createLivingAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/ai/attributes/Attributes.java" to """
                package net.minecraft.world.entity.ai.attributes;
                public class Attributes {
                    public static final String MAX_HEALTH = "health";
                    public static final String TEMPT_RANGE = "tempt_range";
                }
            """,
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier.java" to """
                package net.minecraft.world.entity.ai.attributes;
                public class AttributeSupplier {
                    public static class Builder {
                        public Builder add(String name, double value) { return this; }
                        public AttributeSupplier build() { return new AttributeSupplier(); }
                    }
                }
            """,
            "net/minecraft/world/entity/Mob.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Mob extends LivingEntity {
                    public static AttributeSupplier.Builder createMobAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/PathfinderMob.java" to """
                package net.minecraft.world.entity;
                public class PathfinderMob extends Mob {}
            """,
            "net/minecraft/world/entity/animal/Animal.java" to """
                package net.minecraft.world.entity.animal;
                public class Animal extends net.minecraft.world.entity.PathfinderMob {}
            """,
            "net/minecraft/world/entity/animal/WaterAnimal.java" to """
                package net.minecraft.world.entity.animal;
                public class WaterAnimal extends net.minecraft.world.entity.PathfinderMob {}
            """,
            "net/minecraft/world/entity/monster/Monster.java" to """
                package net.minecraft.world.entity.monster;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Monster extends net.minecraft.world.entity.PathfinderMob {
                    public static AttributeSupplier.Builder createMonsterAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/ai/goal/TemptGoal.java" to """
                package net.minecraft.world.entity.ai.goal;
                public class TemptGoal {
                    public TemptGoal(net.minecraft.world.entity.PathfinderMob mob, double speed) {}
                }
            """,
            "net/neoforged/neoforge/event/entity/EntityAttributeCreationEvent.java" to """
                package net.neoforged.neoforge.event.entity;
                public class EntityAttributeCreationEvent {
                    public void put(net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.LivingEntity> type,
                                    net.minecraft.world.entity.ai.attributes.AttributeSupplier supplier) {}
                }
            """
        )
        val project = project("tempt-range-attrs", api, mapOf(
            "sample/CustomTempt.java" to """
                package sample;
                import net.minecraft.world.entity.PathfinderMob;
                import net.minecraft.world.entity.ai.goal.TemptGoal;
                class CustomTempt extends TemptGoal {
                    CustomTempt(PathfinderMob mob, double speed) { super(mob, speed); }
                }
            """,
            "sample/Entities.java" to """
                package sample;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.Mob;
                import net.minecraft.world.entity.animal.Animal;
                import net.minecraft.world.entity.animal.WaterAnimal;
                import net.minecraft.world.entity.monster.Monster;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                import net.minecraft.world.entity.ai.attributes.Attributes;
                import net.minecraft.world.entity.ai.goal.TemptGoal;
                import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;

                class SnakeAnimal extends Animal {
                    static AttributeSupplier.Builder bakeAttributes() {
                        return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 40.0D);
                    }
                }
                class TemptingFish extends WaterAnimal {
                    void registerGoals() {
                        new TemptGoal(this, 1.0D);
                    }
                    static AttributeSupplier.Builder bakeAttributes() {
                        return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 10.0D);
                    }
                }
                class CustomTemptMob extends Mob {
                    void registerGoals() {
                        new CustomTempt(null, 1.0D);
                    }
                    static AttributeSupplier.Builder bakeAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 12.0D);
                    }
                }
                class PlainMonster extends Monster {
                    static AttributeSupplier.Builder bakeAttributes() {
                        return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 25.0D);
                    }
                }
                class ExplicitRangeAnimal extends Animal {
                    static AttributeSupplier.Builder bakeAttributes() {
                        return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 20.0D).add(Attributes.TEMPT_RANGE, 16.0D);
                    }
                }
                class RegistryAttrs {
                    static final EntityType<SnakeAnimal> SNAKE = null;
                    static void onAttrs(EntityAttributeCreationEvent event) {
                        event.put(SNAKE, Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 30.0D).build());
                    }
                }
            """
        ))
        val planner = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.flatMap(planner::plan).forEach { it() }
        val printed = print(project).getValue("sample/Entities.java")
        val temptAttr = "net.minecraft.world.entity.ai.attributes.Attributes.TEMPT_RANGE"
        assertContains(printed, "return Monster.createMonsterAttributes().add($temptAttr, 10.0D).add(Attributes.MAX_HEALTH, 40.0D);")
        assertContains(printed, "return Monster.createMonsterAttributes().add($temptAttr, 10.0D).add(Attributes.MAX_HEALTH, 10.0D);")
        assertContains(printed, "return Mob.createMobAttributes().add($temptAttr, 10.0D).add(Attributes.MAX_HEALTH, 12.0D);")
        assertContains(printed, "return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 25.0D);")
        assertContains(printed, "return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 20.0D).add(Attributes.TEMPT_RANGE, 16.0D);")
        assertContains(printed, "event.put(SNAKE, Monster.createMonsterAttributes().add($temptAttr, 10.0D).add(Attributes.MAX_HEALTH, 30.0D).build());")
        assertTrue(planner.notes().any { it.section == "Animal attributes" })
        val rerun = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        assertTrue(project.units.flatMap(rerun::plan).isEmpty(), "Expected idempotent re-run")
    }

    @Test fun `vanilla Rabbit Goat and Zombie subclasses receive required superclass attributes without duplicating explicit ones`() {
        val api = mapOf(
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public abstract class Entity {}
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class LivingEntity extends Entity {
                    public static AttributeSupplier.Builder createLivingAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/ai/attributes/Attributes.java" to """
                package net.minecraft.world.entity.ai.attributes;
                public class Attributes {
                    public static final String MAX_HEALTH = "health";
                    public static final String MOVEMENT_SPEED = "speed";
                    public static final String TEMPT_RANGE = "tempt_range";
                    public static final String ATTACK_DAMAGE = "attack_damage";
                    public static final String SPAWN_REINFORCEMENTS_CHANCE = "spawn_reinforcements";
                }
            """,
            "net/minecraft/world/entity/ai/attributes/AttributeSupplier.java" to """
                package net.minecraft.world.entity.ai.attributes;
                public class AttributeSupplier {
                    public static class Builder {
                        public Builder add(String name, double value) { return this; }
                        public AttributeSupplier build() { return new AttributeSupplier(); }
                    }
                }
            """,
            "net/minecraft/world/entity/Mob.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Mob extends LivingEntity {
                    public static AttributeSupplier.Builder createMobAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/PathfinderMob.java" to """
                package net.minecraft.world.entity;
                public class PathfinderMob extends Mob {}
            """,
            "net/minecraft/world/entity/animal/Animal.java" to """
                package net.minecraft.world.entity.animal;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Animal extends net.minecraft.world.entity.PathfinderMob {
                    public static AttributeSupplier.Builder createAnimalAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/animal/Rabbit.java" to """
                package net.minecraft.world.entity.animal;
                public class Rabbit extends Animal {}
            """,
            "net/minecraft/world/entity/animal/goat/Goat.java" to """
                package net.minecraft.world.entity.animal.goat;
                import net.minecraft.world.entity.animal.Animal;
                public class Goat extends Animal {}
            """,
            "net/minecraft/world/entity/monster/Monster.java" to """
                package net.minecraft.world.entity.monster;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                public class Monster extends net.minecraft.world.entity.PathfinderMob {
                    public static AttributeSupplier.Builder createMonsterAttributes() { return new AttributeSupplier.Builder(); }
                }
            """,
            "net/minecraft/world/entity/monster/Zombie.java" to """
                package net.minecraft.world.entity.monster;
                public class Zombie extends Monster {}
            """
        )
        val project = project("superclass-required-attrs", api, mapOf(
            "sample/Subclasses.java" to """
                package sample;
                import net.minecraft.world.entity.Mob;
                import net.minecraft.world.entity.animal.Animal;
                import net.minecraft.world.entity.animal.Rabbit;
                import net.minecraft.world.entity.animal.goat.Goat;
                import net.minecraft.world.entity.monster.Monster;
                import net.minecraft.world.entity.monster.Zombie;
                import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
                import net.minecraft.world.entity.ai.attributes.Attributes;

                class EasterBunny extends Rabbit {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20.0).add(Attributes.MOVEMENT_SPEED, 0.35);
                    }
                }
                class ArmedBunny extends Rabbit {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 10.0).add(Attributes.ATTACK_DAMAGE, 4.0);
                    }
                }
                class WildGoat extends Goat {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 12.0);
                    }
                }
                class FierceGoat extends Goat {
                    static AttributeSupplier.Builder createAttributes() {
                        return Monster.createMonsterAttributes().add(Attributes.MAX_HEALTH, 14.0);
                    }
                }
                class PlainZombie extends Zombie {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 24.0);
                    }
                }
                class VarBunny extends Rabbit {
                    static AttributeSupplier.Builder createAttributes() {
                        AttributeSupplier.Builder b = Mob.createMobAttributes();
                        b.add(Attributes.ATTACK_DAMAGE, 5.0);
                        return b;
                    }
                }
                class PlainAnimal extends Animal {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 8.0);
                    }
                }
                class PlainMob extends Mob {
                    static AttributeSupplier.Builder createAttributes() {
                        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 6.0);
                    }
                }
            """
        ))
        val planner = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        project.units.flatMap(planner::plan).forEach { it() }
        val printed = print(project).getValue("sample/Subclasses.java")
        val attrPrefix = "net.minecraft.world.entity.ai.attributes.Attributes"
        val animalFactory = "net.minecraft.world.entity.animal.Animal.createAnimalAttributes()"
        assertContains(printed, "return $animalFactory.add($attrPrefix.ATTACK_DAMAGE, 3.0D).add(Attributes.MAX_HEALTH, 20.0).add(Attributes.MOVEMENT_SPEED, 0.35);")
        assertContains(printed, "return $animalFactory.add(Attributes.MAX_HEALTH, 10.0).add(Attributes.ATTACK_DAMAGE, 4.0);")
        assertContains(printed, "return $animalFactory.add($attrPrefix.ATTACK_DAMAGE, 2.0D).add(Attributes.MAX_HEALTH, 12.0);")
        assertContains(printed, "return Monster.createMonsterAttributes().add($attrPrefix.TEMPT_RANGE, 10.0D).add(Attributes.MAX_HEALTH, 14.0);")
        assertContains(printed, "return Mob.createMobAttributes().add($attrPrefix.SPAWN_REINFORCEMENTS_CHANCE, 0.0D).add(Attributes.MAX_HEALTH, 24.0);")
        assertFalse("ATTACK_DAMAGE, 0.0" in printed || "TEMPT_RANGE" in printed.substringAfter("PlainZombie").substringBefore("VarBunny"), printed)
        assertContains(printed, "AttributeSupplier.Builder b = $animalFactory;\n        b.add(Attributes.ATTACK_DAMAGE, 5.0);")
        assertContains(printed, "return $animalFactory.add(Attributes.MAX_HEALTH, 8.0);")
        assertContains(printed, "return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 6.0);")
        assertTrue(planner.notes().any { it.section == "Inherited entity attributes" })
        val rerun = Neo2612EntityAiContracts(project.root, project.units, project.solver, Neo2612GeneratedMixins())
        assertTrue(project.units.flatMap(rerun::plan).isEmpty(), "Expected idempotent re-run")
    }
}
