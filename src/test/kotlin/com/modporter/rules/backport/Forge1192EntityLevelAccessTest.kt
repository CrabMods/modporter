package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192EntityLevelAccessTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192EntityLevelAccess
    private val entity = "net.minecraft.world.entity.Entity"
    private val castLocal = """
        package example;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.player.Player;
        public final class Observation {
            public static Object examine(Object incoming) {
                var actor = (Entity) incoming;
                if (actor instanceof Player) return null;
                return actor.level();
            }
        }
    """.trimIndent()

    private fun checkLocal(text: String, changes: Int = 0, holds: Int = 0) {
        val file = source("Observation", text)
        val before = file.readText()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(changes, dry.changes.size, dry.toString())
        assertEquals(holds, dry.refusals.size, dry.toString())
        assertEquals(before, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(if (changes > 0) before.replace("level()", "getLevel()") else before, file.readText())
        if (changes > 0) assertTrue(pass.analyze(dir).changes.isEmpty())
    }

    @Test fun supportsDirectCastWithAnEarlyPlayerExit() = checkLocal(castLocal, changes = 1)

    @Test fun supportsAnExplicitLivingCastAndGuard() =
        checkLocal(castLocal.replace("Entity", "LivingEntity"), changes = 1)

    @Test fun guardMayUseAStatementBlock() =
        checkLocal(castLocal.replace("return null;", "{ return null; }"), changes = 1)

    @Test fun qualifiedCastHasTheSameStaticReceiver() =
        checkLocal(castLocal.replace("import $entity;", "").replace("(Entity)", "($entity)"), changes = 1)

    @Test fun onlyAnExactNegativeBranchQualifies() {
        val branch = castLocal.replace("if (actor instanceof Player) return null;", "")
            .replace("return actor.level();", "if (!(actor instanceof Player)) return actor.level(); return null;")
        checkLocal(branch, changes = 1)
        checkLocal(branch.replace("!(actor", "(actor"), holds = 1)
    }

    @Test fun inferredReadKeepsTriviaAndOrder() = checkLocal(
        castLocal.replace("var actor", "final var actor").replace("actor.level()", "(actor) /* world */ . level()")
            .replace("\n", "\r\n"), changes = 1,
    )

    @Test fun guardDominatesRepeatedCalls() = checkLocal(
        castLocal.replace("return actor.level();", "if (actor.level() != null) return actor.level(); return null;"),
        changes = 2,
    )

    @Test fun noTestOrWrongTestCannotExcludeAPlayer() {
        for (bad in listOf("", "if (incoming instanceof Player) return null;",
            "if (!(actor instanceof Player)) return null;", "if (actor == null) return null;",
            "if (actor instanceof Player) incoming = null;",
            "if (actor instanceof Player && incoming != null) return null;"))
            checkLocal(castLocal.replace("if (actor instanceof Player) return null;", bad), holds = 1)
    }

    @Test fun sameNamedFieldBeforeTheDeclarationIsNotTheCastAlias() {
        val before = castLocal.replace("public static Object", "private static Object actor; public static Object")
            .replace("var actor = (Entity) incoming;", "")
            .replace("return actor.level();", "var actor = (Entity) incoming; return actor.level();")
        checkLocal(before, holds = 1)
    }

    @Test fun anyAssignmentToTheAliasRejectsTheProof() {
        checkLocal(castLocal.replace("return actor.level();", "(actor) = null; return actor.level();"), holds = 1)
        checkLocal(castLocal.replace("return actor.level();", "actor = (Entity) other(); return actor.level();"), holds = 1)
    }

    @Test fun rejectDeferredAccessAndEveryBoundReferenceShape() {
        for (bad in listOf("() -> actor.level()", "actor::level", "(actor)::level"))
            checkLocal(castLocal.replace("actor.level()", "(java.util.function.Supplier<Object>) $bad"), holds = 1)
    }

    @Test fun anUnresolvedReferenceRetainsEvenEarlierAcceptedCalls() {
        val ref = "java.util.function.Supplier<Object> deferred = actor::level;"
        checkLocal(castLocal.replace("return actor.level();", "if (actor.level() == null) return null; $ref return null;"),
            holds = 1)
    }

    @Test fun rejectAnEscapingOrRemappedMixinAlias() {
        val mixin = castLocal.replace("public final class", "import org.spongepowered.asm.mixin.Mixin; " +
            "@Mixin(Entity.class) public abstract class")
            .replace("public static Object examine(Object incoming)", "private Object examine()")
            .replace("(Entity) incoming", "(Entity) (Object) this")
        checkLocal(mixin, holds = 1)
        checkLocal(mixin.replace("if (actor instanceof Player) return null;", ""), holds = 1)
    }

    @Test fun leaveForeignAndShadowedCastsAlone() {
        checkLocal(castLocal.replace("import $entity;", "import other.Entity;"))
        checkLocal(castLocal.replace("class Observation {", "class Observation { interface Entity { Object level(); }"))
        checkLocal(castLocal.replace("static Object", "static <Entity extends Mirror> Object"))
    }

    @Test fun doNotInferTypesFromReceiverSpellingOrFactoryCalls() {
        checkLocal(castLocal.replace("(Entity) incoming", "resolve(incoming)"))
        checkLocal(castLocal.replace("(Entity) incoming", "(Other) incoming").replace("actor", "Entity"))
        checkLocal(castLocal.replace("actor.level()", "actor.level(1)"))
    }

    @Test fun localMustStillBeVisibleAtItsUse() {
        checkLocal(castLocal.replace("public static Object", "private static Other actor; public static Object")
            .replace("var actor = (Entity) incoming;", "{ var actor = (Entity) incoming; }"))
    }

    @Test fun theGuardMustUseTheNativePlayerType() {
        checkLocal(castLocal.replace("player.Player", "player.Other"), holds = 1)
        checkLocal(castLocal.replace("class Observation {", "class Observation { interface Player {}"), holds = 1)
        checkLocal(castLocal.replace("public final class", "import java.util.*; public final class"), holds = 1)
    }

    @Test fun inheritedOrNonStaticContextsRemainHeld() {
        checkLocal(castLocal.replace("public static Object", "public Object"), holds = 1)
        checkLocal(castLocal.replace("class Observation", "class Observation extends Parent"), holds = 1)
        checkLocal(castLocal.replace("class Observation", "class Observation implements Marker"), holds = 1)
    }

    @Test fun anAuthoredClassMaskingTheGuardInvalidatesTheWholeGraph() {
        val peer = dir.resolve("src/generated/java/net/minecraft/world/entity/player/Player.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraft.world.entity.player; class Player {}")
        checkLocal(castLocal, holds = 1)
    }

    @Test fun anOverrideInAnUnlistedEntityBranchStillStopsPublication() {
        source("Override", "package example; class Override extends Cow { Object getLevel() { return null; } }")
        checkLocal(castLocal, holds = 1)
    }

    @Test fun anOuterFunctionalCastDoesNotChangeTheBoundValue() {
        for (ref in listOf("((actor))::level", "((actor)::level)", "(actor::level)"))
            checkLocal(castLocal.replace("actor.level()", "(java.util.function.Supplier<Object>) $ref"), holds = 1)
    }

    @Test fun aCastInsideTheReceiverCanBindAnIndependentContract() {
        for (ref in listOf("((Other) actor)::level", "((Other)(actor))::level", "((Other)(Object)(actor))::level")) {
            val text = castLocal.replace("actor.level()", "(java.util.function.Supplier<Object>) $ref")
            checkLocal(text + "\ninterface Other { Object level(); }")
        }
    }

    @Test fun aProjectInferredLocalIsNotAnEntityThroughSpellingAlone() {
        val text = castLocal.replace("var actor = (Entity)", "var actor = (Other)")
            .replace("actor.level()", "(java.util.function.Supplier<Object>) (actor)::level")
        checkLocal(text + "\ninterface Other { Object level(); }")
    }

    @Test fun aDifferentBoundMemberIsNotADeferredWorldRead() =
        checkLocal(castLocal.replace("actor.level()", "(java.util.function.Supplier<Object>) (actor)::toString"))

    private val exact = """
        package example;
        import $entity;
        import net.minecraft.world.entity.LivingEntity;
        class Bodies {
            void f(Entity entity, Iterable<LivingEntity> entities) {
                entity.level();
                LivingEntity living = pick();
                living.level();
                for (LivingEntity other : entities) {
                    other.level();
                }
                invoke(() -> entity.level());
                ((Entity) unknown()).level();
                entity.level(10);
            }
        }
    """.trimIndent()

    private fun source(name: String, content: String) = dir.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(content.trimIndent())
    }

    @Test fun `changes proved parameter local foreach capture and cast receivers only`() {
        val file = source("Bodies", exact)
        val original = file.readText().replace("    ", "\t").replace("\n", "\r\n")
        file.writeText(original)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(5, dry.changes.size)
        assertEquals(original, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(original.replace(".level()", ".getLevel()"), file.readText())
        val second = pass.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `rewrites explicit this of native subclass but not an authored getter`() {
        val body = source("Bodies", """
            package example;
            import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
            class Bodies extends ThrowableItemProjectile {
                void f() { this.level(); }
            }
            class Custom extends ThrowableItemProjectile {
                Object level() { return null; }
                void f() { this.level(); }
            }
            class Special extends ThrowableItemProjectile {
                Object getLevel() { return null; }
                void f() { this.level(); }
            }
        """)
        val expected = body.readText().replaceFirst("this.level()", "this.getLevel()")
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertEquals(expected, body.readText())
    }

    @Test fun `requires lexical dominance and leaves patterns inferred vars and external owners unchanged`() {
        val body = source("Bodies", """
            package example;
            import $entity;
            import net.minecraft.server.level.ServerPlayer;
            class Bodies {
                Foreign entity;
                void f(ServerPlayer player, Object other) {
                    entity.level();
                    { Entity entity = getEntity(); }
                    entity.level();
                    player.level();
                    var inferred = getEntity();
                    inferred.level();
                    if (other instanceof Entity pattern) pattern.level();
                    getEntity().level();
                    invoke(x -> x.level());
                }
                void g($entity entity) { entity.level(); }
            }
        """)
        val expected = body.readText().replace("void g($entity entity) { entity.level(); }",
            "void g($entity entity) { entity.getLevel(); }")
            .replace("player.level();", "(($entity) player).getLevel();")
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(2, result.changes.size)
        assertEquals(expected, body.readText())
    }

    @Test fun `ignores same named foreign type and a lexically shadowed exact import`() {
        val other = source("AOther", """
            package example;
            import unrelated.Entity;
            class AOther { void f(Entity e) { e.level(); } }
        """)
        val shadow = source("BShadow", """
            package example;
            import $entity;
            class BShadow<Entity> { void f(Entity entity) { entity.level(); } }
        """)
        val before = listOf(other.readText(), shadow.readText())
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, listOf(other.readText(), shadow.readText()))
    }

    @Test fun `ServerPlayer upcast preserves Level typing and evaluates a nested receiver once`() {
        val body = source("Covariant", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            class Covariant {
                void f(ServerPlayer player) {
                    overload(player /* retain */ .level());
                    if (((ServerPlayer) next()).level() instanceof ServerLevel level) accept(level);
                }
            }
        """)
        val before = body.readText()
        val expected = before.replace("player /* retain */ .level()", "(($entity) player) /* retain */ .getLevel()")
            .replace("((ServerPlayer) next()).level()", "(($entity) ((ServerPlayer) next())).getLevel()")
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(dry, pass.apply(dir))
        assertEquals(expected, body.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun `does not inject a package name into a shadowed or unrelated ServerPlayer owner`() {
        val foreign = source("Foreign", """
            package example;
            import unrelated.ServerPlayer;
            class Foreign { void test(ServerPlayer player) { player.level(); } }
        """)
        val shadow = source("Shadow", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            class Shadow<net> { void test(ServerPlayer player) { player.level(); } }
        """)
        val before = listOf(foreign.readText(), shadow.readText())
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, listOf(foreign.readText(), shadow.readText()))
    }

    @Test fun `ServerPlayer must be bound on every path into the exact body or capture`() {
        val body = source("Flow", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            class Flow {
                void direct(Object value) {
                    if (value instanceof ServerPlayer direct) direct.level(); // positive arm
                }
                void conjunction(Object value, boolean enabled) {
                    if (enabled && (value instanceof ServerPlayer both && enabled)) {
                        invoke(() -> both.level()); // positive conjunction
                    }
                }
                void guard(Object value) {
                    if (!(value instanceof ServerPlayer after)) return;
                    invoke(() -> after.level()); // negative guard
                }
                void blockedGuard(Object value) {
                    if (!(value instanceof ServerPlayer after)) { return; }
                    after.level(); // braced guard
                }
                void siblings() {
                    invoke(() -> { ServerPlayer player = next(); invoke(() -> player.level()); }); // native first
                    invoke(() -> { Foreign player = foreign(); player.level(); }); // unrelated sibling
                    invoke(() -> { ServerPlayer player = next(); invoke(() -> player.level()); }); // native third
                }
            }
        """)
        val before = body.readText()
        val expected = before.lineSequence().joinToString("\n") { line ->
            if (line.substringAfter("// ", "") in setOf(
                    "positive arm", "positive conjunction", "negative guard", "braced guard", "native first", "native third",
                )) {
                Regex("""\b(direct|both|after|player)\.level\(\)""").replace(line) {
                    "(($entity) ${it.groupValues[1]}).getLevel()"
                }
            } else line
        }
        val result = pass.analyze(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(6, result.changes.size)
        assertEquals(result, pass.apply(dir))
        assertEquals(expected, body.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun `does not infer casts for OR else continuing guards sibling blocks or foreign owners`() {
        val main = source("Unknown", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            class Unknown {
                Foreign either, opposite, continuing, nonlocal, bare;
                void disjunction(Object value, boolean enabled) {
                    if (enabled || value instanceof ServerPlayer either) either.level();
                }
                void otherwise(Object value) {
                    if (value instanceof ServerPlayer opposite) { note(); } else opposite.level();
                }
                void continuing(Object value) {
                    if (!(value instanceof ServerPlayer continuing)) note();
                    continuing.level();
                }
                void noSiblingScope(Object value) {
                    { if (!(value instanceof ServerPlayer nonlocal)) return; }
                    nonlocal.level();
                }
                void useBeforeDeclaration() {
                    bare.level();
                    { ServerPlayer bare = next(); note(); }
                    { ServerPlayer bare = next(); note(); }
                }
                void unknownParameter() {
                    invoke(bare -> bare.level());
                }
            }
        """)
        val foreign = source("OtherFlow", """
            package example;
            import unrelated.ServerPlayer;
            class OtherFlow {
                void test(Object value) {
                    if (value instanceof ServerPlayer picked) picked.level();
                }
            }
        """)
        val before = listOf(main.readText(), foreign.readText())
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, listOf(main.readText(), foreign.readText()))
    }

    @Test fun `joins only exact native Forge event member descriptors`() {
        val body = source("NativeEvents", """
            package example;
            import net.minecraftforge.event.TickEvent;
            import net.minecraftforge.event.entity.living.LivingEvent;
            import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish;
            class NativeEvents {
                void tick(LivingEvent.LivingTickEvent event) {
                    invoke(() -> event.getEntity() /* preserve */ .level());
                    event.getEntity(1).level();
                }
                void player(TickEvent.PlayerTickEvent event) { (event.player).level(); }
                void finish(Finish event) { event.getEntity().level(); }
                void qualified(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent ev) {
                    ev.getEntity().level();
                }
                void unknown() { unknown().getEntity().level(); }
            }
        """)
        val expected = body.readText()
            .replace("getEntity() /* preserve */ .level()", "getEntity() /* preserve */ .getLevel()")
            .replace("(event.player).level()", "(event.player).getLevel()")
            .replace("event.getEntity().level()", "event.getEntity().getLevel()")
            .replace("ev.getEntity().level()", "ev.getEntity().getLevel()")
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(4, dry.changes.size)
        assertEquals(dry, pass.apply(dir))
        assertEquals(expected, body.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun `does not assume event name inheritance fields compatible or infer untyped lambda receivers`() {
        val other = source("OtherEvent", """
            package example;
            import unrelated.LivingEvent;
            import net.minecraftforge.event.TickEvent;
            class OtherEvent {
                void f(LivingEvent.LivingTickEvent event) { event.getEntity().level(); }
                void g(OwnEvent event) { event.getEntity().level(); }
                void h(TickEvent.PlayerTickEvent event) {
                    event.getEntity().level();
                    own().player.level();
                    withEvent(unknown -> unknown.player.level());
                }
            }
        """)
        val shadowed = source("ShadowedEvent", """
            package example;
            import net.minecraftforge.event.entity.living.LivingEvent;
            class ShadowedEvent<LivingEvent> {
                void f(LivingEvent.LivingTickEvent event) { event.getEntity().level(); }
            }
        """)
        val before = listOf(other.readText(), shadowed.readText())
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, listOf(other.readText(), shadowed.readText()))
    }

    @Test fun supportsNativePatternInShortCircuitRightAndAfterAReturnGuard() {
        val body = source("FlowOwners", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.animal.Cat;
            class FlowOwners {
                Foreign uncertain;
                void living(Object value) {
                    if (!(value instanceof LivingEntity entity) || entity.level() == null) return;
                    invoke(() -> entity.level());
                }
                void cat(Object value) {
                    if (!(value instanceof Cat cat)) return;
                    cat.level();
                }
                void noBinding(Object value, boolean side) {
                    if (side || value instanceof LivingEntity uncertain) uncertain.level();
                }
            }
        """)
        val before = body.readText()
        val expected = before.replace("entity.level()", "entity.getLevel()").replace("cat.level()", "cat.getLevel()")
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(dry, pass.apply(dir))
        assertEquals(expected, body.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    private val livingGuard = """
        package example;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.entity.player.Player;

        public final class Guard {
            public static Object inspect(Object input) {
                if (!(input instanceof LivingEntity subject) || subject instanceof Player) return null;
                return subject.level();
            }
        }
    """.trimIndent()

    private fun guardProof(text: String, count: Int = 0, hold: Boolean = false) {
        val file = source("Guard", text)
        val original = file.readText()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty(), dry.toString())
        assertEquals(if (hold) 1 else 0, dry.refusals.size, dry.toString())
        assertEquals(count, dry.changes.size, dry.toString())
        assertEquals(original, file.readText())
        assertEquals(dry, pass.apply(dir))
        val result = if (count == 0) original else original.replace("level(", "getLevel(")
        assertEquals(result, file.readText())
        if (count > 0) assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun guardedLivingWorldUsesTheSameReceiverOnlyOnce() {
        guardProof(livingGuard, 1)
        guardProof(livingGuard.replace("subject.level()", "((subject)).level()"), 1)
    }

    @Test fun earlierGuardOperandsDominateTheNextShortCircuitRead() {
        guardProof(livingGuard.replace("instanceof Player)", "instanceof Player || subject.level() == null)"), 2)
    }

    @Test fun positivePlayerExclusionMustDominateBothUses() {
        val branch = livingGuard.replace("return subject.level();", "return null;").replace(
            "if (!(input instanceof LivingEntity subject) || subject instanceof Player) return null;",
            "if (input instanceof LivingEntity subject && !(subject instanceof Player) && " +
                "subject.level() != null) return subject.level();",
        )
        guardProof(branch, 2)
        guardProof(branch.replace("!(subject instanceof Player)", "subject instanceof Player"))
    }

    @Test fun explicitReturnBlockAlsoTerminatesTheNegativeBranch() =
        guardProof(livingGuard.replace(") return null;", ") { return null; }"), 1)

    @Test fun anAdditionalKnownImportDoesNotIntroduceAnotherLivingEntity() {
        guardProof(livingGuard.replace("public final class", "import java.util.*;\n" +
            "import net.minecraft.world.entity.ai.attributes.*;\npublic final class"), 1)
    }

    @Test fun implicitPlayerPresenceIsNotEnough() {
        guardProof(livingGuard.replace(" || subject instanceof Player", ""))
        guardProof(livingGuard.replace("subject instanceof Player", "!(subject instanceof Player)"))
        guardProof(livingGuard.replace("subject instanceof Player", "input instanceof Player"))
    }

    @Test fun aLateOrConditionalExclusionDoesNotProveTheReceiver() {
        guardProof(livingGuard.replace("subject instanceof Player", "subject.level() == null || subject instanceof Player"))
        guardProof(livingGuard.replace("subject instanceof Player", "(subject instanceof Player && input == subject)"))
    }

    @Test fun noRewriteAfterRebindingThePattern() {
        guardProof(livingGuard.replace("return subject", "subject = (LivingEntity) other(); return subject"))
        guardProof(livingGuard.replace("return subject", "(subject) = candidate; return subject"))
    }

    @Test fun aDeferredReadOrAnUnresolvedSecondUseKeepsAllReads() {
        guardProof(livingGuard.replace("return subject", "return (java.util.function.Supplier<Object>) () -> subject"))
        guardProof(livingGuard.replace("return subject", "observe(subject::level); return subject"))
        guardProof(livingGuard.replace("return subject", "other.level(); return subject"))
        guardProof(livingGuard.replace("return subject", "subject.level(7); return subject"))
    }

    @Test fun newFlowRequiresAnUnshadowedStaticScope() {
        guardProof(livingGuard.replace("class Guard {", "class Guard { interface LivingEntity { Object level(); }"))
        guardProof(livingGuard.replace("class Guard", "class Guard<LivingEntity>"))
        guardProof(livingGuard.replace("static Object", "static <Player> Object"))
        guardProof(livingGuard.replace("static Object", "Object"))
    }

    @Test fun anEnclosingBaseCanSupplyThePatternType() {
        guardProof(livingGuard.replace("class Guard", "class Guard extends Base"))
        guardProof(livingGuard.replace("class Guard", "class Guard implements Mixin"))
    }

    @Test fun unrelatedImportsAndStaticTypesAreNotNativeProof() {
        for (extra in listOf("other.*", "other.LivingEntity", "static other.Base.*", "static other.Base.LivingEntity"))
            guardProof(livingGuard.replace("public final class", "import $extra;\npublic final class"))
        guardProof(livingGuard.replace(playerType, "elsewhere.Player"))
    }

    @Test fun samePackageOwnerOutranksTheOnDemandImport() {
        val mask = source("Mask", "package example; interface LivingEntity { Object level(); }")
        val before = mask.readText()
        guardProof(livingGuard)
        assertEquals(before, mask.readText())
    }

    @Test fun otherSourceSetsCanProvideAReplacementOrPackagePrefix() {
        val peer = dir.resolve("src/test/java/witness/Mask.java")
        peer.parent.createDirectories()
        for (text in listOf(
            "package net.minecraft.world.entity; class LivingEntity {}",
            "package net.minecraft.world.entity.player; class Player {}",
            "package net.minecraft.world; class entity {}",
            "package example; interface LivingEntity {}",
        )) {
            peer.writeText(text)
            guardProof(livingGuard)
            assertEquals(text, peer.readText())
        }
    }

    @Test fun aPeerInAnotherPackageDoesNotHideTheType() {
        val peer = dir.resolve("src/test/java/witness/Mask.java")
        peer.parent.createDirectories()
        peer.writeText("package witness; class LivingEntity {}")
        guardProof(livingGuard, 1)
    }

    @Test fun dispatchAndRemappingSlotsKeepTheWholeGuardUnpublished() {
        val mask = source("Mask", "")
        for (slot in listOf("level", "getLevel", "m_9236_")) {
            val text = "package example; abstract class Mask extends Animal { public abstract Object $slot(); }"
            mask.writeText(text)
            guardProof(livingGuard, hold = true)
            assertEquals(text, mask.readText())
        }
    }

    @Test fun aSupportBuildCannotProvidePositiveFlowEvidence() {
        val peer = witnessedPeer()
        val before = peer.readText()
        guardProof(livingGuard)
        assertEquals(before, peer.readText())
    }

    @Test fun aMixedMenuOrMixinDoesNotInheritTheGuard() {
        guardProof(livingGuard.replace("public final class", "@Mixin(Target.class) public final class"))
        guardProof(livingGuard.replace("class Guard", "class Guard extends AbstractContainerMenu"))
    }

    @Test fun unrelatedWildcardFlowDoesNotProveTheNativeOwner() {
        val body = source("UnprovedWildcard", """
            package example;
            import net.minecraft.world.entity.*;
            import unrelated.*;
            class UnprovedWildcard {
                void f(Object value) {
                    if (!(value instanceof LivingEntity entity) || entity.level() == null) return;
                    entity.level();
                }
            }
        """)
        val before = body.readText()
        val result = pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, body.readText())
    }

    @Test fun `an unparsable candidate refuses the project transaction`() {
        val good = source("Bodies", exact)
        val bad = source("ZBad", "package example; import $entity; class ZBad { void f(Entity e) { e.level( } }")
        val before = listOf(good.readText(), bad.readText())
        val result = pass.apply(dir)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertContains(result.errors.single(), "ZBad.java")
        assertEquals(before, listOf(good.readText(), bad.readText()))
    }

    private val liquidParent = "net.minecraft.world.level.block.LiquidBlock"
    private val playerType = "net.minecraft.world.entity.player.Player"
    private val current = """
        package example;
        import $liquidParent;
        import $playerType;
        import net.minecraft.world.level.Level;
        abstract class Current extends LiquidBlock {
            private record Reading(int age) {}
            Level sample(Player visitor) { return visitor /* keep */ .level(); }
        }
    """.trimIndent()

    @Test fun directLiquidBlockOnlyProvesAnImportedPlayerParameter() {
        val body = current.replace("private record", "void foreign(LiquidBlock other) { this.level(); other.level(); } private record")
            .replace("\n", "\r\n")
        val file = source("Current", current)
        file.writeText(body)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(1, dry.changeCount)
        assertEquals(body, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(body.replace("/* keep */ .level()", "/* keep */ .getLevel()"), file.readText())
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun ambiguousLiquidHierarchyOrSignatureCannotSupplyTheProof() {
        val file = source("Current", current)
        for (body in listOf(
            current.replace(liquidParent, "fluid.LiquidBlock"),
            current.replace(liquidParent, "net.minecraft.world.level.block.*"),
            current.replace(playerType, "foreign.Player"),
            current.replace("import $playerType;", "import $playerType; import foreign.*;"),
            current.replace("import $playerType;", "import $playerType; import static foreign.Aux.help;"),
            current.replace("class Current", "class Current<LiquidBlock>"),
            current.replace("class Current", "class Current<net>"),
            current.replace("extends LiquidBlock", "extends LiquidBlock implements Side"),
            current.replace("extends LiquidBlock", "extends LiquidBlock<Other>"),
            current.replace("extends LiquidBlock", "extends $liquidParent"),
            current.replace("Player visitor", "$playerType visitor"),
            current.replace("Level sample", "<Player> Level sample"),
            current.replace("Level sample", "class Player {} Level sample"),
            current.replace("abstract class", "@Mixin(Target.class) abstract class"),
            current.replace("abstract class", "class Shell { abstract class") + "}",
        )) {
            file.writeText(body)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), body)
            assertEquals(dry, pass.apply(dir))
            assertEquals(body, file.readText())
        }
    }

    @Test fun liquidProofDoesNotAuthorizeOtherBindingsAndDiscardsEarlierEdits() {
        val file = source("Current", current)
        for (extra in listOf(
            "void f(Player p) { Player q = p; q.level(); }",
            "void f(Player p) { ((Player) p).level(); }",
            "void f(Object p) { if (p instanceof Player q) q.level(); }",
            "void f(net.minecraft.world.entity.Entity e) { e.level(); }",
            "void f() { run((Player p) -> p.level()); }",
            "class Nested { void f(Player p) { p.level(); } }",
        )) {
            val body = current.dropLast(1) + extra + "}"
            file.writeText(body)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), extra)
            assertEquals(1, dry.refusals.size, extra)
            assertEquals(dry, pass.apply(dir))
            assertEquals(body, file.readText())
        }
    }

    @Test fun authoredLiquidAncestorsOrOverriddenPlayerSlotsHoldEveryFile() {
        val file = source("Current", current)
        val prior = source("Bodies", exact)
        val other = source("Other", "")
        for (body in listOf(
            "package net.minecraft.world.level.block; class LiquidBlock {}",
            "package net.minecraft.world.level.block; class Block {}",
            "package net.minecraft.world.level.block.state; class BlockBehaviour {}",
            "package net.minecraft.world.level.block; interface BucketPickup {}",
            "package net.minecraft.world.level; interface ItemLike {}",
            "package net.minecraft.world.flag; interface FeatureElement {}",
            "package net.minecraftforge.common.extensions; interface IForgeBlock { class Player {} }",
            "package net.minecraftforge.common.extensions; interface IForgeBucketPickup {}",
            "package net.minecraft.world.entity.player; class Player {}",
            "package example; import $playerType; abstract class Other extends Player { Object getLevel() { return null; } }",
        )) {
            other.writeText(body)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), body)
            assertContains(dry.refusals.single().reason, "Cannot prove the native world-access owner")
            assertEquals(dry, pass.apply(dir))
            assertEquals(current, file.readText())
            assertEquals(exact, prior.readText())
            assertEquals(body, other.readText())
        }
    }

    private val helperMixin = """
        package example;
        import net.minecraft.world.item.Item;
        import $playerType;
        import net.minecraft.world.level.Level;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.Unique;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        @SuppressWarnings("unused")
        @Mixin(Item.class)
        abstract class Ink {
            @Unique private static final int KEY = 8;
            @Inject(method = "notifyTick", at = @At("HEAD"), cancellable = true)
            private void tick(Player spectator, CallbackInfo callback) {
                if (eye(spectator) == view(spectator)) callback.cancel();
            }
            @Unique private Level eye(Player visitor) { return visitor /* retain */ .level(); }
            @Unique private Level view(Player witness) { return witness.level(); }
        }
    """.trimIndent()

    @Test fun privateUniqueHelperParametersUseOrdinaryPlayerDispatchWithoutEditingSelectors() {
        val file = source("Ink", helperMixin)
        for (text in listOf(
            helperMixin.replace("import $playerType;", "import $playerType; import unrelated.*;").replace("\n", "\r\n"),
            helperMixin.replace("notifyTick", "other").replace(", cancellable = true", "")
                .replace("eye(", "watch(").replace("visitor", "subject")
                .replace("abstract class", "final class"),
            helperMixin.substringBefore("    @Inject") + helperMixin.substringAfter("callback.cancel();\n    }"),
        )) {
            file.writeText(text)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
            assertEquals(2, dry.changeCount)
            assertEquals(text, file.readText())
            assertEquals(dry, pass.apply(dir))
            assertEquals(text.replace(".level()", ".getLevel()"), file.readText())
            assertEquals(0, pass.apply(dir).changeCount)
        }
    }

    private fun heldHelper(text: String) {
        val file = source("Ink", helperMixin)
        file.writeText(text)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), text)
        assertEquals(text, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(text, file.readText())
    }

    @Test fun selectorsRolesAndAnnotationIdentitiesAreNotInferredFromNames() {
        val source = helperMixin
        for ((token, variant) in listOf(
            "asm.mixin.Mixin" to "wrong.Mixin",
            "asm.mixin.Unique" to "wrong.Unique",
            "injection.Inject" to "elsewhere.Inject",
            "injection.At" to "elsewhere.At",
            "import org.spongepowered.asm.mixin.Unique;" to "import org.spongepowered.asm.mixin.*;",
            "Item.class" to "{Item.class}",
            "Item.class" to "targets = \"example.External\"",
            "Item.class" to "value = Item.class, remap = false",
            "Item.class" to "Player.class",
            "Item.class" to "Unresolved.class",
            "@Mixin(Item.class)" to "@Deprecated @Mixin(Item.class)",
            "@At(\"HEAD\")" to "@At(\"RETURN\")",
            "@At(\"HEAD\")" to "@At(value = \"HEAD\", remap = false)",
            "\"notifyTick\"" to "{\"notifyTick\"}",
            "\"notifyTick\"" to "\"tick*\"",
            "\"notifyTick\"" to "\"getLevel\"",
            "\"notifyTick\"" to "\"m_9236_\"",
            "cancellable = true" to "remap = true",
            "cancellable = true" to "cancellable = ACTIVE",
            "private void tick" to "public void tick",
            "@Unique private Level view" to "@Unique(silent = true) private Level view",
            "@Unique private Level view" to "@Unique @Deprecated private Level view",
            "@Unique private Level view" to "@Unique public Level view",
            "@Unique private Level view" to "@Unique private static Level view",
            "@Unique private Level view" to "private Level view",
        )) {
            assertContains(source, token)
            heldHelper(source.replace(token, variant))
        }
    }

    @Test fun mixinRequiresTheExactParameterForEveryCallInTheCompilationUnit() {
        for (variant in listOf(
            helperMixin.replace("if (eye(", "spectator.level(); if (eye("),
            helperMixin.replace("return witness.level()", "Player other = witness; return other.level()"),
            helperMixin.replace("witness.level()", "((Player) witness).level()"),
            helperMixin.replace("witness.level()", "this.level()"),
            helperMixin.replace("witness.level()", "obtain().level()"),
            helperMixin.replace("witness.level()", "other.level(5)"),
            helperMixin.replace("witness.level()", "level()"),
            helperMixin.replace("witness.level()", "witness.getLevel()"),
            helperMixin.replace("return witness.level()", "consume(witness::level); return witness.level()"),
            helperMixin.replace("return visitor", "run(() -> visitor.level()); return visitor"),
            helperMixin.replace("Player witness", "net.minecraft.server.level.ServerPlayer witness"),
            helperMixin.replace("Player witness", "$playerType witness"),
            helperMixin.replace("Player witness", "Player... witness"),
            helperMixin.replace("private Level view", "private <Player> Level view"),
            helperMixin.replace("class Ink", "class Ink extends Other"),
            helperMixin.replace("class Ink", "class Ink implements Other"),
            helperMixin.replace("class Ink", "class Ink<Player>"),
            helperMixin.replace("class Ink {", "class Ink { class Player {}"),
            helperMixin.replace("class Ink {", "class Ink { class Nested {}"),
            helperMixin.replace("import $playerType;", "import foreign.Player;"),
            helperMixin.replace("import $playerType;", "import $playerType; import static bridge.Support.*;"),
        )) {
            assertTrue(variant != helperMixin)
            heldHelper(variant)
        }
    }

    @Test fun replacingAHelperAnnotationOrTheNativePlayerHoldsAllFilesBeforeWrite() {
        val file = source("Ink", helperMixin)
        val ordinary = source("Bodies", exact)
        val extra = source("Peer", "")
        for (body in listOf(
            "package org.spongepowered.asm.mixin; @interface Mixin {}",
            "package org.spongepowered.asm.mixin; @interface Unique {}",
            "package org.spongepowered.asm.mixin.injection; @interface Inject {}",
            "package org.spongepowered.asm.mixin.injection; @interface At {}",
            "package net.minecraft.world.entity.player; class Player {}",
            "package example; import $playerType; class Peer extends Player { Object getLevel() { return null; } }",
            "package example; @Mixin(Target.class) class Peer { @Inject(method = \"level\") void hook() {} }",
        )) {
            extra.writeText(body)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), body)
            assertContains(dry.refusals.single().reason, "Cannot prove the native world-access owner")
            assertEquals(dry, pass.apply(dir))
            assertEquals(helperMixin, file.readText())
            assertEquals(exact, ordinary.readText())
            assertEquals(body, extra.readText())
        }
    }

    private fun headSource(
        owner: String = "net.minecraft.world.entity.projectile.FishingHook",
        selector: String = "catchingFish",
        takesPos: Boolean = true,
    ): String {
        val target = owner.substringAfterLast('.')
        val args = if (takesPos) "BlockPos pos, " else ""
        return """
            package example;
            import $owner;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin($target.class)
            abstract class Beam {
                @Inject(method = "$selector", at = @At("HEAD"), cancellable = true)
                private void check(${args}CallbackInfo info) {
                    $target local = ($target)(Object)this;
                    Level first = local /* stay */ .level();
                    if (first != local.level()) info.cancel();
                }
            }
        """.trimIndent()
    }

    @Test fun exactHeadReceiverOnlyRewritesDirectGetterTokens() {
        val file = source("Beam", "")
        val examples = listOf(
            headSource(),
            headSource().replace("local", "line").replace("(Object)this", "( (Object) /* space */ (this))")
                .replace("FishingHook line =", "final FishingHook line =").replace("\n", "\r\n"),
            headSource().replace("package example;", "package example; import java.lang.Object;")
                .replace("method = \"catchingFish\", at = @At(\"HEAD\"), cancellable = true",
                    "at = @At(\"HEAD\"), method = \"catchingFish\"")
                .replace("info.cancel()", "return"),
        ) + listOf(entity, "net.minecraft.world.entity.LivingEntity", playerType,
            "net.minecraft.world.entity.projectile.FishingHook").map { headSource(it, "tick", false) }
        for (text in examples) {
            file.writeText(text)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
            assertEquals(2, dry.changeCount)
            assertEquals(text, file.readText())
            assertEquals(dry, pass.apply(dir))
            val projected = text.replace(".level()", ".getLevel()")
            assertEquals(projected, file.readText())
            assertEquals(0, pass.apply(dir).changeCount)
            assertEquals(projected, file.readText())
        }
    }

    private fun heldHead(text: String) {
        val file = source("Beam", text)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), text)
        assertEquals(text, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(text, file.readText())
    }

    @Test fun wrongReceiverBindingOrEscapeHoldsEvenTheFirstCall() {
        val body = headSource()
        for ((token, variant) in listOf(
            "(Object)this" to "(Object)other",
            "(Object)this" to "(Object)Beam.this",
            "(Object)this" to "(Other)this",
            "(Object)this" to "(java.lang.Object)this",
            "(FishingHook)(Object)this" to "obtain()",
            "(FishingHook)" to "(Hook)",
            "(FishingHook)" to "(FishingHook[])",
            "FishingHook local =" to "FishingHook next, local =",
            "FishingHook local =" to "log(); FishingHook local =",
            "FishingHook local =" to "class Object {} FishingHook local =",
            "Level first =" to "local = other; Level first =",
            "if (first" to "consume(local); if (first",
            "if (first" to "consume(this); if (first",
            "if (first" to "consume(local::level); if (first",
            "if (first" to "consume(() -> local.level()); if (first",
            "if (first" to "consume(new Other() {}); if (first",
            "if (first" to "FishingHook other = local; if (first",
            "if (first" to "other.level(); if (first",
            "if (first" to "level(); if (first",
            "if (first" to "local.level(4); if (first",
            "if (first" to "local.m_9236_(); if (first",
            "if (first" to "local.getLevel(); if (first",
            "if (first" to "local = other; if (first",
        )) {
            assertContains(body, token)
            heldHead(body.replace(token, variant))
        }
    }

    @Test fun requireExactMixinHeadTargetSelectorSignatureAndImports() {
        val body = headSource()
        for ((token, variant) in listOf(
            "asm.mixin.Mixin" to "wrong.Mixin",
            "injection.Inject" to "wrong.Inject",
            "injection.At" to "wrong.At",
            "callback.CallbackInfo" to "wrong.CallbackInfo",
            "core.BlockPos" to "wrong.BlockPos",
            "package example;" to "package example; import wrong.Object;",
            "package example;" to "package example; import wrong.*;",
            "package example;" to "package example; import static wrong.Sample.*;",
            "FishingHook.class" to "targets = \"example.Target\"",
            "FishingHook.class" to "{FishingHook.class}",
            "FishingHook.class" to "value = FishingHook.class, remap = false",
            "abstract class Beam" to "class Beam<Object>",
            "abstract class Beam" to "class Beam extends Unknown",
            "abstract class Beam" to "class Beam implements Unknown",
            "abstract class Beam {" to "class Beam { int extra;",
            "abstract class Beam {" to "class Beam { void extra() {}",
            "private void check" to "private static void check",
            "private void check" to "public void check",
            "private void check" to "private int check",
            "BlockPos pos, " to "",
            "BlockPos pos, " to "int pos, ",
            "BlockPos pos, " to "BlockPos pos, Level level, ",
            "CallbackInfo info" to "CallbackInfo... info",
            "CallbackInfo info" to "CallbackInfo<Level> info",
            "CallbackInfo info" to "CallbackInfoReturnable info",
            "@At(\"HEAD\")" to "@At(\"TAIL\")",
            "@At(\"HEAD\")" to "@At(value = \"HEAD\")",
            "\"catchingFish\"" to "\"tick\"",
            "\"catchingFish\"" to "\"catchingFish(Lnet/minecraft/core/BlockPos;)V\"",
            "\"catchingFish\"" to "\"m_37145_\"",
            "\"catchingFish\"" to "{\"catchingFish\"}",
            "\"catchingFish\"" to "NAME",
            "cancellable = true" to "remap = false",
            "cancellable = true" to "cancellable = ACTIVE",
        )) {
            assertContains(body, token)
            heldHead(body.replace(token, variant))
        }
        heldHead(body.replace("package example;", "package example; import $playerType;")
            .replace("@Mixin(FishingHook.class)", "@Mixin(Player.class)"))
        heldHead(headSource(entity))
        heldHead(headSource(playerType))
        heldHead(headSource("net.minecraft.server.level.ServerPlayer", "tick", false))
        heldHead(headSource("net.minecraft.world.entity.projectile.ThrowableItemProjectile", "tick", false))
    }

    @Test fun handlerRuntimeTypesAndImplicitObjectParticipateInGraphCensus() {
        val body = headSource()
        val file = source("Beam", body)
        val ordinary = source("Bodies", exact)
        val extra = source("Peer", "")
        for (peer in listOf(
            "package example; class Object {}",
            "package java.lang; class Object {}",
            "package net.minecraft.world.entity.projectile; class Projectile {}",
            "package net.minecraft.world.entity.projectile; class FishingHook {}",
            "package net.minecraft.core; class BlockPos {}",
            "package net.minecraft.world.level; class Level {}",
            "package org.spongepowered.asm.mixin; @interface Mixin {}",
            "package org.spongepowered.asm.mixin.injection; @interface Inject {}",
            "package org.spongepowered.asm.mixin.injection; @interface At {}",
            "package org.spongepowered.asm.mixin.injection.callback; class CallbackInfo {}",
            "package example; class Shard extends FishingHook { Object getLevel() { return null; } }",
        )) {
            extra.writeText(peer)
            val dry = pass.analyze(dir)
            assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), peer)
            assertContains(dry.refusals.single().reason, "Cannot prove the native world-access owner")
            assertEquals(dry, pass.apply(dir))
            assertEquals(body, file.readText())
            assertEquals(exact, ordinary.readText())
            assertEquals(peer, extra.readText())
        }
    }

    private fun witnessedPeer(
        text: String = "package aux; import $entity; class Other { Object retained(Entity e) { return e.level(); } }",
        pkg: String = "aux",
    ): Path {
        val build = dir.resolve("src/support/sample").createDirectories()
        build.resolve("settings.gradle").writeText("")
        build.resolve("build.gradle").writeText("")
        build.resolve("src/main/java").createDirectories()
        val target = build.resolve("src/test/java/${pkg.replace('.', '/')}/Other.java")
        target.parent.createDirectories()
        target.writeText(text)
        return target
    }

    private val plainParameter = """
        package example;
        import $entity;
        class Reader {
            Object world(Entity e) { return e.level(); }
        }
    """.trimIndent()
    private val localPlayer = """
        package example;
        import net.minecraft.server.level.ServerPlayer;
        class Local {
            Object world(ServerPlayer input) {
                ServerPlayer named = input;
                return named.level();
            }
        }
    """.trimIndent()
    private val directSelf = """
        package example;
        import $entity;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.Level;
        abstract class Body extends Entity {
            Body(EntityType<?> type, Level level) { super(type, level); }
            Object current() { return this.level(); }
        }
    """.trimIndent()

    @Test fun nestedBuildWitnessPreservesDirectThisParameterAndLocalTypes() {
        val peer = witnessedPeer()
        val before = peer.readText()
        val parameter = source("Reader", plainParameter)
        val local = source("Local", localPlayer)
        val body = source("Body", directSelf)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(plainParameter, parameter.readText())
        assertEquals(localPlayer, local.readText())
        assertEquals(directSelf, body.readText())
        assertEquals(before, peer.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(plainParameter.replace("e.level()", "e.getLevel()"), parameter.readText())
        assertEquals(localPlayer.replace("named.level()", "(($entity) named).getLevel()"), local.readText())
        assertEquals(directSelf.replace("this.level()", "this.getLevel()"), body.readText())
        assertEquals(before, peer.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    private fun heldNested(vararg files: Path) {
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(before, files.map { it.readText() })
        assertEquals(dry, pass.apply(dir))
        assertEquals(before, files.map { it.readText() })
    }

    @Test fun nestedSelfRejectsAuthoredAncestorInterfaceAndAnonymousBoundary() {
        val peer = witnessedPeer()
        val f = source("Body", directSelf)
        for (bad in listOf(
            directSelf.replace("extends Entity", "extends Intermediate"),
            directSelf.replace("extends Entity", "extends Entity implements Extra"),
            directSelf.replace("Object current()", "Level getLevel() { return null; } Object current()"),
            directSelf.replace("return this.level();", "return new Object() { Object f(){ return this.level(); } };"),
        )) {
            f.writeText(bad)
            heldNested(f, peer)
        }
    }

    @Test fun nestedSelfCannotIgnoreARealDescendantOverrideInAPeer() {
        val file = source("Body", directSelf)
        val other = source("Reader", plainParameter)
        val peer = witnessedPeer(pkg = "example")
        for (slot in listOf("level", "getLevel", "m_9236_")) {
            peer.writeText("""
                package example;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.level.Level;
                abstract class Other extends Body {
                    Other(EntityType<?> t, Level l) { super(t, l); }
                    public Level $slot() { return null; }
                }
            """.trimIndent())
            heldNested(file, other, peer)
            assertTrue(pass.analyze(dir).refusals.isNotEmpty())
        }
    }

    @Test fun nestedParameterCannotBeCapturedFromOtherBindings() {
        val peer = witnessedPeer()
        val f = source("Reader", plainParameter)
        for (bad in listOf(
            plainParameter.replace("import $entity;", "import foreign.Entity;"),
            plainParameter.replace("import $entity;", "import net.minecraft.world.entity.*;"),
            plainParameter.replace("class Reader {", "class Reader extends Parent {"),
            plainParameter.replace("class Reader {", "class Reader { class Entity {}"),
            plainParameter.replace("e.level()", "((Entity)e).level()"),
            plainParameter.replace("Object world(Entity e) { return e.level(); }",
                "Object world(Object x) { return x instanceof Entity e ? e.level() : null; }"),
        )) {
            f.writeText(bad)
            heldNested(f, peer)
        }
    }

    @Test fun nestedLocalRequiresAnExplicitUnmaskedDeclarationAndScope() {
        val peer = witnessedPeer()
        val f = source("Local", localPlayer)
        for (bad in listOf(
            localPlayer.replace("ServerPlayer named", "var named"),
            localPlayer.replace("ServerPlayer named = input;", "{ ServerPlayer named = input; }"),
            localPlayer.replace("class Local {", "class Local { class net {}"),
            localPlayer.replace("net.minecraft.server.level.ServerPlayer", "other.ServerPlayer"),
            localPlayer.replace("ServerPlayer named = input;", "ServerPlayer named = input, second = input;"),
            localPlayer.replace("class Local {", "class Local { class ServerPlayer {}"),
        )) {
            f.writeText(bad)
            heldNested(f, peer)
        }
    }

    @Test fun nestedGraphHoldsAllFilesForUnresolvedDispatchOrMixedPackages() {
        val a = source("Reader", plainParameter)
        val b = source("Local", localPlayer)
        val c = source("Body", directSelf)
        val other = witnessedPeer()
        for (bad in listOf(
            "package aux; class Other extends Unknown { Object getLevel() { return null; } }",
            "package aux; class Other { Object x = new Unknown() { Object level() { return null; } }; }",
            "package aux; @Mixin(Object.class) class Other { @Inject(method = name()) void x() {} }",
            "package aux; @Mixin(Object.class) class Other { @Inject(method = \"level\") void x() {} }",
            "package another; class Other {}",
            "package aux; class Broken {",
        )) {
            other.writeText(bad)
            heldNested(a, b, c, other)
            assertTrue(pass.analyze(dir).refusals.isNotEmpty())
        }
    }

    @Test fun duplicatePeerOwnerOrSdkClassRejectsTheSameWorldAccessPlan() {
        val a = source("Reader", plainParameter)
        val local = source("Local", localPlayer)
        val peer = witnessedPeer("package example; class Reader {}", "example")
        heldNested(a, local, peer)
        peer.writeText("package example; class Other {}")
        val sdk = witnessedPeer("package net.minecraft.world.entity; class Entity {}", "net.minecraft.world.entity")
        heldNested(a, local, peer, sdk)
        assertContains(pass.analyze(dir).refusals.single().reason, "project declaration")
    }

    private val exposed = """
        package example;
        import net.minecraft.world.level.Level;
        import org.jetbrains.annotations.Nullable;
        interface WorldView {
            @Nullable Level getLevel();
            default boolean attached() { return getLevel() != null; }
        }
    """.trimIndent()
    private val container = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraft.world.level.block.state.BlockState;
        class Container extends BlockEntity implements WorldView {
            Container(BlockEntityType<?> type, BlockPos pos, BlockState state) { super(type, pos, state); }
        }
    """.trimIndent()

    @Test fun nonEntityWorldContractRequiresEveryEdgeAndLeavesTheContractUntouched() {
        val peer = witnessedPeer()
        val a = source("Reader", plainParameter)
        val b = source("WorldView", exposed)
        val c = source("Container", container)
        val d = source("Other", container.replace("Container", "Other").replace("implements WorldView", "implements example.WorldView"))
        val keep = listOf(b, c, d, peer)
        val expected = keep.map { it.readText() }
        val preview = pass.analyze(dir)
        assertEquals(1, preview.changes.size)
        assertTrue(preview.errors.isEmpty() && preview.refusals.isEmpty())
        assertEquals(plainParameter, a.readText())
        assertEquals(preview, pass.apply(dir))
        assertEquals(plainParameter.replace("e.level()", "e.getLevel()"), a.readText())
        assertEquals(expected, keep.map { it.readText() })
    }

    @Test fun aBodyAParentOrAnUnprovedTypeIsNotACleanInterfaceSlot() {
        val peer = witnessedPeer()
        val a = source("Reader", plainParameter)
        val c = source("Container", container)
        val b = source("WorldView", exposed)
        for (bad in listOf(
            exposed.replace("Level getLevel();", "default Level getLevel() { return null; }"),
            exposed.replace("interface WorldView", "interface WorldView extends Parent"),
            exposed.replace("interface WorldView", "interface WorldView<T>"),
            exposed.replace("net.minecraft.world.level.Level", "other.Level"),
            exposed.replace("org.jetbrains.annotations.Nullable", "other.Nullable"),
            exposed.replace("getLevel", "level"),
            exposed.replace("getLevel", "m_9236_"),
        )) {
            b.writeText(bad)
            heldNested(a, b, c, peer)
        }
    }

    @Test fun aMarkerInterfaceAloneCannotDisproveEntityDispatch() {
        val a = source("Reader", plainParameter)
        val b = source("WorldView", exposed)
        val peer = witnessedPeer()
        heldNested(a, b, peer)
        val c = source("Container", container)
        for (bad in listOf(
            container.replace("net.minecraft.world.level.block.entity.BlockEntity;", "other.BlockEntity;"),
            container.replace("extends BlockEntity", "extends Unknown"),
            container.replace("implements WorldView", "implements unknown.WorldView"),
            container.replace("implements WorldView", "implements WorldView, Additional"),
        )) {
            c.writeText(bad)
            heldNested(a, b, c, peer)
        }
    }

    @Test fun aSecondEdgeMayComeFromAnyPartOfTheWitness() {
        val peer = witnessedPeer()
        val a = source("Reader", plainParameter)
        val b = source("WorldView", exposed)
        val c = source("Container", container)
        for (bad in listOf(
            "abstract class Other extends Entity implements example.WorldView {}",
            "class Outer { class Other extends Unknown implements example.WorldView {} }",
            "interface Other extends example.WorldView {}",
            "class Other { Object x = new example.WorldView() {}; }",
            "record Other(int value) implements example.WorldView {}",
            "enum Other implements example.WorldView { ONE }",
            "class Other { class BlockEntity {} }",
            "class Other { interface WorldView {} }",
            "class Other<Level> {}",
            "class Other { class example {} }",
        )) {
            peer.writeText("package aux; import $entity; $bad")
            heldNested(a, b, c, peer)
        }
    }

    @Test fun aWorldSignatureDoesNotClearAnIndependentOverride() {
        val peer = witnessedPeer()
        val b = source("WorldView", exposed)
        val c = source("Container", container)
        val a = source("Reader", plainParameter)
        val body = source("Body", directSelf)
        peer.writeText("package aux; class Other extends Unknown { String getLevel() { return null; } }")
        heldNested(a, body, b, c, peer)
        peer.writeText("package aux; @Mixin(Object.class) class Other { @Inject(method = \"getLevel()V\") void call() {} }")
        heldNested(a, body, b, c, peer)
    }

    private val clockHost = """
        package example;
        import net.minecraft.core.BlockPos;
        import net.minecraft.server.level.ServerPlayer;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraft.world.level.block.state.BlockState;
        class Clock extends BlockEntity {
            Clock(BlockEntityType<?> kind, BlockPos pos, BlockState state) { super(kind, pos, state); }
            static long sample(ServerPlayer visitor) {
                return visitor.level().getGameTime();
            }
        }
    """.trimIndent()

    @Test fun conventionalHostPreservesTheLevelOverloadAndLeavesItsPeersAlone() {
        val sample = clockHost.replace("visitor.level().getGameTime()", "Reads.pick(visitor.level())")
        val clock = source("Clock", sample)
        val reads = source("Reads", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.server.level.ServerLevel;
            class Reads {
                static long pick(Level v) { return 1; }
                static long pick(ServerLevel v) { return 2; }
                static class ServerPlayer {}
            }
        """.trimIndent())
        val before = reads.readText()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(sample, clock.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(sample.replace("visitor.level()", "(($entity) visitor).getLevel()"), clock.readText())
        assertEquals(before, reads.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun conventionalHostRejectsAReplacedCapabilityAncestorBeforeAnyEdit() {
        val file = source("Clock", clockHost)
        val second = source("Reader", plainParameter)
        val peer = dir.resolve("src/test/java/net/minecraftforge/common/capabilities/Peer.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraftforge.common.capabilities; class CapabilityProvider { static class ServerPlayer {} }")
        val dry = pass.analyze(dir)
        assertContains(dry.refusals.single().reason, "project declaration net.minecraftforge.common.capabilities.CapabilityProvider")
        heldNested(file, second, peer)
    }

    @Test fun conventionalHostRetainsFullWorldSlotAndDeclarationChecks() {
        val file = source("Clock", clockHost)
        val peer = source("Other", "package example; class Other {}")
        val second = source("Reader", plainParameter)
        assertEquals(2, pass.analyze(dir).changes.size)
        for (body in listOf(
            "package example; class Other extends Unknown { Object getLevel() { return null; } }",
            "package example; class Reader {}",
            "package different; class Other {}",
        )) {
            peer.writeText(body)
            heldNested(file, second, peer)
        }
    }

    @Test fun conventionalHostDoesNotGeneralizeToOtherLexicalBindings() {
        val file = source("Clock", clockHost)
        for (bad in listOf(
            clockHost.replace("static long", "long"),
            clockHost.replace("extends BlockEntity", "extends Unknown"),
            clockHost.replace("static long", "static class ServerPlayer {} static long"),
            clockHost.replace("static long", "static class net {} static long"),
            clockHost.replace("ServerPlayer visitor", "ServerPlayer visitor, int extra"),
            clockHost.replace("entity.BlockEntity;", "entity.*;"),
            clockHost.replace("visitor.level()", "((ServerPlayer) visitor).level()"),
        )) {
            file.writeText(bad)
            heldNested(file)
        }
    }

    @Test fun directBlockHostKeepsAStaticParameterAndItsWorldDescriptor() {
        val peer = witnessedPeer()
        val witness = peer.readText()
        val file = source("Clock", clockHost)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(clockHost, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(clockHost.replace("visitor.level()", "(($entity) visitor).getLevel()"), file.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
        assertEquals(witness, peer.readText())
    }

    @Test fun directBlockHostDoesNotGrantGeneralLexicalPermission() {
        val peer = witnessedPeer()
        val file = source("Clock", clockHost)
        for (bad in listOf(
            clockHost.replace("static long", "long"),
            clockHost.replace("static long", "@Deprecated static long"),
            clockHost.replace("static long", "static <T> long"),
            clockHost.replace("ServerPlayer visitor", "ServerPlayer visitor, int extra"),
            clockHost.replace("ServerPlayer visitor", "ServerPlayer input")
                .replace("return visitor", "ServerPlayer visitor = input; return visitor"),
            clockHost.replace("return visitor", "return this"),
            clockHost.replace("visitor.level()", "((ServerPlayer) visitor).level()"),
            clockHost.replace("class Clock", "@Deprecated class Clock"),
            clockHost.replace("class Clock", "class Clock<K>"),
            clockHost.replace("extends BlockEntity", "extends Sibling"),
            clockHost.replace("extends BlockEntity", "extends BlockEntity implements View"),
            clockHost.replace("entity.BlockEntity;", "entity.*;"),
            clockHost.replace("level.ServerPlayer;", "level.*;"),
            clockHost.replace("core.BlockPos;", "core.BlockPos; import java.util.*;"),
            clockHost.replace("core.BlockPos;", "core.BlockPos; import static java.lang.Math.abs;"),
            clockHost.replace("entity.BlockEntity;", "other.BlockEntity;"),
            clockHost.replace("static long", "static class ServerPlayer {} static long"),
            clockHost.replace("static long", "static class net {} static long"),
        )) {
            file.writeText(bad)
            heldNested(file, peer)
        }
    }

    @Test fun blockScopeRequiresEveryInheritedOwnerAndHoldsTheWholeGraph() {
        val parent = "net.minecraftforge.common.capabilities"
        val peer = witnessedPeer("package $parent; interface Regional {}", parent)
        val file = source("Clock", clockHost)
        val other = source("Reader", plainParameter)
        val clean = pass.analyze(dir)
        assertTrue(clean.errors.isEmpty() && clean.refusals.isEmpty(), clean.toString())
        assertEquals(2, clean.changes.size)
        for (owner in listOf("CapabilityProvider", "ICapabilityProviderImpl",
            "ICapabilitySerializable", "ICapabilityProvider")) {
            peer.writeText("package $parent; class $owner { static class ServerPlayer {} }")
            heldNested(file, other, peer)
        }
        peer.writeText("package $parent; class Other extends Local { Object getLevel() { return null; } }")
        heldNested(file, other, peer)
    }

    @Test fun directBlockHostDoesNotChangeANeighboringWorldContract() {
        val peer = witnessedPeer()
        val file = source("Clock", clockHost)
        val view = source("WorldView", exposed)
        val impl = source("Container", container)
        val witness = peer.readText()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(clockHost, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(clockHost.replace("visitor.level()", "(($entity) visitor).getLevel()"), file.readText())
        assertEquals(exposed, view.readText())
        assertEquals(container, impl.readText())
        assertEquals(witness, peer.readText())
    }

    private val query = """
        package example;
        import $entity;
        import support.api.*;
        public class Query {
            public static Choice select(Entity target) {
                return target.level() == null ? null : () -> true;
            }
        }
    """.trimIndent()

    private fun contract(simple: String = "Choice") =
        dir.resolve("src/main/java/support/api/$simple.java").also {
            it.parent.createDirectories()
            it.writeText("package support.api; public interface $simple { boolean valid(); }")
        }

    @Test fun aLocalResultImportDoesNotDisplaceTheSingleEntityBinding() {
        val peer = witnessedPeer()
        val result = contract()
        val file = source("Query", query)
        if (Runtime.version().feature() != 17) {
            heldNested(peer, result, file)
            return
        }
        val saved = listOf(peer, result).map { it.readText() }
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(query, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(query.replace("target.level()", "target.getLevel()"), file.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
        assertEquals(saved, listOf(peer, result).map { it.readText() })
    }

    @Test fun noReceiverOrUnrelatedDemandCanSupplyTheProof() {
        val peer = witnessedPeer()
        val result = contract()
        val file = source("Query", query)
        for (bad in listOf(
            query.replace("import $entity;", "import net.minecraft.world.entity.*;"),
            query.replace("import $entity;", "import other.Entity;"),
            query.replace("support.api.*;", "support.api.*; import other.*;"),
            query.replace("support.api.*;", "support.api.*; import support.api.Choice;"),
            query.replace("support.api.*;", "support.api.*; import static java.lang.Math.abs;"),
            query.replace("support.api.*;", "unrelated.*;"),
            query.replace("class Query {", "class Query extends Ancestor {"),
            query.replace("class Query {", "class Query { class Entity {}"),
            query.replace("class Query {", "class Query { class Choice {}"),
            query.replace("static Choice", "Choice"),
            query.replace("static Choice", "static <Choice> Choice"),
            query.replace("static Choice", "static support.api.Choice"),
            query.replace("static Choice", "static Object"),
            query.replace("Entity target", "Entity target, int n"),
            query.replace("Entity target", "Entity other").replace("return target", "Entity target = other; return target"),
            query.replace("return target.level() == null ? null : () -> true;", "return () -> target.level() != null;"),
        )) {
            file.writeText(bad)
            heldNested(peer, result, file)
        }
    }

    @Test fun onlyAnUnambiguousMainInterfaceCanWitnessTheDemand() {
        val peer = witnessedPeer()
        val file = source("Query", query)
        heldNested(peer, file)
        val result = contract()
        val prior = result.readText()
        for (bad in listOf(
            prior.replace("public interface", "interface"),
            prior.replace("public interface", "public abstract class"),
            prior.replace("Choice {", "Choice<T> {"),
            prior.replace("Choice {", "Choice extends Other {"),
            prior.replace("support.api", "wrong.owner"),
        )) {
            result.writeText(bad)
            heldNested(peer, result, file)
        }
        result.writeText(prior)
        for (unresolved in listOf(
            "package aux; class Other { interface Choice {} }",
            "package aux; class Other { static class Entity {} }",
            "package aux; class Other extends Unknown { Object getLevel() { return null; } }",
            "package aux; class Other<T> { void f(Object o) { var x = new Unknown() { Object level() { return o; } }; } }",
        )) {
            peer.writeText(unresolved)
            heldNested(peer, result, file)
        }
    }

    @Test fun implicitJavaLangTypesAndSamePackageDeclarationsStayHeld() {
        val peer = witnessedPeer()
        val file = source("Query", query)
        for (simple in listOf("Runnable", "String", "AutoCloseable", "Object")) {
            val local = contract(simple)
            file.writeText(query.replace("Choice", simple))
            heldNested(peer, local, file)
        }
        file.writeText(query)
        val local = contract()
        val samePackage = source("Choice", "package example; interface Choice { boolean valid(); }")
        heldNested(peer, local, samePackage, file)
    }

    @Test fun nullableResultStillRequiresTheSingleNamedAnnotation() {
        val peer = witnessedPeer()
        val result = contract()
        val good = query.replace("import $entity;", "import $entity; import org.jetbrains.annotations.Nullable;")
            .replace("public static", "@Nullable public static")
        val file = source("Query", good.replace("org.jetbrains.annotations", "other"))
        heldNested(peer, result, file)
        file.writeText(good)
        if (Runtime.version().feature() != 17) {
            heldNested(peer, result, file)
            return
        }
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changes.size)
        assertEquals(dry, pass.apply(dir))
        assertEquals(good.replace("target.level()", "target.getLevel()"), file.readText())
    }

    private val menu = """
        package example;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        import net.minecraft.world.inventory.Slot;
        import net.minecraft.world.Container;
        import net.minecraft.world.item.ItemStack;
        public abstract class Pantry extends AbstractContainerMenu {
            private final Player keeper;
            protected Pantry(Container input, Player owner) {
                super(null, 19);
                keeper = owner;
                addSlot(new Slot(input, 1, 2, 3) {
                    @Override public void onTake(Player actor, ItemStack stack) {
                        if (actor.level().isClientSide) return;
                    }
                });
            }
            @Override public void slotsChanged(Container input) {
                if (!keeper.level().isClientSide) return;
            }
            @Override public void removed(Player actor) {
                if (actor.level().isClientSide) return;
            }
        }
    """.trimIndent()

    private fun inspectMenu(text: String = menu, expectedChanges: Int = 0, refused: Boolean = expectedChanges == 0) {
        val path = source("Pantry", text).also { it.writeText(text) }
        val initial = path.readText()
        val preview = pass.analyze(dir)
        assertEquals(initial, path.readText())
        assertEquals(preview, pass.apply(dir))
        assertTrue(preview.errors.isEmpty() && preview.skipped.isEmpty())
        assertEquals(expectedChanges, preview.changes.size, initial)
        if (refused) assertEquals(pass.registeredRuleIds.single(), preview.refusals.single().ruleId)
        else assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        val goal = if (expectedChanges == 0) initial else initial.replace(".level()", ".getLevel()")
        assertEquals(goal, path.readText())
        if (expectedChanges > 0) {
            assertTrue(pass.apply(dir).changes.isEmpty())
            assertEquals(goal, path.readText())
        }
    }

    @Test fun onlyThreeExactNativePlayerReadsChange() = inspectMenu(expectedChanges = 3)

    @Test fun aPrivateFinalMenuFieldDoesNotNeedAnUnrelatedParameterUse() {
        val input = menu.replace("if (actor.level().isClientSide) return;", "")
        inspectMenu(input, 1)
        inspectMenu(input.replace("private final", "private"))
        inspectMenu(input.replace("private final", "protected final"))
    }

    @Test fun directPlayerAndSlotParametersDoNotDependOnAField() {
        val input = menu.replace("if (!keeper.level().isClientSide) return;", "")
        inspectMenu(input, 2)
        inspectMenu(input.replace("void onTake(Player actor, ItemStack stack)", "boolean mayPickup(Player actor)")
            .replaceFirst("if (actor.level().isClientSide) return;", "return actor.level().isClientSide;"), 2)
    }

    @Test fun otherKnownMenuSignaturesStillUseTheDeclaredPlayer() {
        for ((signature, output) in listOf("boolean stillValid(Player actor)" to "return actor.level().isClientSide;",
            "boolean clickMenuButton(Player actor, int index)" to "return actor.level().isClientSide;",
            "ItemStack quickMoveStack(Player actor, int index)" to "actor.level(); return null;")) {
            val input = menu.substringBefore("void removed(Player actor)") + signature + " { " + output + " }\n}"
            inspectMenu(input, 3)
        }
    }

    @Test fun readOnlyNestedSourcesMayInvalidateButCannotSupplyTheMenu() {
        val witness = witnessedPeer()
        val reference = witness.readText()
        inspectMenu(expectedChanges = 3)
        assertEquals(reference, witness.readText())
        val conflict = "package aux; class Other { Object getLevel() { return null; } }"
        witness.writeText(conflict)
        inspectMenu()
        assertEquals(conflict, witness.readText())
    }

    @Test fun neitherMutableNorPublicFieldAuthorizesTheOtherReads() {
        for (bad in listOf("private", "public final", "protected final", "final"))
            inspectMenu(menu.replace("private final", bad))
    }

    @Test fun aShadowedFieldReferenceCannotAuthorizeSiblingEdits() {
        for (binding in listOf("Player keeper = null;", "Object keeper = null;", "Player keeper = this.keeper;"))
            inspectMenu(menu.replace("if (!keeper", binding + " if (!keeper"))
        inspectMenu(menu.replace("Container input) {", "Container keeper) {"))
    }

    @Test fun doNotFollowTheOuterFieldThroughAnAnonymousSlot() {
        for (access in listOf("keeper.level()", "Pantry.this.keeper.level()", "this.keeper.level()"))
            inspectMenu(menu.replaceFirst("actor.level()", access))
        inspectMenu(menu.replace("new Slot(input, 1, 2, 3) {", "new Slot(input, 1, 2, 3) { Player keeper;")
            .replaceFirst("actor.level()", "keeper.level()"))
    }

    @Test fun explicitNativeSlotAndMenuParentsAreIndependentObligations() {
        for (bad in listOf(menu.replace("inventory.Slot", "inventory.*"),
            menu.replace("world.inventory.Slot", "world.inventory.Peer"),
            menu.replace("extends AbstractContainerMenu", "extends Parent"),
            menu.replace("new Slot(", "new Alternate("),
            menu.replace("extends AbstractContainerMenu", "extends AbstractContainerMenu implements Branch")))
            inspectMenu(bad)
    }

    @Test fun requireExactPublicMenuAndSlotOverrides() {
        for (bad in listOf(menu.replace("onTake", "other"), menu.replace("public void removed", "public static void removed"),
            menu.replace("void onTake", "boolean onTake"), menu.replace("ItemStack stack", "Object stack"),
            menu.replace("slotsChanged", "forward"), menu.replace("void removed", "void moved"),
            menu.replaceFirst("@Override ", ""), menu.replace("new Slot(input, 1, 2, 3)", "new Slot(input, 1, 2)")))
            inspectMenu(bad)
    }

    @Test fun oneUnresolvedCallOrReferenceStopsTheEntirePlan() {
        for (statement in listOf("peer.level();", "use(actor::level);", "use(() -> actor.level());",
            "Player alias = actor; alias.level();", "actor.level(1);", "((Player) other).level();"))
            inspectMenu(menu.replaceFirst("if (actor", statement + " if (actor"))
    }

    @Test fun actualOwnerReplacementsInSecondaryRootsBlockBeforeWriting() {
        for (fqn in listOf("net.minecraft.world.entity.player.Player", "net.minecraft.world.inventory.Slot",
            "net.minecraft.world.inventory.AbstractContainerMenu", "net.minecraft.world.Container",
            "net.minecraft.world.item.ItemStack", "net.minecraftforge.common.extensions.IForgePlayer", "example.Override")) {
            val pkg = fqn.substringBeforeLast('.')
            val file = dir.resolve("src/test/java/" + pkg.replace('.', '/') + "/Mask.java")
            val authored = "package " + pkg + "; class " + fqn.substringAfterLast('.') + " {}"
            file.parent.createDirectories()
            file.writeText(authored)
            inspectMenu()
            assertEquals(authored, file.readText())
            file.writeText("package " + pkg + ";")
        }
    }

    @Test fun aForeignSlotLeafIsNotAReplacement() {
        val file = dir.resolve("src/test/java/unrelated/Slot.java")
        file.parent.createDirectories()
        file.writeText("package unrelated; public class Slot {}")
        inspectMenu(expectedChanges = 3)
        assertEquals("package unrelated; public class Slot {}", file.readText())
    }

    @Test fun otherPlayerOwnersAreNotPromotedToTheNativeApi() {
        val other = menu.replace("net.minecraft.world.entity.player.Player", "other.Player")
        inspectMenu(other, 0, false)
    }

    @Test fun thisDoesNotOpenLocalOrArbitraryFieldLookups() {
        val other = menu.replace("extends AbstractContainerMenu", "extends Other")
            .replace("if (actor.level().isClientSide) return;", "")
        inspectMenu(other, 0, false)
    }

    @Test fun exactMenuBindingsPreserveLineEndingsAndSpacing() {
        inspectMenu(menu.replace("\n", "\r\n").replace(".level()", " /* side */ .level()"), 3)
    }

    private val shelves = """
        package example;
        import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
        public abstract class Shelves extends BaseContainerBlockEntity {
            private static class Display {}
        }
    """.trimIndent()

    private val inventory = """
        package example;
        import net.minecraft.world.entity.LivingEntity;
        public abstract class Inventory extends Shelves {
            public record Marker(double position) {}
            private static long read(LivingEntity holder, int delta) {
                return holder.level().getGameTime() + delta;
            }
            static boolean sample(long time, LivingEntity visitor) {
                long start = visitor.level().getGameTime();
                return start == time;
            }
        }
    """.trimIndent()

    private fun checkContainer(
        text: String = inventory, base: String = shelves, changes: Int = 0,
    ) {
        val origin = source("Shelves", base)
        val path = source("Inventory", text).also { it.writeText(text) }
        val before = path.readText()
        val originalParent = origin.readText()
        val analysis = pass.analyze(dir)
        assertEquals(before, path.readText())
        assertEquals(originalParent, origin.readText())
        assertEquals(analysis, pass.apply(dir))
        assertTrue(analysis.errors.isEmpty() && analysis.skipped.isEmpty())
        assertEquals(changes, analysis.changes.size, before)
        if (changes == 0) assertEquals(pass.registeredRuleIds.single(), analysis.refusals.single().ruleId)
        else assertTrue(analysis.refusals.isEmpty(), analysis.refusals.toString())
        val expected = if (changes == 0) before else before.replace(".level()", ".getLevel()")
        assertEquals(expected, path.readText())
        assertEquals(originalParent, origin.readText())
        if (changes > 0) {
            assertTrue(pass.apply(dir).changes.isEmpty())
            assertEquals(expected, path.readText())
        }
    }

    @Test fun staticReadersInSourceContainerCanUseDistinctParameterPositions() {
        checkContainer(changes = 2)
    }

    @Test fun explicitSingleParentIsResolvedByItsSourcePackage() {
        val remote = shelves.replace("package example;", "package storage;")
        val root = dir.resolve("src/main/java/storage").createDirectories()
        root.resolve("Shelves.java").writeText(remote)
        checkContainer(inventory.replace("package example;", "package example; import storage.Shelves;"),
            shelves.replace("Display", "LivingEntity"), 2)
        assertEquals(remote, root.resolve("Shelves.java").readText())
    }

    @Test fun directContainerNameAlsoRequiresItsExactImport() {
        val name = "net.minecraft.world.level.block.entity.BaseContainerBlockEntity"
        val direct = inventory.replace("package example;", "package example; import $name;")
            .replace("extends Shelves", "extends BaseContainerBlockEntity")
        checkContainer(direct, changes = 2)
        checkContainer(direct.replace(name, "other.BaseContainerBlockEntity"))
    }

    @Test fun parentMemberTypeOutranksAChildImport() {
        checkContainer(base = shelves.replace("private static class Display", "protected static class LivingEntity"))
    }

    @Test fun nestedTypesWithUnrelatedNamesAreAllowedButCannotHostTheRead() {
        checkContainer(inventory.replace("static boolean sample", "static class Nested { static boolean sample")
            .replace("return start == time;", "return start == time; }"))
    }

    @Test fun parentMustBeTheUniqueProductionDeclaration() {
        val peer = dir.resolve("src/test/java/example").createDirectories().resolve("Shelves.java")
        peer.writeText(shelves.replace("Display", "LivingEntity"))
        checkContainer()
        assertEquals(shelves.replace("Display", "LivingEntity"), peer.readText())
    }

    @Test fun peerOnlyParentDoesNotAuthorizeMain() {
        val peer = dir.resolve("src/test/java/storage").createDirectories().resolve("Shelves.java")
        peer.writeText(shelves.replace("package example;", "package storage;"))
        checkContainer(inventory.replace("package example;", "package example; import storage.Shelves;"))
    }

    @Test fun containerParentMayNotOpenAnotherTypeScope() {
        for (suffix in listOf(" implements Access", " implements Comparable<Shelves>")) {
            checkContainer(base = shelves.replace("Entity {", "Entity$suffix {"))
            checkContainer(inventory.replace("extends Shelves", "extends Shelves$suffix"))
        }
    }

    @Test fun inheritedContainerIsNotAStringSuffixOrAnOpenGrandparent() {
        checkContainer(base = shelves.replace("extends BaseContainerBlockEntity", "extends MoreShelves"))
        checkContainer(base = shelves.replace("net.minecraft.world.level.block.entity", "similar"))
        checkContainer(base = shelves.replace("extends BaseContainerBlockEntity", "extends BlockEntity"))
    }

    @Test fun rejectWrongPackageAndStaticOrWildcardImports() {
        checkContainer(base = shelves.replace("package example;", "package storage;"))
        checkContainer(base = shelves.replace("package example;", "package example; import static other.A.*;"))
        checkContainer(inventory.replace("package example;", "package example; import other.*;"))
    }

    @Test fun requireEveryReadToUseTheDirectStaticParameter() {
        checkContainer(inventory.replace("static boolean sample", "boolean sample"))
        checkContainer(inventory.replace("long start = visitor.", "LivingEntity copy = visitor; long start = copy."))
        checkContainer(inventory.replace("LivingEntity visitor", "LivingEntity... visitor"))
    }

    @Test fun containerReaderMayNotAuthorizeADelayedAccessOrUnprovedSibling() {
        for (added in listOf("use(holder::level);", "use(() -> holder.level());", "other.level();", "holder.level(0);")) {
            checkContainer(inventory.replace("return holder.", "$added return holder."))
        }
    }

    @Test fun aStaticReaderDoesNotCertifyAParentGenericOrTransform() {
        checkContainer(base = shelves.replace("class Shelves", "class Shelves<T>"))
        checkContainer(base = shelves.replace("public abstract", "@Extension public abstract"))
        checkContainer(inventory.replace("static boolean sample", "static <K> boolean sample"))
    }

    @Test fun replacedNativeContainerOrInterfacePreventsPublication() {
        val root = dir.resolve("src/test/java/net/minecraft/world").createDirectories()
        for (type in listOf("Nameable", "Clearable", "MenuProvider", "Container")) {
            root.resolve("Alternate.java").writeText("package net.minecraft.world; interface $type {}")
            checkContainer()
        }
    }

    @Test fun unrelatedPeerDeclarationCannotAuthorizeAnOverride() {
        val peer = dir.resolve("src/test/java/other").createDirectories().resolve("Family.java")
        peer.writeText("package other; class Family extends Unknown { Object getLevel() { return null; } }")
        checkContainer()
    }

    @Test fun staticContainerKeepsLineEndingsCommentsAndOrder() {
        checkContainer(inventory.replace("\n", "\r\n").replace(".level()", " /* direct */ .level()"), changes = 2)
    }

    private val beacon = """
        package example;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.Level;
        public abstract class Beacon extends Entity {
            protected Beacon(EntityType<?> type, Level world) { super(type, world); }
            @Override public void tick() {
                super.tick();
                if (level().isClientSide) return;
                recordTick(level().getGameTime());
            }
            abstract void recordTick(long tick);
        }
    """.trimIndent()

    private val beaconReader = """
        package example;
        import signals.Beacon;
        public final class Monitor {
            public static long read(Beacon beacon) {
                return beacon.level().getGameTime();
            }
        }
    """.trimIndent()

    private fun checkChild(
        path: Path, text: String, expected: Int = 0, hold: Boolean = false,
    ) {
        path.writeText(text)
        val analysis = pass.analyze(dir)
        assertEquals(text, path.readText())
        assertEquals(analysis, pass.apply(dir))
        assertTrue(analysis.errors.isEmpty() && analysis.skipped.isEmpty())
        assertEquals(expected, analysis.changes.size, text)
        if (hold) assertEquals(pass.registeredRuleIds.single(), analysis.refusals.single().ruleId)
        else assertTrue(analysis.refusals.isEmpty(), analysis.refusals.toString())
        val goal = if (expected == 0) text else text.replace("level()", "getLevel()")
        assertEquals(goal, path.readText())
        if (expected > 0) {
            assertTrue(pass.apply(dir).changes.isEmpty())
            assertEquals(goal, path.readText())
        }
    }

    private val signal = """
        package signals;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.Level;
        public abstract class Beacon extends Entity {
            protected Beacon(EntityType<?> type, Level world) { super(type, world); }
        }
    """.trimIndent()

    private fun installSignal(
        text: String = signal, root: String = "src/main/java",
    ) = dir.resolve(root).resolve("signals").createDirectories().resolve("Beacon.java").also { it.writeText(text) }

    @Test fun implicitEntityReadsKeepTheirOwnOrderAndSourceColumns() {
        val original = beacon.replace("\n", "\r\n").replace("if (level()", "if (/* check */ level()")
        checkChild(source("Beacon", original), original, 2)
    }

    @Test fun supportExplicitAndImplicitThisInOneMethod() {
        val text = beacon.replace("recordTick(level()", "recordTick(this.level()")
        checkChild(source("Beacon", text), text, 2)
    }

    @Test fun directParameterMayFollowAnotherArgument() {
        val owner = installSignal()
        val text = beaconReader.replace("read(Beacon", "read(int slot, Beacon")
        checkChild(source("Monitor", text), text, 1)
        assertEquals(signal, owner.readText())
    }

    @Test fun exactImportOutranksUnrelatedPackageOnDemand() {
        installSignal()
        val text = beaconReader.replace("import signals.Beacon;", "import signals.Beacon; import java.util.*;")
        checkChild(source("Monitor", text), text, 1)
    }

    @Test fun childWitnessIncludesNestedNegativeRootsButOnlyWritesMain() {
        installSignal()
        val peer = witnessedPeer()
        val initial = peer.readText()
        checkChild(source("Monitor", beaconReader), beaconReader, 1)
        assertEquals(initial, peer.readText())
    }

    @Test fun explicitDescendantGetterOrLegacyOverrideCancelsAllChildReads() {
        installSignal()
        val other = witnessedPeer(pkg = "signals")
        for (slot in listOf("level", "getLevel", "m_9236_")) {
            other.writeText("package signals; abstract class Sibling extends Beacon { Object $slot() { return null; } }")
            checkChild(source("Monitor", beaconReader), beaconReader, hold = true)
        }
    }

    @Test fun declarationOfTheOriginalGetterIsNotAnInheritedEntityRead() {
        val text = beacon.replace("@Override", "public Level level() { return null; } @Override")
        checkChild(source("Beacon", text), text)
        installSignal(signal.replace("extends Entity {", "extends Entity { public Level level() { return null; }"))
        checkChild(source("Monitor", beaconReader), beaconReader)
    }

    @Test fun declarationOfTheTargetGetterPreventsRebinding() {
        val text = beacon.replace("@Override", "public Level getLevel() { return null; } @Override")
        checkChild(source("Beacon", text), text, hold = true)
    }

    @Test fun namedParameterRequiresActualProductionEvidence() {
        val p = source("Monitor", beaconReader)
        checkChild(p, beaconReader)
        installSignal(root = "src/test/java")
        checkChild(p, beaconReader)
    }

    @Test fun wrongPackageForeignParentAndDuplicatePeerCannotSupplyTheChildType() {
        val owner = installSignal()
        val p = source("Monitor", beaconReader)
        owner.writeText(signal.replace("package signals;", "package other;"))
        checkChild(p, beaconReader)
        owner.writeText(signal.replace("net.minecraft.world.entity.Entity;", "other.Entity;"))
        checkChild(p, beaconReader)
        owner.writeText(signal)
        installSignal(root = "src/test/java")
        checkChild(p, beaconReader, hold = true)
    }

    @Test fun doNotTreatAParameterAsAnInheritedOrLocallyShadowedType() {
        installSignal()
        val p = source("Monitor", beaconReader)
        checkChild(p, beaconReader.replace("class Monitor", "class Monitor extends Holder"))
        checkChild(p, beaconReader.replace("class Monitor {", "class Monitor { static class Beacon {}"))
        checkChild(p, beaconReader.replace("static long", "static <Beacon> long"))
        checkChild(p, beaconReader.replace("import signals.Beacon;", "import signals.*;"))
    }

    @Test fun childProofDoesNotFollowAliasesFieldsOrConstructorArguments() {
        installSignal()
        val p = source("Monitor", beaconReader)
        checkChild(p, beaconReader.replace("return beacon.", "Beacon copy = beacon; return copy."))
        checkChild(p, beaconReader.replace("public static long read(Beacon beacon)",
            "private static Beacon beacon; public static long read()"))
        checkChild(p, beaconReader.replace("public static long read", "Monitor").replace("return beacon.", "beacon."))
    }

    @Test fun noImplicitLookupThroughAnAnonymousObjectOrAStaticMethod() {
        val p = source("Beacon", beacon)
        checkChild(p, beacon.replace("@Override public", "public static"))
        checkChild(p, beacon.replace("@Override", "Object inner = new Object() {")
            .replace("abstract void", "}; abstract void"))
    }

    @Test fun implicitCallsRequireOneKnownDirectParentWithoutOtherTypeSources() {
        val p = source("Beacon", beacon)
        checkChild(p, beacon.replace("extends Entity", "extends Unchecked"))
        checkChild(p, beacon.replace("extends Entity", "extends Entity implements Runnable"))
        checkChild(p, beacon.replace("public abstract", "@Wrapper public abstract"))
        checkChild(p, beacon.replace("package example;", "package example; import static another.Helpers.*;"))
    }

    @Test fun directAndDeferredAccessCannotBePartiallyPublished() {
        val p = source("Beacon", beacon)
        for (statement in listOf("consume(this::level);", "consume(() -> level());", "consume(unknown.level());")) {
            checkChild(p, beacon.replace("super.tick();", "super.tick(); $statement"), hold = true)
        }
    }

    @Test fun identicalReceiverTextDoesNotEqualIdenticalDeclaration() {
        installSignal()
        val mixed = beaconReader.replace("public static long",
            "static long sample(Other beacon) { return beacon.level().getGameTime(); } public static long")
        checkChild(source("Monitor", mixed), mixed, hold = true)
    }

    private val notifyMenu = """
        package example;
        import net.minecraft.world.*;
        import net.minecraft.world.entity.player.*;
        import net.minecraft.world.inventory.*;
        public abstract class NoticeBoard extends AbstractContainerMenu {
            private final Player observer;
            public NoticeBoard(Player player) {
                super(null, 5);
                observer = player;
            }
            @Override public void slotsChanged(Container container) {
                if (observer.level().isClientSide) return;
                super.slotsChanged(container);
            }
            @Override public void broadcastChanges() {
                if (!observer.level().isClientSide) super.broadcastChanges();
            }
            @Override public void removed(Player visitor) {
                if (!visitor.level().isClientSide) super.removed(visitor);
            }
        }
    """.trimIndent()

    private fun checkNotify(text: String, changes: Int = 0, hold: Boolean = false) {
        checkChild(source("NoticeBoard", text), text, changes, hold)
    }

    @Test fun nativeMenuPackagesSupplyDirectFieldAndParameterBindings() {
        checkNotify(notifyMenu.replace("\n", "\r\n").replace(".level()", " /* side */ .level()"), 3)
    }

    @Test fun menuPackageProofCanCoexistWithExplicitParentAndContainer() {
        checkNotify(notifyMenu.replace("inventory.*", "inventory.AbstractContainerMenu")
            .replace("world.*", "world.Container"), 3)
    }

    @Test fun broadcastWithExplicitImportsUsesTheSameFieldObligation() {
        checkNotify(notifyMenu.replace("inventory.*", "inventory.AbstractContainerMenu")
            .replace("world.*", "world.Container").replace("player.*", "player.Player"), 3)
    }

    @Test fun onDemandProjectPackagesMustBeWitnessedInTheMainRoot() {
        val input = notifyMenu.replace("package example;", "package example;\nimport widgets.*;")
        checkNotify(input)
        val test = dir.resolve("src/test/java/widgets").createDirectories().resolve("Panel.java")
        test.writeText("package widgets; class Panel {}")
        checkNotify(input)
        val tile = dir.resolve("src/main/java/widgets").createDirectories().resolve("Tile.java")
        tile.writeText("package widgets; class Tile {}")
        checkNotify(input, 3)
        assertEquals("package widgets; class Panel {}", test.readText())
        assertEquals("package widgets; class Tile {}", tile.readText())
    }

    @Test fun evenAnAuxiliaryPackageTypeCanInvalidateTheImportProof() {
        val input = notifyMenu.replace("package example;", "package example;\nimport parts.*;")
        dir.resolve("src/main/java/parts").createDirectories().resolve("Index.java")
            .writeText("package parts; class Index {}")
        val test = dir.resolve("src/test/java/parts").createDirectories().resolve("Peer.java")
        for (name in listOf("Player", "AbstractContainerMenu", "Override", "Container")) {
            val shadow = "package parts; class " + name + " {}"
            test.writeText(shadow)
            checkNotify(input)
            assertEquals(shadow, test.readText())
        }
    }

    @Test fun aSamePackageDeclarationOutranksAnOnDemandPlayer() {
        val peer = source("Player", "package example; class Player {}")
        checkNotify(notifyMenu)
        assertEquals("package example; class Player {}", peer.readText())
    }

    @Test fun aForeignSingleImportDoesNotResolveToTheOnDemandNativeType() {
        for (other in listOf("Player", "AbstractContainerMenu", "Override")) {
            checkNotify(notifyMenu.replace("package example;", "package example; import lib." + other + ";"))
        }
    }

    @Test fun menuMemberDeclarationsAndTypeVariablesAreNotStarImports() {
        checkNotify(notifyMenu.replace("private final", "static class Player {} private final"))
        checkNotify(notifyMenu.replace("class NoticeBoard", "class NoticeBoard<Player>"))
        checkNotify(notifyMenu.replace("class NoticeBoard", "class NoticeBoard<Container>"))
    }

    @Test fun unresolvedParentsMixinsAndStaticImportsCannotSupplyTheMenu() {
        checkNotify(notifyMenu.replace("extends AbstractContainerMenu", "extends UnverifiedMenu"))
        checkNotify(notifyMenu.replace("extends AbstractContainerMenu", "extends AbstractContainerMenu implements Other"))
        checkNotify(notifyMenu.replace("package example;", "package example; import static lib.Unverified.*;"))
        checkNotify(notifyMenu.replace("public abstract", "@Generated public abstract"))
        checkNotify(notifyMenu.replace("import net.minecraft.world.entity.player.*;", ""))
    }

    @Test fun anAuxiliaryWorldAccessorStillBlocksPublication() {
        val witness = witnessedPeer()
        val replacement = "package aux; class Other { Object getLevel() { return null; } }"
        witness.writeText(replacement)
        checkNotify(notifyMenu, hold = true)
        assertEquals(replacement, witness.readText())
    }

    @Test fun theDirectFieldIsRequiredToBePrivateFinalAndUnannotated() {
        for (bad in listOf("private", "public final", "@Label private final", "final"))
            checkNotify(notifyMenu.replace("private final", bad), hold = true)
    }

    @Test fun broadcastRequiresAnExactVoidNoArgumentMethod() {
        for (bad in listOf("int broadcastChanges()", "void broadcastChanges(int extra)", "void notifyAllSlots()"))
            checkNotify(notifyMenu.replace("void broadcastChanges()", bad), hold = true)
        checkNotify(notifyMenu.replace("@Override public void broadcastChanges", "public void broadcastChanges"),
            hold = true)
    }

    @Test fun unknownContainerAndCallbackSignaturesStopTheWholeMenu() {
        checkNotify(notifyMenu.replace("world.*", "world.InteractionResult"), hold = true)
        checkNotify(notifyMenu.replace("slotsChanged(Container", "slotsChanged(ItemStack"), hold = true)
        checkNotify(notifyMenu.replace("removed(Player", "removed(Entity"), hold = true)
    }

    @Test fun directMenuOwnershipDoesNotProveAnAnonymousSlotBinding() {
        val input = notifyMenu.replace("observer = player;", """
            observer = player;
            addSlot(new Slot(null, 0, 1, 2) {
                @Override public boolean mayPickup(Player viewer) { return viewer.level().isClientSide; }
            });
        """.trimIndent())
        checkNotify(input, hold = true)
    }

    @Test fun aDeferredReadPreventsAnyOfTheImmediateOnDemandChanges() {
        for (statement in listOf("consume(() -> observer.level());", "consume(observer::level);",
            "consume(other.level());", "consume(observer.level(1));"))
            checkNotify(notifyMenu.replace("super.slotsChanged", statement + " super.slotsChanged"), hold = true)
    }

    @Test fun receiverNameCollisionsDoNotEscapeTheOrdinaryLexicalChecks() {
        checkNotify(notifyMenu.replace("slotsChanged(Container container)", "slotsChanged(Container observer)"),
            hold = true)
        checkNotify(notifyMenu.replace("!observer.level()", "!(observer).level()"), hold = true)
        checkNotify(notifyMenu.replace("visitor.level()", "observerCopy.level()"), hold = true)
    }

    private val beaconRenderer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.EntityRenderer;
        import net.minecraft.client.renderer.entity.EntityRendererProvider;
        import signals.Beacon;
        public abstract class Lamp extends EntityRenderer<Beacon> {
            protected Lamp(EntityRendererProvider.Context context) { super(context); }
            @Override
            public void render(Beacon beam, float yaw, float time, PoseStack pose, MultiBufferSource buffers, int light) {
                if (beam.level().isClientSide) return;
                super.render(beam, yaw, time, pose, buffers, light);
            }
        }
    """.trimIndent()

    private fun checkRenderer(text: String = beaconRenderer, count: Int = 0, hold: Boolean = false) {
        checkChild(source("Lamp", text), text, count, hold)
    }

    @Test fun directRendererParameterRestoresOnlyTheGetterName() {
        val witness = installSignal()
        checkRenderer(count = 1)
        assertEquals(signal, witness.readText())
    }

    @Test fun renderArgumentEvaluationOrderIsNotRebuilt() {
        installSignal()
        val text = beaconRenderer.replace("@Override", """
            abstract void display(int a, net.minecraft.world.level.Level b, int c);
            @Override
        """.trimIndent()).replace("if (beam.level().isClientSide) return;",
            "display(light++, beam./* read */level(), beam.getId());")
        checkRenderer(text, 1)
    }

    @Test fun repeatedReadsOnTheRealFirstParameterStayDistinct() {
        installSignal()
        val text = beaconRenderer.replace("render(Beacon", "render(final Beacon")
            .replace("beam.level().isClientSide", "beam.level().isClientSide && beam.level().getGameTime() > 2")
            .replace("beam", "target").replace("\n", "\r\n")
        checkRenderer(text, 2)
    }

    @Test fun fullyQualifiedOverrideMarkerAndUnrelatedPeerAreSafe() {
        installSignal()
        witnessedPeer(pkg = "side").writeText("package side; class Beacon { int tint() { return 1; } }")
        checkRenderer(beaconRenderer.replace("@Override", "@java.lang.Override"), 1)
    }

    @Test fun aRendererDoesNotProveItsOtherMethods() {
        installSignal()
        checkRenderer(beaconRenderer.replace("@Override", "").replace("void render(", "void observe("))
    }

    @Test fun rendererOwnerRequiresAnExactGenericArgument() {
        installSignal()
        for (parent in listOf("EntityRenderer", "EntityRenderer<Other>", "EntityRenderer<signals.Beacon>")) {
            checkRenderer(beaconRenderer.replace("EntityRenderer<Beacon>", parent))
        }
    }

    @Test fun arbitraryParentDoesNotExtendTheLexicalScopeList() {
        installSignal()
        checkRenderer(beaconRenderer.replace("entity.EntityRenderer;", "entity.unrelated.EntityRenderer;"))
    }

    @Test fun requireTheEntireRenderSignatureAndKnownImports() {
        installSignal()
        for ((before, after) in listOf(
            "float time" to "double time",
            "int light" to "long light",
            "MultiBufferSource buffers" to "Object buffers",
            "renderer.MultiBufferSource;" to "renderer.*;",
            "vertex.PoseStack;" to "draw.PoseStack;",
            "public void render" to "public static void render",
            "@Override" to "@Stamp",
            "@Override" to "",
        )) checkRenderer(beaconRenderer.replace(before, after))
    }

    @Test fun rendererDoesNotClaimALocalBindingOfTheSameType() {
        installSignal()
        val text = beaconRenderer.replace("if (beam.", "Beacon other = beam; if (other.")
        checkRenderer(text)
    }

    @Test fun aProjectLevelDeclarationIsNotTheSdkGetter() {
        installSignal(signal.dropLast(1) + " public abstract Level level(); }")
        checkRenderer()
    }

    @Test fun noCrossingMemberOrGenericShadowsInTheRenderer() {
        installSignal()
        checkRenderer(beaconRenderer.dropLast(1) + " static class Beacon {} }")
        checkRenderer(beaconRenderer.replace("class Lamp", "class Lamp<Beacon>"))
    }

    @Test fun mixedLambdaOrReferencePreventsPartialRenaming() {
        installSignal()
        for (deferred in listOf(
            "Runnable task = () -> beam.level();",
            "java.util.function.Supplier<?> task = beam::level;",
        )) checkRenderer(beaconRenderer.replace("super.render(", "$deferred super.render("), hold = true)
    }

    @Test fun missingRendererChildWitnessCannotBeRecoveredFromSpelling() {
        checkRenderer()
    }

    @Test fun childWitnessInPeerRootIsNotAnEditableMainDefinition() {
        installSignal(root = "src/test/java")
        checkRenderer()
    }

    @Test fun rendererChildSubtypesStillProtectBothGetterNames() {
        installSignal()
        val peer = witnessedPeer(pkg = "signals")
        for (slot in listOf("level", "getLevel", "m_9236_")) {
            peer.writeText("package signals; abstract class Another extends Beacon { Object $slot() { return null; } }")
            checkRenderer(hold = true)
        }
    }

    @Test fun samePackageOverrideAnnotationInvalidatesTheMarker() {
        installSignal()
        source("Override", "package example; @interface Override {}")
        checkRenderer(hold = true)
    }

    @Test fun projectOwnedEntityRendererBlocksTheWholePlan() {
        installSignal()
        val peer = witnessedPeer(pkg = "net.minecraft.client.renderer.entity")
        peer.writeText("package net.minecraft.client.renderer.entity; abstract class EntityRenderer<T> {}")
        checkRenderer(hold = true)
    }

    @Test fun unrelatedConcreteWorldSlotRetainsTheClosedGraphRestriction() {
        installSignal()
        source("Other", "package example; class Other { int level() { return 1; } }")
        checkRenderer(hold = true)
    }

    @Test fun actualChildTargetGetterCannotInterceptTheReplacement() {
        installSignal(signal.dropLast(1) + " public abstract Level getLevel(); }")
        checkRenderer(hold = true)
    }

    private val bagRead = """
        package example;
        import net.minecraft.world.entity.player.Inventory;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        public abstract class Pantry extends AbstractContainerMenu {
            protected Pantry(int id) { super(null, id); }
            private static Object current(final Inventory input) {
                return input.player.level();
            }
        }
    """.trimIndent()

    private val rewardRead = """
        package example;
        import net.minecraft.world.entity.player.Player;
        import net.minecraftforge.items.IItemHandler;
        import net.minecraftforge.items.SlotItemHandler;
        import net.minecraft.world.item.ItemStack;
        public abstract class Pantry extends SlotItemHandler {
            private final Player actor;
            protected Pantry(IItemHandler bag, Player owner) {
                super(bag, 0, 1, 2);
                actor = owner;
            }
            @Override protected void checkTakeAchievements(ItemStack given) {
                Object first = this.actor.level();
                if (given != null) first = this.actor.level();
            }
        }
    """.trimIndent()

    private fun unchangedMember(input: String) = inspectMenu(input, expectedChanges = 0, refused = false)

    @Test fun nativeInventoryPlayerFieldSelectsThePlayerGetter() = inspectMenu(bagRead, 1)

    @Test fun receiverTriviaAndLineEndingsSurvive() = inspectMenu(
        bagRead.replace("input.player", "input /* source */ . player").replace("\n", "\r\n"), 1
    )

    @Test fun anIndependentBlockGetterIsNotAnEntityReceiver() = inspectMenu(
        bagRead.replace("private static Object", "Object location(net.minecraft.world.level.block.entity.BlockEntity tile) " +
                "{ return tile.getLevel(); }\n    private static Object"), 1
    )

    @Test fun fieldOfAnAliasedInventoryIsNotAPrimaryBinding() = unchangedMember(
        bagRead.replace("return input", "Inventory alias = input; return alias")
    )

    @Test fun mutableInventoryParametersStayClosed() = unchangedMember(
        bagRead.replace("final Inventory", "Inventory")
    )

    @Test fun inheritedInventoryMemberCanHideTheNativeField() = unchangedMember(
        bagRead.replace("final Inventory", "final Storage") +
            "\nclass Storage extends Inventory {\n" +
            "    Storage(net.minecraft.world.entity.player.Player owner) { super(owner); }\n" +
            "    Actor player; static class Actor { int level() { return 5; } }\n}"
    )

    @Test fun shadowedInventoryCanDesignateAnUnrelatedActor() = unchangedMember(
        bagRead.replace("    protected Pantry", """
                static class Inventory { Actor player; }
                static class Actor { int level() { return 7; } }
                protected Pantry
        """.trimIndent())
    )

    @Test fun arbitraryFactoryCannotStandInForTheInventoryParameter() = unchangedMember(
        bagRead.replace("return input.player", "return pick(input).player")
            .replace("    protected Pantry", "    static Inventory pick(Inventory x) { return x; }\n    protected Pantry")
    )

    @Test fun unrelatedParentIsNotAProofOfTheInventoryType() = unchangedMember(
        bagRead.replace("extends AbstractContainerMenu", "extends LocalMenu") +
            "\nabstract class LocalMenu extends AbstractContainerMenu {\n" +
            "    LocalMenu(Object ignored, int id) { super(null, id); }\n}"
    )

    @Test fun noPartialMenuEditBesideAnUnverifiedRead() = unchangedMember(
        bagRead.replace("return input.player.level();", "return new Object[]{input.player.level(), (input).player.level()};")
    )

    @Test fun explicitSlotPlayerKeepsBothReads() = inspectMenu(rewardRead, 2)

    @Test fun callbackParameterSharingTheFieldNameDoesNotChangeThisLookup() = inspectMenu(
        rewardRead.replace("ItemStack given", "ItemStack actor").replace("given != null", "actor != null"), 2
    )

    @Test fun directVanillaSlotHasTheSameFieldProof() = inspectMenu(
        rewardRead.replace("net.minecraftforge.items.SlotItemHandler", "net.minecraft.world.inventory.Slot")
            .replace("IItemHandler bag", "net.minecraft.world.Container bag")
            .replace("extends SlotItemHandler", "extends Slot"), 2
    )

    @Test fun isolatedDefaultParameterAnnotationDoesNotRewriteTheDeclaration() = inspectMenu(
        rewardRead.replace("public abstract class", "import javax.annotation.ParametersAreNonnullByDefault;\n" +
            "@ParametersAreNonnullByDefault\npublic abstract class"), 2
    )

    @Test fun anImplicitSlotReferenceIsNotAnExplicitThisField() = unchangedMember(
        rewardRead.replace("this.actor", "actor")
    )

    @Test fun aReassignableSlotFieldStaysClosed() = unchangedMember(
        rewardRead.replace("private final Player", "private Player")
    )

    @Test fun aNonPrivateFieldStaysClosed() = unchangedMember(
        rewardRead.replace("private final Player", "protected final Player")
    )

    @Test fun onlyTheExactProtectedSlotCallbackIsAdmitted() = unchangedMember(
        rewardRead.replace("@Override protected void checkTakeAchievements", "protected void inspect")
    )

    @Test fun noSlotEditWhenADifferentHandlerTypeIsImported() = unchangedMember(
        rewardRead.replace("net.minecraftforge.items.SlotItemHandler", "other.SlotItemHandler")
    )

    @Test fun noTranslationInsideDeferredSlotCode() = unchangedMember(
        rewardRead.replace("Object first = this.actor.level();",
            "Object first = (java.util.function.Supplier<Object>) () -> this.actor.level();")
    )

    @Test fun slotMethodReferenceKeepsTheWholeUnitUnmodified() = unchangedMember(
        rewardRead.replace("Object first = this.actor.level();",
            "Object first = (java.util.function.Supplier<Object>) this.actor::level;")
    )

    @Test fun extraInterfacesCanContributeTheirOwnPlayerType() = unchangedMember(
        rewardRead.replace("extends SlotItemHandler", "extends SlotItemHandler implements java.io.Serializable")
    )

    @Test fun projectInventoryDeclarationBlocksTheCompleteRead() {
        val peer = dir.resolve("src/test/java/net/minecraft/world/entity/player/Inventory.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraft.world.entity.player; class Inventory {}")
        inspectMenu(bagRead, 0, refused = true)
    }

    @Test fun projectCallbackOwnerBlocksTheCompleteRead() {
        val peer = dir.resolve("src/test/java/net/minecraftforge/items/SlotItemHandler.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraftforge.items; class SlotItemHandler {}")
        inspectMenu(rewardRead, 0, refused = true)
    }

    @Test fun independentWorldAccessorDeclarationPreservesTheClosedDispatchCheck() {
        source("Read", "package example; class Read { Object getLevel() { return null; } }")
        inspectMenu(bagRead, 0, refused = true)
    }

    @Test fun auxiliaryDeclarationsDoNotAuthorizeNestedProjectMemberLookups() {
        witnessedPeer()
        unchangedMember(bagRead)
    }

    private val staticLocator = """
        package example;
        import net.minecraft.world.level.Level;
        public class Locator {
            public static Level getLevel() { return null; }
        }
    """.trimIndent()

    private val scaleEntries = """
        package example;
        public class Scale {
            interface Metric { int grade(); }
            private static class Steps implements Metric {
                public int getLevel() { return 8; }
                @Override public int grade() { return getLevel(); }
            }
        }
    """.trimIndent()

    private val modelObserver = """
        package example;
        import net.minecraft.client.model.PlayerModel;
        import net.minecraft.client.model.AgeableListModel;
        import net.minecraft.world.entity.LivingEntity;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.Shadow;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        @Mixin(PlayerModel.class)
        public abstract class Observer<T extends LivingEntity> extends AgeableListModel<T> {
            @Inject(method = "setupAnim*", at = @At("RETURN"))
            private void track(T actor, float a, float b, float c, float d, float e, CallbackInfo result) {}
        }
    """.trimIndent()

    private fun besideMenu(peer: String, text: String, accepted: Boolean) {
        val file = source(peer, text)
        val original = file.readText()
        inspectMenu(bagRead, if (accepted) 1 else 0)
        assertEquals(original, file.readText())
    }

    @Test fun aStaticGetterDoesNotOverrideTheWorldSlot() {
        besideMenu("Locator", staticLocator, true)
        besideMenu("Locator", staticLocator.replace("Level getLevel", "Object getLevel"), true)
    }

    @Test fun aMemberClassWithAnIntResultCannotProvideTheWorldGetter() =
        besideMenu("Scale", scaleEntries, true)

    @Test fun modelInjectionSelectsASeparateClassEvenForOverloads() {
        besideMenu("Observer", modelObserver, true)
        besideMenu("Observer", modelObserver.replace("PlayerModel", "HumanoidModel"), true)
    }

    @Test fun aPrivateShadowFieldDoesNotSelectAVirtualAccessor() =
        besideMenu("Observer", modelObserver.replace("@Inject", "@Shadow private boolean slim; @Inject"), true)

    @Test fun unrelatedDeclarationsRemainInTheirOwnUnits() {
        val staticPeer = source("Locator", staticLocator)
        val member = source("Scale", scaleEntries)
        besideMenu("Observer", modelObserver, true)
        assertEquals(staticLocator, staticPeer.readText())
        assertEquals(scaleEntries, member.readText())
    }

    @Test fun thisNeverAuthorizesAnOrdinaryInstanceGetter() =
        besideMenu("Locator", staticLocator.replace("public static", "public"), false)

    @Test fun anUnresolvedSuperclassCannotBorrowTheStaticProof() =
        besideMenu("Locator", staticLocator.replace("class Locator", "class Locator extends Parent"), false)

    @Test fun anAnnotatedOrInjectedHolderStillNeedsItsOwnProof() {
        besideMenu("Locator", staticLocator.replace("public static", "@Renamed public static"), false)
        besideMenu("Locator", staticLocator.replace("public class", "@Mixin(Object.class) public class"), false)
    }

    @Test fun aMemberClassRequiresBothIsolationAndAPrimitiveSlot() {
        for (bad in listOf(
            scaleEntries.replace("private static", "private"),
            scaleEntries.replace("int getLevel", "Integer getLevel"),
            scaleEntries.replace("Steps implements", "Steps extends Base implements"),
            scaleEntries.replace("int getLevel", "int level"),
        )) besideMenu("Scale", bad, false)
    }

    @Test fun theModelTargetMustBeOneExactClassLiteral() {
        for (bad in listOf(
            modelObserver.replace("PlayerModel.class", "LivingEntity.class"),
            modelObserver.replace("PlayerModel.class", "{PlayerModel.class, LivingEntity.class}"),
            modelObserver.replace("PlayerModel.class", "targets = \"some.Model\""),
            modelObserver.replace("net.minecraft.client.model.PlayerModel;", "other.PlayerModel;"),
            modelObserver.replace("org.spongepowered.asm.mixin.Mixin;", "other.Mixin;"),
        )) besideMenu("Observer", bad, false)
    }

    @Test fun aQuantifierDoesNotAuthorizeAnArbitraryMethodSelector() {
        for (name in listOf("getLevel*", "level*", "m_9236_*", "*", "other*", "setupAnim**", "@custom*"))
            besideMenu("Observer", modelObserver.replace("setupAnim*", name), false)
    }

    @Test fun anArrayOrRemappingOptionStaysClosed() {
        besideMenu("Observer", modelObserver.replace("\"setupAnim*\"", "{\"setupAnim*\"}"), false)
        besideMenu("Observer", modelObserver.replace("@Inject(", "@Inject(remap = false, "), false)
    }

    @Test fun anAliasedShadowIsNotAnOrdinaryMarker() =
        besideMenu("Observer", modelObserver.replace("@Inject",
            "@Shadow(aliases = \"getLevel\") private boolean slim; @Inject"), false)

    @Test fun aReceiverInTheHookCannotInheritTheModelOnlyProof() =
        besideMenu("Observer", modelObserver.replace("result) {}", "result) { actor.level(); }"), false)

    @Test fun aMaskedModelInAnotherSourceSetRejectsTheGraph() {
        val file = dir.resolve("src/test/java/net/minecraft/client/model/Other.java")
        file.parent.createDirectories()
        file.writeText("package net.minecraft.client.model; class PlayerModel {}")
        besideMenu("Observer", modelObserver, false)
        assertEquals("package net.minecraft.client.model; class PlayerModel {}", file.readText())
    }

    @Test fun inheritedTypesAndPartialBindingsDoNotSupplyAModel() {
        besideMenu("Observer", modelObserver.replace("extends AgeableListModel<T>", "extends Local<T>"), false)
        besideMenu("Observer", modelObserver.replace("Observer<T extends", "Observer<Mixin, T extends"), false)
        besideMenu("Observer", modelObserver.replace("CallbackInfo result", "Object result"), false)
    }

    @Test fun aSecondConflictingDeclarationStillRejectsTheWholePlan() {
        source("Locator", staticLocator)
        source("Scale", scaleEntries)
        source("Collision", "package example; class Collision { Object getLevel() { return null; } }")
        besideMenu("Observer", modelObserver, false)
    }

    @Test fun nestedGraphsDoNotInheritTheConventionalHolderException() {
        val peer = witnessedPeer()
        val main = source("Reader", plainParameter)
        val other = source("Locator", staticLocator)
        heldNested(main, peer, other)
    }

    private val argumentFrame = "package example; public class Frame {}"
    private val argumentClass = """
        package example;
        import net.minecraft.world.entity.player.Player;
        public class Survey extends Frame {
            public Object sample(Player who) { return who.level(); }
        }
    """.trimIndent()

    private fun inspectArgument(
        body: String = argumentClass,
        frame: String? = argumentFrame,
        target: String = body,
        refusals: Int = if (body == target) 1 else 0,
    ) {
        val base = frame?.let { source("Frame", it) }
        val file = source("Survey", body)
        val original = file.readText()
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(refusals, dry.refusals.size, dry.toString())
        val count = if (body == target) 0 else body.split(".level(").size - 1
        assertEquals(count, dry.changes.size, dry.toString())
        assertEquals(original, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(target, file.readText())
        if (base != null) assertEquals(frame, base.readText())
        if (count > 0) assertTrue(pass.analyze(dir).changes.isEmpty())
    }

    private fun inheritedServer() = argumentClass
        .replace("net.minecraft.world.entity.player.Player", "net.minecraft.server.level.ServerPlayer")
        .replace("sample(Player", "sample(ServerPlayer")

    @Test fun inheritedDirectPlayerUsesTheExplicitSingleImport() =
        inspectArgument(target = argumentClass.replace("who.level()", "who.getLevel()"))

    @Test fun anAbstractParentMaySupplyOnlyTheMethodContract() {
        val input = argumentClass.replace("public Object sample", "@Override public Object sample")
            .replace("entity.player.Player", "entity.LivingEntity").replace("sample(Player", "sample(LivingEntity")
        val frame = "package example; public abstract class Frame { " +
            "public abstract Object sample(net.minecraft.world.entity.LivingEntity actor); }"
        inspectArgument(input, frame, input.replace("who.level()", "who.getLevel()"))
    }

    @Test fun aSingleImportedProjectParentNeedNotShareTheChildPackage() {
        val path = dir.resolve("src/main/java/shared/Frame.java")
        path.parent.createDirectories()
        val frame = "package shared; public class Frame { protected String who; }"
        path.writeText(frame)
        val input = argumentClass.replace("package example;", "package example; import shared.Frame; import java.util.*;")
        inspectArgument(input, null, input.replace("who.level()", "who.getLevel()"))
        assertEquals(frame, path.readText())
    }

    @Test fun theSlotSelectionStillSeesLevelForAServerParameter() {
        val input = inheritedServer().replace("return who.level();", "return choose(who.level());")
            .replace("public Object sample", "Object choose(net.minecraft.world.level.Level x) { return x; } " +
                "Object choose(net.minecraft.server.level.ServerLevel x) { return null; } public Object sample")
        inspectArgument(input, target = input.replace("who.level()", "(($entity) who).getLevel()"))
    }

    @Test fun directServerArgumentsPreserveEachReadAndAdjacentComment() {
        val input = inheritedServer().replace("return who.level();",
            "if (who.level() == null) return null; return who.level(/* marker */);")
        inspectArgument(input, target = input.replace("who.level(", "(($entity) who).getLevel("))
    }

    @Test fun structurallyIdenticalNamesInTwoMethodsKeepTheirOwnTypes() {
        val input = argumentClass
            .replace("package example;", "package example; import net.minecraft.server.level.ServerPlayer;")
            .replace("public Object sample", "Object another(ServerPlayer who) { return who.level(); } public Object sample")
        inspectArgument(input, target = input.replaceFirst("who.level()", "(($entity) who).getLevel()")
            .replace("who.level()", "who.getLevel()"))
    }

    @Test fun aProjectsNestedPlayerCanHideAnImportInTheChild() =
        inspectArgument(frame = argumentFrame.replace("{}", "{ public static class Player { String level(){return null;} } }"))

    @Test fun anInheritedNetTypeCanHideTheInsertedServerCast() =
        inspectArgument(inheritedServer(), argumentFrame.replace("{}", "{ protected static class net {} }"))

    @Test fun anInheritedMemberTypeIsNotProvedByTheImportedParentSpelling() {
        val path = dir.resolve("src/main/java/shared/Frame.java")
        path.parent.createDirectories()
        path.writeText("package shared; public class Frame { public static class Player {} }")
        inspectArgument(argumentClass.replace("package example;", "package example; import shared.Frame;"), null)
    }

    @Test fun noParentDeclarationMeansNoInheritedLookupEvidence() =
        inspectArgument(frame = null)

    @Test fun anInterfaceCanAlsoSupplyAnInheritedMask() =
        inspectArgument(frame = argumentFrame.replace("Frame {}", "Frame implements Flags {} interface Flags {}"))

    @Test fun aSecondAncestryEdgeIsNotAPureRoot() =
        inspectArgument(frame = argumentFrame.replace("Frame {}", "Frame extends Object {}"))

    @Test fun classOrMethodTypeVariablesAreNotSimpleProofs() {
        inspectArgument(argumentClass.replace("Survey extends", "Survey<T> extends"))
        inspectArgument(argumentClass.replace("public Object sample", "public <T> Object sample"))
        inspectArgument(frame = argumentFrame.replace("Frame {}", "Frame<T> {}"))
    }

    @Test fun anAnnotatedOrEncodedParentStaysClosed() {
        inspectArgument(frame = argumentFrame.replace("public class", "@Deprecated public class"))
        inspectArgument(frame = argumentFrame + " // " + '\\' + "u0061")
    }

    @Test fun neitherLocalAliasesNorDelayedCapturesInheritTheParameterProof() {
        inspectArgument(argumentClass.replace("return who.level();", "Player other = who; return other.level();"))
        inspectArgument(argumentClass.replace("return who.level();",
            "java.util.function.Supplier<Object> fn = () -> who.level(); return fn;"))
    }

    @Test fun mixedDeferredAndDirectUsesAreNotPartiallyRewritten() =
        inspectArgument(argumentClass.replace("return who.level();",
            "java.util.function.Supplier<Object> fn = who::level; return who.level();"))

    @Test fun aSecondAncestorOrOtherReceiverIsNotInferredFromAPositiveRead() {
        inspectArgument(argumentClass.replace("extends Frame", "extends Frame implements java.io.Serializable"))
        inspectArgument(argumentClass.replace("return who.level();",
            "if (who.level() == null) return null; return other().level();"))
    }

    @Test fun aStaticOrQualifiedParentNeedsItsOwnBinding() {
        inspectArgument(argumentClass.replace("public Object sample", "public static Object sample"))
        inspectArgument(argumentClass.replace("extends Frame", "extends example.Frame"))
        inspectArgument(argumentClass.replace("package example;", "package example; import static java.lang.Math.*;"))
    }

    @Test fun testSourceParentsAreNotProductionBases() {
        val path = dir.resolve("src/test/java/example/Frame.java")
        path.parent.createDirectories()
        path.writeText(argumentFrame)
        inspectArgument(frame = null)
    }

    @Test fun aSecondDefinitionInAnotherSourceSetCannotValidateTheParent() {
        val path = dir.resolve("src/test/java/example/Frame.java")
        path.parent.createDirectories()
        path.writeText(argumentFrame)
        inspectArgument()
    }

    @Test fun aPeerCanStillReplaceTheNativePlayer() {
        val path = dir.resolve("src/test/java/net/minecraft/world/entity/player/Actor.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraft.world.entity.player; class Player {}")
        inspectArgument()
    }

    @Test fun virtualGettersInAnotherClassRemainADispatchConflict() {
        source("Edge", "package example; class Edge extends Player { Object getLevel(){return null;} }")
        inspectArgument()
    }

    @Test fun inheritedUserTypesRemainUserTypes() {
        val own = argumentClass.replace("net.minecraft.world.entity.player.Player", "local.Player")
        inspectArgument(own, refusals = 0)
    }

    private val effectCallback = """
        package example;
        import net.minecraft.world.effect.MobEffect;
        import net.minecraft.world.effect.MobEffectCategory;
        import net.minecraft.world.entity.LivingEntity;
        public class Aura extends MobEffect {
            public Aura(MobEffectCategory kind, int color) { super(kind, color); }
            @Override public void applyEffectTick(LivingEntity actor, int ticks) {
                Object at = actor.level();
            }
        }
    """.trimIndent()

    private fun checkEffect(
        text: String = effectCallback, opens: Int = 0, refusals: Int = if (opens == 0) 1 else 0,
    ) = checkNativeCallback("Aura", text, opens, refusals)

    private fun checkNativeCallback(name: String, text: String, opens: Int, refusals: Int) {
        val file = source(name, text)
        val expected = if (opens > 0) text.replace(".level(", ".getLevel(") else text
        val plan = pass.analyze(dir)
        assertEquals(text, file.readText())
        assertTrue(plan.errors.isEmpty() && plan.fallbacks.isEmpty() && plan.skipped.isEmpty(), plan.toString())
        assertEquals(opens, plan.changes.size, plan.toString())
        assertEquals(refusals, plan.refusals.size, plan.toString())
        assertEquals(plan, pass.apply(dir))
        assertEquals(expected, file.readText())
        if (opens > 0) assertTrue(pass.analyze(dir).changes.isEmpty())
    }

    @Test fun effectTickHasAnExplicitLivingParameter() = checkEffect(opens = 1)

    @Test fun effectTickPreservesMultipleSitesAndArgumentOrder() {
        val file = effectCallback.replace("Object at = actor.level();",
            "if (actor.level() != null) sink(read(), actor.level());")
            .replace("@Override", "Object read(){ return null; } void sink(Object a, Object b){} @Override")
        checkEffect(file, 2)
    }

    @Test fun effectTickPreservesReceiverTriviaAndLineEndings() {
        val file = effectCallback.replace("actor.level()", "actor /* receiver */ .level(/* keep */)")
            .replace("\n", "\r\n")
        // source() applies trimIndent(), which would otherwise normalize this CRLF sample.
        val sample = source("Aura", file).also { it.writeText(file) }
        assertEquals(file, sample.readText())
        val plan = pass.analyze(dir)
        assertEquals(file, sample.readText())
        assertTrue(plan.errors.isEmpty() && plan.fallbacks.isEmpty() && plan.skipped.isEmpty(), plan.toString())
        assertEquals(1, plan.changes.size, plan.toString())
        assertEquals(0, plan.refusals.size, plan.toString())
        assertEquals(plan, pass.apply(dir))
        assertEquals(file.replace(".level(", ".getLevel("), sample.readText())
        assertTrue(pass.analyze(dir).changes.isEmpty())
    }

    @Test fun effectTickBindsParameterIdentityNotItsSpelling() {
        val file = effectCallback.replace("actor", "observer").replace("LivingEntity observer", "final LivingEntity observer")
        checkEffect(file, 1)
    }

    @Test fun unrelatedNestedEffectTypesAreNotNativeOwners() {
        checkEffect(effectCallback.replace("@Override", "class Recorder {} @Override"), 1)
    }

    @Test fun onlyTheExactCallbackHasADispatchWitness() {
        checkEffect(effectCallback.replace("applyEffectTick", "event"))
        checkEffect(effectCallback.replace("public void", "public static void"))
        checkEffect(effectCallback.replace("public void", "void"))
        checkEffect(effectCallback.replace("public void", "public <T> void"))
    }

    @Test fun callbackWidthAndArityBothMatter() {
        checkEffect(effectCallback.replace("int ticks", "long ticks"))
        checkEffect(effectCallback.replace("int ticks", "Integer ticks"))
        checkEffect(effectCallback.replace("int ticks", "int... ticks"))
        checkEffect(effectCallback.replace("int ticks", "int ticks, int extra"))
    }

    @Test fun anotherEffectOverloadCannotBorrowTheDispatchWitness() {
        checkEffect(effectCallback.replace("@Override", "void applyEffectTick(Object x) {} @Override"))
    }

    @Test fun noEffectProofForExtraAncestryOrOpenImports() {
        checkEffect(effectCallback.replace("extends MobEffect", "extends MobEffect implements Runnable"))
        checkEffect(effectCallback.replace("package example;", "package example; import java.util.*;"))
        checkEffect(effectCallback.replace("import net.minecraft.world.effect.MobEffect;", "import net.minecraft.world.effect.*;"))
    }

    @Test fun onlyTheDirectFirstParameterIsCoveredByTheEffectProof() {
        checkEffect(effectCallback.replace("Object at = actor.level();",
            "LivingEntity other = actor; Object at = other.level();"))
        checkEffect(effectCallback.replace("LivingEntity actor, int ticks", "int ticks, LivingEntity actor"))
        checkEffect(effectCallback.replace("Object at = actor.level();",
            "java.util.function.Supplier<Object> later = () -> actor.level();"))
    }

    @Test fun anEffectProofCannotMigrateACallFromAnotherMethod() {
        checkEffect(effectCallback.replace("@Override", "Object inspect(LivingEntity x){return x.level();} @Override"))
        checkEffect(effectCallback.replace("@Override",
            "java.util.function.Supplier<Object> defer(LivingEntity x){return x::level;} @Override"))
    }

    @Test fun projectOverrideAnnotationsDoNotProveAnEffectCallback() {
        checkEffect(effectCallback.replace("package example;", "package example; import local.Override;"))
        checkEffect(effectCallback.replace("@Override", "@interface Override {} @Override"))
        checkEffect(effectCallback.replace("@Override ", ""))
        checkEffect(effectCallback.replace("@Override", "@Deprecated @Override"))
    }

    @Test fun peerSourceCanShadowTheOverrideMarker() {
        source("Mask", "package example; @interface Override {}")
        checkEffect()
    }

    @Test fun foreignPeerCannotReplaceTheEffectExtensionInterface() {
        val path = dir.resolve("src/test/java/net/minecraftforge/common/extensions/Shadow.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraftforge.common.extensions; interface IForgeMobEffect {}")
        checkEffect()
    }

    @Test fun foreignPeerCannotReplaceTheNativeEffectClass() {
        val path = dir.resolve("src/test/java/net/minecraft/world/effect/Other.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraft.world.effect; class MobEffect {}")
        checkEffect()
    }

    @Test fun anEffectUserTypeIsNotALivingEntity() {
        checkEffect(effectCallback.replace("net.minecraft.world.entity.LivingEntity", "local.LivingEntity"),
            refusals = 0)
    }

    @Test fun anEffectReadStillRequiresAllVirtualSlotsToBeOwned() {
        source("Observer", "package example; class Observer extends LivingEntity { Object getLevel(){ return null; } }")
        checkEffect()
    }

    @Test fun aParentHidingTheLivingEntityIsNotAStockEffect() {
        val path = dir.resolve("src/main/java/local/MobEffect.java")
        path.parent.createDirectories()
        path.writeText("package local; public class MobEffect { public static class LivingEntity {} }")
        checkEffect(effectCallback.replace("net.minecraft.world.effect.MobEffect;", "local.MobEffect;"))
    }

    private val toolCallback = """
        package example;
        import net.minecraft.world.item.PickaxeItem;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.player.Player;
        public class SurveyTool extends PickaxeItem {
            public SurveyTool() { super(null, 1, 1.0F, null); }
            @Override public boolean onBlockStartBreak(ItemStack tool, BlockPos at, Player user) {
                return available(user.level());
            }
            private boolean available(Object world) { return true; }
        }
    """.trimIndent()

    private val toolStar = toolCallback
        .replace("net.minecraft.world.item.PickaxeItem;", "net.minecraft.world.item.*;")
        .replace("import net.minecraft.world.item.ItemStack;", "")

    private val itemClick = toolStar
        .replace("PickaxeItem", "TieredItem")
        .replace("super(null, 1, 1.0F, null)", "super(null, null)")
        .replace("net.minecraft.core.BlockPos", "net.minecraft.world.entity.Entity")
        .replace("onBlockStartBreak(ItemStack tool, BlockPos at, Player user)",
            "onLeftClickEntity(ItemStack tool, Player user, Entity other)")

    private fun checkTool(
        text: String = toolCallback, opens: Int = 0, refusals: Int = if (opens == 0) 1 else 0,
    ) = checkNativeCallback("SurveyTool", text, opens, refusals)

    @Test fun exactDiggingCallbackKeepsTheBlockStartHook() = checkTool(opens = 1)

    @Test fun controlledItemStarResolvesTheDiggingParentAndStack() = checkTool(toolStar, 1)

    @Test fun exactTieredItemClickKeepsTheEntityParameterAndReturn() = checkTool(itemClick, 1)

    @Test fun diggerParentsAreCheckedThroughTheFullNativeChain() = checkTool(
        toolCallback.replace("PickaxeItem", "DiggerItem")
            .replace("super(null, 1, 1.0F, null)", "super(1.0F, 1.0F, null, null, null)"), 1,
    )

    @Test fun toolPlayerReadsAreNotSharedOrMovedOutOfShortCircuitArms() = checkTool(
        toolCallback.replace("return available", "return user.level() != null && available"), 2,
    )

    @Test fun unrelatedToolCallbackNameCannotProveAnOverride() =
        checkTool(toolCallback.replace("onBlockStartBreak", "manual"))

    @Test fun toolPlayerMustBeInTheCorrectSlot() =
        checkTool(toolCallback.replace("BlockPos at, Player user", "Player user, BlockPos at"))

    @Test fun toolCallbackDoesNotCoverAChangedParameterType() =
        checkTool(itemClick.replace("Entity other", "Entity[] other"))

    @Test fun toolStackMustResolveToTheNativeDeclaration() =
        checkTool(toolCallback.replace("net.minecraft.world.item.ItemStack", "local.ItemStack"))

    @Test fun explicitPeerWinsOverItemStar() =
        checkTool(toolStar.replace("package example;", "package example; import other.PickaxeItem;"))

    @Test fun twoDemandImportsDoNotProveAToolBase() =
        checkTool(toolStar.replace("package example;", "package example; import elsewhere.*;"))

    @Test fun additionalToolInterfaceMayOwnThePlayerName() =
        checkTool(toolCallback.replace("extends PickaxeItem", "extends PickaxeItem implements Reader"))

    @Test fun anOverloadedToolCallbackRemainsUnresolved() =
        checkTool(toolCallback.replace("private boolean available", "void onBlockStartBreak() {} private boolean available"))

    @Test fun playerLocalAliasIsNotTheCallbackSubject() =
        checkTool(toolCallback.replace("return available(user.level())", "Player alias = user; return available(alias.level())"))

    @Test fun toolCallbackRequiresItsMarker() = checkTool(itemClick.replace("@Override ", ""))

    @Test fun toolMarkingCannotComeFromTheSamePackage() {
        source("Override", "package example; @interface Override {}")
        checkTool()
    }

    @Test fun packageLocalItemStackCompetesWithAnItemStar() {
        source("ItemStack", "package example; public class ItemStack {}")
        checkTool(itemClick)
    }

    @Test fun packageLocalToolCanInstallAnInheritedPlayerDespiteAnExplicitPlayerImport() {
        source("PickaxeItem", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.BlockPos;
            public class PickaxeItem {
                public PickaxeItem(Object a, int b, float c, Object d) {}
                public static class Player { public String level() { return "local"; } }
                public boolean onBlockStartBreak(ItemStack tool, BlockPos pos, Player user) { return false; }
            }
        """.trimIndent())
        checkTool(toolStar)
    }

    @Test fun projectPlayerIsNotAnImplicitToolRequirement() {
        val path = dir.resolve("src/main/java/local/Player.java")
        path.parent.createDirectories()
        path.writeText("package local; public class Player { public Object level(){ return null; } }")
        checkTool(toolCallback.replace("net.minecraft.world.entity.player.Player", "local.Player")
            .replace("@Override ", ""), refusals = 0)
    }

    @Test fun ownNestedToolPlayerDoesNotBindToTheImportedOwner() = checkTool(
        toolCallback.replace("@Override ", "")
            .replace("private boolean available", "static class Player { Object level(){return null;} } private boolean available"),
        refusals = 0,
    )

    @Test fun replacingTheForgeToolExtensionBlocksTheProject() {
        val path = dir.resolve("src/test/java/net/minecraftforge/common/extensions/Other.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraftforge.common.extensions; interface IForgeItem {}")
        checkTool()
    }

    @Test fun anUnresolvedPeerGetterHoldsToolEdits() {
        source("Actor", "package example; class Actor extends Player { Object getLevel() { return null; } }")
        checkTool()
    }

    private val enumReader = """
        package example;
        import net.minecraft.world.entity.LivingEntity;
        public enum Mode {
            FIRST(1), SECOND(2);
            private final int value;
            Mode(int code) { value = code; }
            public boolean enabled(LivingEntity actor) {
                return actor.level() != null;
            }
        }
    """.trimIndent()

    private fun checkMode(
        text: String = enumReader, opens: Int = 0, refusals: Int = if (opens == 0) 1 else 0,
    ) = checkNativeCallback("Mode", text, opens, refusals)

    @Test fun aPlainEnumBindsTheMethodParameter() = checkMode(opens = 1)

    @Test fun aPlainEnumCanReadThePublicPlayerParameter() = checkMode(
        enumReader.replace("entity.LivingEntity", "entity.player.Player").replace("LivingEntity", "Player"), 1,
    )

    @Test fun enumBranchesPreserveSeparateCalls() = checkMode(
        enumReader.replace("return actor", "if (this == FIRST) return actor.level() == null; return actor"), 2,
    )

    @Test fun enumAccessorTriviaKeepsItsTokenPosition() =
        checkMode(enumReader.replace("actor.level()", "actor /* subject */ .level(/* level */)"), 1)

    @Test fun siblingLambdaDoesNotDeferTheEnumReceiver() {
        val text = enumReader.replace("public boolean enabled",
            "boolean accept(Object world, Runnable later) { return true; } public boolean enabled")
            .replace("actor.level() != null", "accept(actor.level(), () -> {})")
        checkMode(text, 1)
    }

    @Test fun constantClassBodiesAreNotPlainEnums() =
        checkMode(enumReader.replace("FIRST(1)", "FIRST(1) { public String toString() { return name(); } }"))

    @Test fun evenEmptyConstantBodiesMayGenerateASeparateClass() =
        checkMode(enumReader.replace("FIRST(1)", "FIRST(1) {}"))

    @Test fun enumInterfaceCanOwnALivingEntityMember() {
        source("Parent", "package example; interface Parent { class LivingEntity { Object level(){ return null; } } }")
        checkMode(enumReader.replace("enum Mode", "enum Mode implements Parent"))
    }

    @Test fun anEnumMethodMustBeADirectInstanceEntryPoint() =
        checkMode(enumReader.replace("public boolean", "public static boolean"))

    @Test fun enumGetterAliasesRemainUnsupported() =
        checkMode(enumReader.replace("return actor.", "LivingEntity copy = actor; return copy."))

    @Test fun enumAccessIsNotLiftedFromALambda() = checkMode(
        enumReader.replace("return actor.level() != null;",
            "java.util.function.Supplier<Object> lazy = () -> actor.level(); return lazy.get() != null;"),
    )

    @Test fun anEnumReadAndReferenceAreOneLocalPlan() = checkMode(
        enumReader.replace("return actor.", "java.util.function.Supplier<Object> lazy = actor::level; return actor."),
    )

    @Test fun anEnumDoesNotDisambiguateWildcardImports() =
        checkMode(enumReader.replace("package example;", "package example; import elsewhere.*;"))

    @Test fun enumOwnTypesAreNotNativeNames() = checkMode(
        enumReader.replace("private final", "static class LivingEntity { Object level() { return null; } } private final"),
        refusals = 0,
    )

    @Test fun genericEnumMethodsAreNotClaimed() =
        checkMode(enumReader.replace("public boolean", "public <T> boolean"))

    @Test fun aReplacedComparablePreventsAnEnumEdit() {
        val path = dir.resolve("src/test/java/java/lang/Peer.java")
        path.parent.createDirectories()
        path.writeText("package java.lang; interface Comparable {}")
        checkMode()
    }

    @Test fun aHiddenEnumWorldGetterStillHoldsTheGraph() {
        source("View", "package example; class View extends LivingEntity { Object getLevel() { return null; } }")
        checkMode()
    }

    private val enumMember = enumReader.replace("private final int", "private LivingEntity holder; private final int")

    @Test fun aBareEnumFieldIsNotAnArgument() =
        checkMode(enumMember.replace("actor.level()", "holder.level()"))

    @Test fun anExplicitSelfFieldHasAnIndependentBinding() =
        checkMode(enumMember.replace("holder;", "actor;").replace("return actor.", "return this.actor."))

    @Test fun anEnumFieldPreventsAPartialParameterConversion() =
        checkMode(enumMember.replace("return actor", "if (holder.level() == null) return false; return actor"))

    @Test fun aBoundReferenceAloneIsNotASafeEnumRead() = checkMode(
        enumReader.replace("return actor.level() != null;",
            "java.util.function.Supplier<Object> saved = actor::level; return saved != null;"),
    )

    @Test fun anEnumFieldReferenceIsNotAParameter() = checkMode(
        enumMember.replace("return actor.level() != null;",
            "java.util.function.Supplier<Object> saved = this.holder::level; return saved != null;"),
    )

    @Test fun anEnumFieldHiddenByItsParameterDoesNotBlockTheParameter() =
        checkMode(enumMember.replace("holder;", "actor;"), 1)

    @Test fun aProjectReceiverFieldIsNotReportedAsAnEntity() = checkMode(
        enumMember.replace("LivingEntity holder;", "static class Handle { Object level(){ return null; } } Handle holder;")
            .replace("return actor.", "return holder."),
        refusals = 0,
    )

    @Test fun aBoundReferenceOnAnEnumPeerIsNotNative() = checkMode(
        enumReader.replace("LivingEntity actor", "Handle actor")
            .replace("private final int", "static class Handle { Object level(){ return null; } } private final int")
            .replace("return actor.level() != null;",
                "java.util.function.Supplier<Object> saved = actor::level; return saved != null;"),
        refusals = 0,
    )

    private val blockVisit = """
        package example;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.entity.player.Player;
        public class Station extends BlockEntity {
            public Station() { super(null, null, null); }
            public Object observe(Object marker, Player actor, int phase) { return actor.level(); }
        }
    """.trimIndent()

    private fun checkStation(
        text: String = blockVisit, opens: Int = 0, refusals: Int = if (opens == 0) 1 else 0,
    ) = checkNativeCallback("Station", text, opens, refusals)

    @Test fun aBlockEntityCanReadTheDirectPlayerArgument() = checkStation(opens = 1)

    @Test fun aBlockEntityCanReadTheDirectLivingArgument() = checkStation(
        blockVisit.replace("entity.player.Player", "entity.LivingEntity").replace("Player", "LivingEntity"), 1,
    )

    @Test fun blockEntityBranchReadsDoNotShareEvaluation() =
        checkStation(blockVisit.replace("return actor.", "if (phase < 0) return actor.level(); return actor."), 2)

    @Test fun blockEntityUsesOnlyTheCallNameSpan() =
        checkStation(blockVisit.replace("actor.level()", "actor /* note */ .level(/* world */)"), 1)

    @Test fun aBlockEntityWithAnotherInterfaceIsNotAClosedHost() =
        checkStation(blockVisit.replace("extends BlockEntity", "extends BlockEntity implements Peer"))

    @Test fun anAnnotatedEntryNeedsItsOwnProof() =
        checkStation(blockVisit.replace("public Object observe", "@Deprecated public Object observe"))

    @Test fun staticHelpersDoNotInheritTheInstanceMethodProof() =
        checkStation(blockVisit.replace("public Object observe", "public static Object observe"))

    @Test fun aBlockEntityParentMustBeExplicitlyImported() =
        checkStation(blockVisit.replace("import net.minecraft.world.level.block.entity.BlockEntity;",
            "import net.minecraft.world.level.block.entity.*;"))

    @Test fun anUnprovedBlockEntityParentPackageIsNotNative() =
        checkStation(blockVisit.replace("net.minecraft.world.level.block.entity.BlockEntity", "app.BlockEntity"))

    @Test fun aPeerBlockEntityCanInheritItsOwnPlayer() {
        source("Parent", "package example; class Parent { static class Player { Object level() { return null; } } }")
        source("Base", "package example; class BlockEntity extends Parent { BlockEntity(Object a, Object b, Object c) {} }")
        checkStation(blockVisit.replace("import net.minecraft.world.level.block.entity.BlockEntity;\n", ""))
    }

    @Test fun anOwnPlayerMemberStillWinsAgainstTheImport() =
        checkStation(blockVisit.replace("public Station()", "static class Player { Object level(){return null;} } public Station()"),
            refusals = 0)

    @Test fun aDeferredBlockEntityCallStaysAtTheCaller() =
        checkStation(blockVisit.replace("return actor.", "return (java.util.function.Supplier<Object>) () -> actor."))

    @Test fun anUnverifiedReadCancelsTheWholeBlockEntityPlan() =
        checkStation(blockVisit.replace("return actor.", "Player alias = actor; Object first = actor.level(); return alias."))

    @Test fun aBlockEntityMethodReferenceCancelsTheSiblingEdit() =
        checkStation(blockVisit.replace("return actor.", "java.util.function.Supplier<Object> f = actor::level; return actor."))

    @Test fun aReplacedCapabilityProviderBlocksAnOtherwiseNativeRead() {
        val path = dir.resolve("src/test/java/net/minecraftforge/common/capabilities/Mask.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraftforge.common.capabilities; class CapabilityProvider {}")
        checkStation()
    }

    @Test fun aReplacedBlockEntityExtensionAlsoBlocksTheRead() {
        val path = dir.resolve("src/test/java/net/minecraftforge/common/extensions/Mask.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraftforge.common.extensions; interface IForgeBlockEntity {}")
        checkStation()
    }

    @Test fun aProjectGetterStillBlocksTheBlockEntityWorldRead() {
        source("Proxy", "package example; class Proxy extends LivingEntity { Object getLevel() { return null; } }")
        checkStation()
    }

    private fun stationField(expression: String) = blockVisit
        .replace("public Station()", "private Player guest; public Station()")
        .replace("actor.level()", expression)

    @Test fun aBlockEntityFieldIsNotAPlayerParameter() =
        checkStation(stationField("guest.level()"))

    @Test fun aQualifiedBlockEntityFieldReadIsReported() =
        checkStation(stationField("this.guest.level()"))

    @Test fun blockFieldsMustNotLeaveASecondPartialParameterEdit() =
        checkStation(stationField("phase > 0 ? guest.level() : actor.level()"))

    @Test fun aDeferredBlockEntityPlayerArgumentIsNotAnImmediateRead() =
        checkStation(blockVisit.replace("return actor.level();",
            "java.util.function.Supplier<Object> later = actor::level; return later;"))

    @Test fun aBoundLivingFieldInABlockEntityIsDiagnosed() =
        checkStation(stationField("(java.util.function.Supplier<Object>) this.guest::level")
            .replace("entity.player.Player", "entity.LivingEntity").replace("Player", "LivingEntity"))

    @Test fun aDeferredWorldReferencePreventsPartialBlockMigration() =
        checkStation(blockVisit.replace("return actor.",
            "java.util.function.Supplier<Object> later = actor::level; return actor."))

    @Test fun aMethodArgumentHidingAFieldIsStillAnArgument() =
        checkStation(stationField("actor.level()").replace("guest;", "actor;"), 1)

    @Test fun aProjectFieldCalledPlayerIsNotAssignedNativeSemantics() =
        checkStation(stationField("guest.level()").replace("net.minecraft.world.entity.player.Player", "local.Player"), 0, 0)

    @Test fun aReferenceCastMaySurroundTheEntireBlockFieldReference() =
        checkStation(stationField("(java.util.function.Supplier<Object>) (this.guest::level)"))

    @Test fun parenthesesAroundTheOperandDoNotChangeTheTargetOfAReferenceCast() =
        checkStation(stationField("(java.util.function.Supplier<Object>) (this.guest)::level"))

    @Test fun aReferenceCastMayApplyToAnUnqualifiedBlockField() =
        checkStation(stationField("(java.util.function.Supplier<Object>) guest::level"))

    @Test fun aDeferredBlockArgumentRemainsDeferredAfterAReferenceCast() =
        checkStation(blockVisit.replace("actor.level()", "(java.util.function.Supplier<Object>) actor::level"))

    @Test fun anExplicitProjectReceiverCastDoesNotBorrowTheBlockFieldType() =
        checkStation(stationField("(java.util.function.Supplier<Object>) ((View) this.guest)::level")
            .replace("private Player guest;", "interface View { Object level(); } private Player guest;"), 0, 0)

    @Test fun aProjectWorldFieldIsNotPromotedByATargetType() =
        checkStation(stationField("(java.util.function.Supplier<Object>) this.guest::level")
            .replace("private Player guest;", "interface View { Object level(); } private View guest;"), 0, 0)

    private fun enumReference(value: String) = enumMember.replace(
        "return actor.level() != null;",
        "Object supplier = (java.util.function.Supplier<Object>) $value::level; return supplier != null;",
    )

    @Test fun aReferenceCastOnAnEnumFieldNeedsTheSameDiagnostic() =
        checkMode(enumReference("this.holder"))

    @Test fun anExplicitEnumReceiverCastKeepsTheProjectMethod() =
        checkMode(enumReference("((local.View) this.holder)"), 0, 0)


    private val actionBase = """
        package example;
        import net.minecraft.world.entity.LivingEntity;
        public abstract class Action {
            public abstract Object run(LivingEntity entity, int step);
        }
    """.trimIndent()

    private val actionHost = """
        package example;
        import net.minecraft.world.entity.LivingEntity;
        public class Options {
            public static final Action CHOICE = choose(new Action() {
                @Override public Object run(LivingEntity target, int boost) {
                    return target.level();
                }
            });
            static Action choose(Action value) { return value; }
        }
    """.trimIndent()

    private fun checkChoice(
        host: String = actionHost, base: String = actionBase,
        edits: Int = 0, refusals: Int = if (edits == 0) 1 else 0,
    ) {
        val original = source("Action", base)
        checkNativeCallback("Options", host, edits, refusals)
        assertEquals(base, original.readText())
    }

    @Test fun bindsTheMethodArgumentInsideTheRegisteredAnonymousOwner() = checkChoice(edits = 1)

    @Test fun aDirectInitializerNeedsNoRegistrationFactory() = checkChoice(
        actionHost.replace("choose(new", "new").replace("});", "};"), edits = 1,
    )

    @Test fun thePreviousNameDoesNotDetermineTheBinding() = checkChoice(
        actionHost.replace("target", "chosen").replace("choose", "install"), edits = 1,
    )

    @Test fun bothWorldReadsRemainAtTheirOriginalEvaluationSites() = checkChoice(
        actionHost.replace("return target.level();", "return target.level() == null ? null : target.level();"),
        edits = 2,
    )

    @Test fun aSingleEntityArgumentIsSufficient() = checkChoice(
        actionHost.replace(", int boost", ""), actionBase.replace(", int step", ""), edits = 1,
    )

    @Test fun aSecondLambdaInAnArgumentDoesNotDeferTheReceiver() = checkChoice(
        actionHost.replace("return target.level();", "return combine(target.level(), () -> boost);"), edits = 1,
    )

    @Test fun anArgumentInsideADeferredCallStillNeedsASeparateWitness() =
        checkChoice(actionHost.replace("return target.level();", "return schedule(() -> target.level());"))

    @Test fun anUnknownAncestorOfTheCallbackMayHideTheEntityType() =
        checkChoice(base = actionBase.replace("class Action", "class Action extends Parent"))

    @Test fun anInterfaceOnTheCallbackMayIntroduceMemberTypes() =
        checkChoice(base = actionBase.replace("class Action", "class Action implements Other"))

    @Test fun aSameNameInheritedTypeOutranksASingleTypeImport() = checkChoice(
        base = actionBase.replace("class Action {",
            "class Action { public static class LivingEntity { public int level(){ return 2; } }"),
    )

    @Test fun anArgumentCannotBeTakenFromAnAliasedReceiver() = checkChoice(
        actionHost.replace("return target.level();", "LivingEntity copy = target; return copy.level();"),
    )

    @Test fun aChangedParameterShapeDoesNotProveTheOverride() =
        checkChoice(base = actionBase.replace("int step", "long step"))

    @Test fun anOverloadedBaseCallbackDoesNotSelectAUniqueSlot() =
        checkChoice(base = actionBase.replace("class Action {", "class Action { public void run(){}"))

    @Test fun aSamePackageOverrideMarkerIsNotTheJdkMarker() {
        source("Override", "package example; public @interface Override {}")
        checkChoice()
    }

    @Test fun anotherProjectCallbackWithTheSameNameIsNotTheBase() =
        checkChoice(actionHost.replace("package example;", "package example; import other.Action;"))

    @Test fun aWritableAnonymousSlotIsNotPromoted() = checkChoice(actionHost.replace("static final", "static"))

    @Test fun aMixedWorldReferenceKeepsTheCallbackAtomic() = checkChoice(
        actionHost.replace("return target.level();", "java.util.function.Supplier<Object> thunk = target::level; return target.level();"),
    )

    @Test fun anUnknownWorldOverrideStillBlocksTheAnonymousArgument() {
        source("Proxy", "package example; class Proxy extends Parent { Object getLevel(){return null;} }")
        checkChoice()
    }

    @Test fun theCallbackCannotBeProvidedByTestSourcesAlone() {
        val path = dir.resolve("src/test/java/example/Action.java")
        path.parent.createDirectories()
        path.writeText(actionBase)
        checkNativeCallback("Options", actionHost, 0, 1)
    }
    private fun storedGuest(value: String) = actionHost
        .replace("@Override", "private LivingEntity guest; @Override")
        .replace("target.level()", value)

    @Test fun aStoredAnonymousGuestIsNotAnArgument() = checkChoice(storedGuest("guest.level()"))

    @Test fun anExplicitThisReadInAnAnonymousActionIsNotAnArgument() =
        checkChoice(storedGuest("this.guest.level()"))

    @Test fun aBoundMethodReferenceCannotEscapeAnOtherwiseValidCallback() =
        checkChoice(actionHost.replace("target.level()", "(java.util.function.Supplier<Object>) target::level"))

    @Test fun aRecognizedArgumentCannotLeaveACompanionGuestFieldBehind() =
        checkChoice(storedGuest("boost < 0 ? guest.level() : target.level()"))

    @Test fun theOverriddenArgumentWinsOverAnAnonymousField() =
        checkChoice(storedGuest("target.level()").replace("guest;", "target;"), edits = 1)

    @Test fun aProjectOwnedActorFieldDoesNotReceiveTheWorldDiagnostic() =
        checkChoice(storedGuest("guest.level()").replace("LivingEntity guest;", "local.Actor guest;"), refusals = 0)


    private val viewSource = """
        package example;
        import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.client.Minecraft;
        import net.minecraft.world.entity.player.Player;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.renderer.MultiBufferSource;
        public class View implements BlockEntityRenderer<BlockEntity> {
            @Override public void render(BlockEntity tile, float partial, PoseStack pose,
                                         MultiBufferSource buffers, int light, int tint) {
                Player viewer = Minecraft.getInstance().player;
                sink(viewer.level());
            }
            void sink(Object value) {}
        }
    """.trimIndent()

    private fun checkView(input: String = viewSource, count: Int = 0, refused: Int = if (count == 0) 1 else 0) =
        checkNativeCallback("View", input, count, refused)

    @Test fun rendersWithTheOneClientPlayerLocal() = checkView(count = 1)

    @Test fun doesNotHoistPlayerReadsAcrossTheNullGuard() = checkView(
        viewSource.replace("sink(viewer.level());",
            "if (viewer != null) { sink(viewer.level()); run(); sink(viewer.level()); }"), 2,
    )

    @Test fun doesNotInsertANullCheckOnTheFailingBranch() = checkView(
        viewSource.replace("sink(viewer.level());", "if (viewer == null) sink(viewer.level());"), 1,
    )

    @Test fun receiverInATernaryRemainsInTheSameArm() = checkView(
        viewSource.replace("sink(viewer.level());", "sink(light > 0 ? viewer.level() : null);"), 1,
    )

    @Test fun supportsDifferentLocalNamesAndLineEndingsInTheRenderer() {
        // The shared fixture normalizes indentation and newlines before
        // writing. Write the original CRLF text for this byte-level check.
        val text = viewSource.replace("Player viewer", "final Player viewer")
            .replace("viewer", "target").replace("\n", "\r\n")
        val file = dir.resolve("src/main/java/example/View.java")
        file.parent.createDirectories()
        file.writeText(text)
        val plan = pass.analyze(dir)
        assertEquals(text, file.readText())
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty() &&
            plan.fallbacks.isEmpty() && plan.skipped.isEmpty(), plan.toString())
        assertEquals(1, plan.changes.size)
        assertEquals(plan, pass.apply(dir))
        assertEquals(text.replace(".level(", ".getLevel("), file.readText())
        assertTrue(pass.analyze(dir).changes.isEmpty())
    }

    @Test fun receiverMustComeFromTheExactClientRead() =
        checkView(viewSource.replace("Minecraft.getInstance()", "client()"))

    @Test fun noLocalReplacementForValueQualifiedLookups() = checkView(
        viewSource.replace("@Override", "ClientProvider Minecraft; @Override"),
    )

    @Test fun theBindingIsNeitherAnAliasNorAField() =
        checkView(viewSource.replace("sink(viewer.level());", "Player other = viewer; sink(other.level());"))

    @Test fun receiverCannotHaveBeenReassigned() =
        checkView(viewSource.replace("sink(viewer", "viewer = other(); sink(viewer"))

    @Test fun aDeferredRendererReadStillNeedsItsOwnProof() =
        checkView(viewSource.replace("sink(viewer.level());", "Runnable work = () -> sink(viewer.level());"))

    @Test fun rejectEvenAnUnusedLocalBoundReference() =
        checkView(viewSource.replace("sink(viewer.level());", "java.util.function.Supplier<Object> work = viewer::level;"))

    @Test fun aBoundReferencePreventsAnOtherwiseEligiblePartialEdit() = checkView(
        viewSource.replace("sink(viewer.level());", "sink(viewer.level()); sink((java.util.function.Supplier<Object>) viewer::level);"),
    )

    @Test fun aPlayerFieldIsNotTheRendererLocal() = checkView(
        viewSource.replace("@Override", "Player current; @Override").replace("sink(viewer.level());", "sink(this.current.level());"),
    )

    @Test fun aForeignRendererHasNoTrustedHierarchy() =
        checkView(viewSource.replace("net.minecraft.client.renderer.blockentity.", "privateapi."))

    @Test fun theRendererSlotMustBeUnambiguous() = checkView(
        viewSource.replace("@Override", "void render() {} @Override"),
    )

    @Test fun anotherInterfaceMayContributeItsOwnPlayer() = checkView(
        viewSource.replace("Renderer<BlockEntity> {", "Renderer<BlockEntity>, Tagged {"),
    )

    @Test fun theExactRenderSignatureIsPartOfTheWitness() =
        checkView(viewSource.replace("float partial", "double partial"))

    @Test fun aStarImportDoesNotProveAnExplicitRendererHost() =
        checkView(viewSource.replace("package example;", "package example; import extra.*;"))

    @Test fun aSameNamedPlayerFromAProjectIsNotTheClient() =
        checkView(viewSource.replace("net.minecraft.world.entity.player.Player;", "example.Player;"), refused = 0)

    @Test fun replacingTheClientOwnerClosesThePlan() {
        source("Other", "package net.minecraft.client; class Minecraft {}")
        checkView()
    }


    private val kiosk = """
        package example;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.entity.player.Player;
        public abstract class Station extends AbstractContainerMenu {
            private final Player carrier;
            public Station(MenuType<?> kind, int id, Player carrier) {
                super(kind, id);
                this.carrier = carrier;
                take(carrier.level());
            }
            private void take(Object value) {}
        }
    """.trimIndent()

    private fun checkKiosk(input: String = kiosk, changes: Int = 0, refusals: Int = if (changes == 0) 1 else 0) =
        checkNativeCallback("Station", input, changes, refusals)

    @Test fun aMenuConstructorParameterHidesItsAssignedField() = checkKiosk(changes = 1)

    @Test fun aMenuConstructorDoesNotNeedToStoreItsParameter() = checkKiosk(
        kiosk.replace("private final Player carrier;", "").replace("this.carrier = carrier;", ""), 1,
    )

    @Test fun menuParameterNamesAreNotEvidenceOfType() =
        checkKiosk(kiosk.replace("carrier", "visitor").replace("kind", "slotType"), 1)

    @Test fun everyMenuConstructorReadStaysInItsOwnBranch() = checkKiosk(
        kiosk.replace("take(carrier.level());", "take(id < 0 ? carrier.level() : carrier.level());"), 2,
    )

    @Test fun theConstructorKeepsAReadOnTheNullPath() = checkKiosk(
        kiosk.replace("take(carrier.level());", "if (carrier == null) take(carrier.level());"), 1,
    )

    @Test fun otherConstructorSlotsDoNotReplaceThePlayer() = checkKiosk(
        kiosk.replace("int id, Player", "int id, boolean show, final Player"), 1,
    )

    @Test fun aProjectWildcardRequiresARealProductionWitness() {
        val info = dir.resolve("src/main/java/shelf/Entry.java")
        info.parent.createDirectories()
        val declaration = "package shelf; public class Entry {}"
        info.writeText(declaration)
        checkKiosk(kiosk.replace("package example;", "package example; import shelf.*;")
            .replace("int id, Player", "int id, Entry note, Player"), 1)
        assertEquals(declaration, info.readText())
    }

    @Test fun anUnwitnessedMenuImportIsNotEnough() =
        checkKiosk(kiosk.replace("package example;", "package example; import shelf.*;"))

    @Test fun aMenuWildcardMustNotHideTheConstructorSignature() {
        val peer = dir.resolve("src/main/java/shelf/MenuType.java")
        peer.parent.createDirectories()
        peer.writeText("package shelf; public class MenuType {}")
        checkKiosk(kiosk.replace("package example;", "package example; import shelf.*;"))
    }

    @Test fun aFieldAccessCannotBorrowTheParameterProof() =
        checkKiosk(kiosk.replace("take(carrier.level());", "take(this.carrier.level());"))

    @Test fun mixingTheFieldAndParameterDoesNotOpenTheLatter() = checkKiosk(
        kiosk.replace("take(carrier.level());", "take(carrier.level()); take(this.carrier.level());"),
    )

    @Test fun aBoundConstructorReferenceNeedsItsOwnAdaptation() = checkKiosk(
        kiosk.replace("take(carrier.level());", "java.util.function.Supplier<Object> read = carrier::level;"),
    )

    @Test fun rejectDeferredMenuReceiverReads() = checkKiosk(
        kiosk.replace("take(carrier.level());", "java.util.function.Supplier<Object> read = () -> carrier.level();"),
    )

    @Test fun aParameterWriteAfterTheCallStillClosesThePlan() =
        checkKiosk(kiosk.replace("take(carrier.level());", "take(carrier.level()); carrier = null;"))

    @Test fun aSecondPlayerSlotIsNotInTheConstructorProof() =
        checkKiosk(kiosk.replace("int id, Player", "int id, Player alternate, Player"))

    @Test fun aDifferentSuperArgumentCannotBeAssumedToBeTheMenuId() =
        checkKiosk(kiosk.replace("super(kind, id);", "super(kind, id + 1);"))

    @Test fun constructorDelegationIsNotADirectMenuBridge() = checkKiosk(
        kiosk.replace("public Station(",
            "protected Station(MenuType<?> kind, int id) { super(kind, id); this.carrier = null; } public Station(")
            .replace("super(kind, id);\n", "this(kind, id);\n"),
    )

    @Test fun wildcardBoundsInAMenuConstructorMustBeExact() =
        checkKiosk(kiosk.replace("MenuType<?>", "MenuType<? extends AbstractContainerMenu>"))

    @Test fun aMenuInterfaceMayIntroduceInheritedTypeNames() =
        checkKiosk(kiosk.replace("extends AbstractContainerMenu", "extends AbstractContainerMenu implements Runnable"))

    @Test fun aProjectMenuDoesNotUseTheNativeSignature() =
        checkKiosk(kiosk.replace("net.minecraft.world.inventory.AbstractContainerMenu;", "local.AbstractContainerMenu;"))

    @Test fun projectPlayerMethodCallsStayProjectCalls() =
        checkKiosk(kiosk.replace("net.minecraft.world.entity.player.Player;", "local.Player;"), refusals = 0)

    @Test fun aProjectOwnedMenuTypeCannotSupplyTheConstructor() {
        val peer = dir.resolve("src/test/java/net/minecraft/world/inventory/MenuType.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraft.world.inventory; public class MenuType {}")
        checkKiosk()
    }

    private val encounter = """
        package example;
        import net.minecraft.world.InteractionHand;
        import net.minecraft.world.InteractionResult;
        import net.minecraft.world.entity.PathfinderMob;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.Level;
        public abstract class Greeter extends PathfinderMob {
            protected Greeter(EntityType<? extends PathfinderMob> kind, Level level) { super(kind, level); }
            @Override protected InteractionResult mobInteract(Player guest, InteractionHand hand) {
                observe(guest.level(), this.level());
                return InteractionResult.PASS;
            }
            private void observe(Object a, Object b) {}
        }
    """.trimIndent()

    private fun checkEncounter(input: String = encounter, changes: Int = 0, refusals: Int = if (changes == 0) 1 else 0) =
        checkNativeCallback("Greeter", input, changes, refusals)

    @Test fun interactionParameterAndSelfKeepDifferentReceivers() = checkEncounter(changes = 2)

    @Test fun selfReadNeedsNoInventedParameterUse() =
        checkEncounter(encounter.replace("guest.level()", "null"), 1)

    @Test fun parameterReadNeedsNoInventedSelfUse() =
        checkEncounter(encounter.replace("this.level()", "null"), 1)

    @Test fun identicalSelfExpressionsRemainSeparateSites() =
        checkEncounter(encounter.replace("this.level()", "guest != null ? this.level() : this.level()"), 3)

    @Test fun interactionConditionKeepsThePlayerReadOnItsOwnPath() =
        checkEncounter(encounter.replace("observe(guest.", "if (guest == null) observe(guest."), 2)

    @Test fun parameterNameAndHandNameDoNotCertifyTheTypes() =
        checkEncounter(encounter.replace("guest", "actor").replace("hand", "side"), 2)

    @Test fun theInteractionVisibilityCanBeWidened() =
        checkEncounter(encounter.replace("protected InteractionResult", "public InteractionResult"), 2)

    @Test fun interactionReadTriviaIsKept() =
        checkEncounter(encounter.replace("guest.level()", "guest /* user */ .level(/* old */)"), 2)

    @Test fun aProductionInterfaceWithNoParentDoesNotMaskTheParameter() {
        source("Side", "package example; public interface Side { default int color() { return 0; } }")
        source("Tone", "package example; public interface Tone { boolean loud(); }")
        checkEncounter(encounter.replace("extends PathfinderMob {", "extends PathfinderMob implements Side, Tone {"), 2)
    }

    private val encounterEdge get() =
        encounter.replace("extends PathfinderMob {", "extends PathfinderMob implements Side {")

    @Test fun aMissingInteractionInterfaceIsNotAssumedEmpty() = checkEncounter(encounterEdge)

    @Test fun inheritedMemberClassBeatsPlayerImportAtTheInteraction() {
        source("Side", "package example; public interface Side { class Player { Object level() { return null; } } }")
        checkEncounter(encounterEdge)
    }

    @Test fun aSecondInterfaceEdgeRequiresItsOwnProof() {
        source("Side", "package example; public interface Side extends Peer {}")
        checkEncounter(encounterEdge)
    }

    @Test fun interactionInterfaceMayNotSupplyAnotherGetter() {
        source("Side", "package example; public interface Side { Object getLevel(); }")
        checkEncounter(encounterEdge)
    }

    @Test fun interactionRequiresTheNativeDescriptor() =
        checkEncounter(encounter.replace("InteractionHand hand", "Object hand"))

    @Test fun interactionDoesNotGuessTheOverrideByName() =
        checkEncounter(encounter.replace("@Override ", ""))

    @Test fun interactionRequiresOneConcreteSlot() =
        checkEncounter(encounter.replace("@Override", "void mobInteract() {} @Override"))

    @Test fun anInteractionAssignmentCannotChangeTheArgumentBinding() =
        checkEncounter(encounter.replace("observe(guest.", "guest = null; observe(guest."))

    @Test fun interactionKeepsBoundReferencesOutOfThePlan() =
        checkEncounter(encounter.replace("guest.level()", "(java.util.function.Supplier<Object>) guest::level"))

    @Test fun interactionDoesNotGuessAnInstanceFieldFromItsName() =
        checkEncounter(encounter.replace("@Override", "Player visitor; @Override").replace("guest.level()", "visitor.level()"))

    @Test fun aDeferredSelfReadCannotBeLeftBehind() =
        checkEncounter(encounter.replace("observe(guest.level(), this.level());", "Runnable later = () -> this.level();"))

    @Test fun selfReferenceDoesNotSelectAnInteractionCall() =
        checkEncounter(encounter.replace("observe(guest.level(), this.level());",
            "java.util.function.Supplier<Object> observer = this::level;"))

    @Test fun aMixedInteractionNeverPublishesHalfTheFile() =
        checkEncounter(encounter.replace("guest.level()", "super.level()"))

    @Test fun interactionRetainsTheWholeTreeGetterCheck() {
        source("Guest", "package example; public class Guest extends Greeter { Object getLevel() { return null; } }")
        checkEncounter()
    }

    @Test fun aTestOwnerCanMaskTheNativeInteractionHand() {
        val peer = dir.resolve("src/test/java/net/minecraft/world/InteractionHand.java")
        peer.parent.createDirectories()
        peer.writeText("package net.minecraft.world; public class InteractionHand {}")
        checkEncounter()
    }

    @Test fun anUnrelatedInteractionWithAProjectPlayerIsNotATarget() {
        val local = encounter.replace("import net.minecraft.world.entity.player.Player;", "import local.Player;")
            .replace("this.level()", "null")
        checkEncounter(local, 0, 0)
    }
}
