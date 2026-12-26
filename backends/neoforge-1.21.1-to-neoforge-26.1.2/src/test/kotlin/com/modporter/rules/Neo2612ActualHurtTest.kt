package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ActualHurt
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.ArrayDeque
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.math.log10
import kotlin.math.max
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612ActualHurtTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver
    )

    private fun put(root: Path, relative: String, source: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun fixture(
        name: String,
        modId: String = "example",
        sources: Map<String, String> = mapOf("example/SourceMob.java" to sourceMob())
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=$modId\n")
        val apiRoot = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        sourceApi().forEach { (path, source) -> put(apiRoot, path, source) }
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        return Fixture(root, units, solver)
    }

    private data class Applied(
        val planner: Neo2612ActualHurt,
        val mixins: Neo2612GeneratedMixins,
        val printed: Map<String, String>
    )

    private fun apply(fixture: Fixture): Applied {
        val mixins = Neo2612GeneratedMixins()
        val planner = Neo2612ActualHurt(fixture.root, fixture.units, fixture.solver, mixins)
        fixture.units.forEach { unit -> planner.plan(unit).forEach { it() } }
        fixture.units.forEach { unit -> planner.lateActions(unit).forEach { it() } }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val printed = fixture.units.associate { unit ->
            val relative = fixture.root.resolve("src/main/java")
                .relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
            val source = planner.printed(unit, LexicalPreservingPrinter.print(unit))
            val reparsed = parser.parse(source).result.orElseThrow()
            val intended = parser.parse(unit.toString()).result.orElseThrow()
            assertEquals(intended, reparsed, source)
            relative to source
        }
        return Applied(planner, mixins, printed)
    }

    @Test fun `a delegating damage hook forwards the level exactly once before its existing callback`() {
        val source = """
            package example;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            public class Listener extends LivingEntity {
                @Override protected void actuallyHurt(DamageSource input, float amount) {
                    super.actuallyHurt(input, amount);
                    int serverLevel = 1;
                    if (amount > 0) callbacks().forEach(action -> action.accept(input, amount));
                }
                java.util.List<java.util.function.BiConsumer<DamageSource,Float>> callbacks() { return java.util.List.of(); }
            }
        """.trimIndent()
        val path = "example/Listener.java"
        val project = fixture("delegate", sources = mapOf(path to source))
        val applied = apply(project)
        val output = applied.printed.getValue(path)
        assertTrue(output.contains("actuallyHurt(net.minecraft.server.level.ServerLevel serverLevel2, DamageSource input, float amount)"), output)
        assertTrue(output.contains("super.actuallyHurt(serverLevel2, input, amount);"), output)
        assertTrue(output.contains("callbacks().forEach(action -> action.accept(input, amount))"), output)
        assertTrue(applied.planner.generated().isEmpty(), output)
        for ((i, body) in listOf("amount / 2", "amount); super.actuallyHurt(input, amount").withIndex()) {
            val changed = source.replace("super.actuallyHurt(input, amount);", "super.actuallyHurt(input, $body);")
            val rejected = fixture("invalid-delegate-$i", sources = mapOf(path to changed))
            kotlin.test.assertFailsWith<IllegalArgumentException> { apply(rejected) }
        }
    }

    @Test fun `conditional single-branch armor-absorbing actuallyHurt forwards ServerLevel and rejects health or container mutation`() {
        val source = """
            package example;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            public class ArmoredMob extends LivingEntity {
                private boolean canAbsorb(DamageSource s) { return true; }
                private void damageArmor(float a) {}
                @Override protected void actuallyHurt(DamageSource source, float amount) {
                    if (!this.canAbsorb(source)) {
                        super.actuallyHurt(source, amount);
                    } else {
                        this.damageArmor(amount);
                    }
                }
            }
        """.trimIndent()
        val path = "example/ArmoredMob.java"
        val project = fixture("conditional-delegate", sources = mapOf(path to source))
        val applied = apply(project)
        val output = applied.printed.getValue(path)
        assertTrue(output.contains("actuallyHurt(net.minecraft.server.level.ServerLevel serverLevel, DamageSource source, float amount)"), output)
        assertTrue(output.contains("super.actuallyHurt(serverLevel, source, amount);"), output)
        assertTrue(applied.planner.generated().isEmpty(), output)

        // Negative: else branch mutates health or damageContainers -> fail closed
        val badHealth = source.replace("this.damageArmor(amount);", "this.setHealth(1.0f);")
        assertFailsWith<IllegalArgumentException> {
            apply(fixture("conditional-bad-health", sources = mapOf(path to badHealth)))
        }
        val badContainer = source.replace("this.damageArmor(amount);", "this.damageContainers.peek().setNewDamage(0f);")
        assertFailsWith<IllegalArgumentException> {
            apply(fixture("conditional-bad-container", sources = mapOf(path to badContainer)))
        }
        val badBothBranches = source.replace("this.damageArmor(amount);", "super.actuallyHurt(source, amount);")
        assertFailsWith<IllegalArgumentException> {
            apply(fixture("conditional-both-super", sources = mapOf(path to badBothBranches)))
        }
    }

    @Test fun `planner retains original bodies and call nodes with collision-safe level and legal printed source`() {
        val project = fixture(
            "identity",
            sources = mapOf("example/BaseMob.java" to hierarchySource())
        )
        val base = project.units.single().findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "actuallyHurt" && it.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElseThrow().nameAsString == "BaseMob" }
        val child = project.units.single().findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "actuallyHurt" && it.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElseThrow().nameAsString == "ChildMob" }
        val baseBody = base.body.orElseThrow()
        val childBody = child.body.orElseThrow()
        val childInvulnerability = child.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isInvulnerableTo" }
        val childSuper = child.findAll(MethodCallExpr::class.java).single { it.nameAsString == "actuallyHurt" }

        val result = apply(project)

        assertSame(baseBody, base.body.orElseThrow())
        assertSame(childBody, child.body.orElseThrow())
        assertSame(childInvulnerability, child.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isInvulnerableTo" })
        assertSame(childSuper, child.findAll(MethodCallExpr::class.java).single { it.nameAsString == "actuallyHurt" })
        assertEquals("serverLevel3", child.parameters[0].nameAsString)
        assertEquals(listOf("serverLevel3", "source"), childInvulnerability.arguments.map { it.toString() })
        assertEquals(listOf("serverLevel3", "source", "damage"), childSuper.arguments.map { it.toString() })

        val printed = result.printed.getValue("example/BaseMob.java")
        assertContains(printed, "// keep-source-body")
        assertContains(printed, "implements com.modporter.generated.example.v2612.damage.LegacyActualHurt")
        assertContains(printed, "this.modporter\$example\$activateLegacyActuallyHurt(this.damageContainers.peek());")
        val finalWrite = "this.damageContainers.peek().setNewDamage(f1);"
        val capture = "this.damageContainers.peek().captureInflictedDamage();"
        assertTrue(printed.indexOf(capture, printed.indexOf(finalWrite)) > printed.indexOf(finalWrite))
        assertTrue(printed.indexOf(capture, printed.indexOf(finalWrite)) < printed.indexOf("record(f1);"))

        val generated = result.planner.generated()
        val marker = generated.entries.single { it.key.fileName.toString() == "LegacyActualHurt.java" }.value
        val frames = generated.entries.single { it.key.fileName.toString() == "LegacyActualHurtFrames.java" }.value
        assertContains(marker, "void modporter\$example\$activateLegacyActuallyHurt")
        assertContains(frames, "ThreadLocal<Deque<Frame>>")
        assertContains(frames, "FRAMES.remove();")
        assertContains(frames, "frame.finalDamage = container.getNewDamage();")
        assertContains(frames, "return frame.finalDamage;")
        assertFalse(frames.substringAfter("public static float criterionFinal").substringBefore("static int frameDepth").contains("container.getNewDamage()"))

        val mixin = result.mixins.registered(project.root).single()
        assertEquals("LegacyActualHurtMixin", mixin.name)
        assertContains(mixin.source, "try {")
        assertContains(mixin.source, "finally {")
        assertContains(mixin.source, "index = 3, require = 1")
        assertContains(mixin.source, "modporter\$example\$actualHurt\$frame")
        assertFalse(mixin.source.contains("@FRAMES@"))
        assertFalse(mixin.source.contains("@PREFIX@"))
    }

    @Test fun `unproved container aliases and legacy calls outside migrated overrides refuse before edits`() {
        val alias = fixture("alias", sources = mapOf("example/AliasMob.java" to aliasMob()))
        val aliasBefore = LexicalPreservingPrinter.print(alias.units.single())
        val aliasMixins = Neo2612GeneratedMixins()
        val aliasError = assertFailsWith<IllegalArgumentException> {
            Neo2612ActualHurt(alias.root, alias.units, alias.solver, aliasMixins)
        }
        assertContains(aliasError.message.orEmpty(), "direct this.damageContainers.peek() binding")
        assertEquals(aliasBefore, LexicalPreservingPrinter.print(alias.units.single()))
        assertTrue(aliasMixins.registered(alias.root).isEmpty())

        val outside = fixture("outside", sources = mapOf("example/ReplayMob.java" to replayMob()))
        val outsideBefore = LexicalPreservingPrinter.print(outside.units.single())
        val outsideMixins = Neo2612GeneratedMixins()
        val outsideError = assertFailsWith<IllegalArgumentException> {
            Neo2612ActualHurt(outside.root, outside.units, outside.solver, outsideMixins)
        }
        assertContains(outsideError.message.orEmpty(), "outside a migrated override")
        assertEquals(outsideBefore, LexicalPreservingPrinter.print(outside.units.single()))
        assertTrue(outsideMixins.registered(outside.root).isEmpty())
    }

    @Test fun `generated public bridge and private mixin handlers are isolated by owning mod namespace`() {
        val alpha = fixture("alpha", modId = "alpha")
        val beta = fixture("beta", modId = "beta")
        val alphaMixins = Neo2612GeneratedMixins()
        val betaMixins = Neo2612GeneratedMixins()
        val alphaPlanner = Neo2612ActualHurt(alpha.root, alpha.units, alpha.solver, alphaMixins)
        val betaPlanner = Neo2612ActualHurt(beta.root, beta.units, beta.solver, betaMixins)

        val alphaMarker = alphaPlanner.generated().values.single { "interface LegacyActualHurt" in it }
        val betaMarker = betaPlanner.generated().values.single { "interface LegacyActualHurt" in it }
        assertContains(alphaMarker, "modporter\$alpha\$activateLegacyActuallyHurt")
        assertContains(betaMarker, "modporter\$beta\$activateLegacyActuallyHurt")
        assertFalse(alphaMarker.contains("modporter\$beta\$"))
        assertFalse(betaMarker.contains("modporter\$alpha\$"))
        assertContains(alphaMixins.registered(alpha.root).single().source, "modporter\$alpha\$actualHurt\$finalDamage")
        assertContains(betaMixins.registered(beta.root).single().source, "modporter\$beta\$actualHurt\$finalDamage")
    }

    @Test fun `damage sequence keeps source cap lastHurt criteria posts and both absorption setter arguments`() {
        val capped = runLegacy(raw = 100.0F, initialAbsorption = 0.0F) { it }
        assertEquals(30.0F, capped.effectDamage)
        assertEquals(100.0F, capped.lastHurt, "iframe lastHurt must retain the pre-reduction incoming amount")
        assertEquals(100.0F to 30.0F, capped.criteria)
        assertEquals(1, capped.manualPosts)
        assertEquals(0, capped.outerPosts)
        assertEquals(0, capped.onDamageTaken)

        val zero = runLegacy(raw = 12.0F, initialAbsorption = 0.0F) { 0.0F }
        assertEquals(0.0F, zero.effectDamage)
        assertEquals(0, zero.manualPosts)
        assertEquals(0, zero.outerPosts)
        assertEquals(0, zero.onDamageTaken)

        val absorbed = runLegacy(raw = 12.0F, initialAbsorption = 5.0F) { it }
        assertEquals(listOf(0.0F, -7.0F), absorbed.absorptionSetterArguments)
        assertEquals(0.0F, absorbed.finalAbsorption)
        assertEquals(7.0F, absorbed.healthDamage)

        val raised = runLegacy(raw = 12.0F, initialAbsorption = 0.0F) { 100.0F }
        assertEquals(30.0F, raised.effectDamage)
        assertEquals(30.0F, raised.containerNewDamage)
        assertEquals(30.0F, raised.containerInflictedDamage)
        assertEquals(30.0F to 30.0F, raised.manualPostFields)
        assertEquals(0, raised.frameDepthAfter)
    }

    @Test fun `frame model isolates nested same-entity invocations and freezes final damage against later container mutation`() {
        val frames = FrameModel()
        val entity = Any()
        val outer = ModelContainer()
        frames.around(entity) {
            frames.capturePreBlock(entity, 100.0F)
            frames.activate(entity, outer)

            fun nested(original: Float, final: Float) {
                val nested = ModelContainer()
                frames.around(entity) {
                    frames.capturePreBlock(entity, original)
                    frames.activate(entity, nested)
                    nested.setNewDamage(final)
                    assertEquals(final, frames.finalDamage(entity, nested, -1.0F))
                    nested.setNewDamage(1.0F)
                    assertEquals(original, frames.criterionOriginal(entity, nested, -1.0F))
                    assertEquals(final, frames.criterionFinal(entity, nested, -1.0F))
                }
                assertTrue(frames.active(entity, outer))
            }

            nested(8.0F, 3.0F) // nested damage during the source Pre path
            nested(6.0F, 2.0F) // nested damage during the source Post path
            outer.setNewDamage(30.0F)
            assertEquals(30.0F, frames.finalDamage(entity, outer, 100.0F))
            outer.setNewDamage(4.0F)
            assertEquals(100.0F, frames.criterionOriginal(entity, outer, -1.0F))
            assertEquals(30.0F, frames.criterionFinal(entity, outer, -1.0F))
        }
        assertEquals(0, frames.depth)
    }

    @Test fun `activation follows actual super entry while early returns and exceptions always clean the frame`() {
        val frames = FrameModel()
        val entity = Any()
        val container = ModelContainer().also { it.setNewDamage(4.0F) }

        frames.around(entity) {
            frames.capturePreBlock(entity, 9.0F)
            assertFalse(frames.active(entity, container)) // descendant override did not call super
            assertEquals(9.0F, frames.finalDamage(entity, container, 9.0F))
        }
        assertEquals(0, frames.depth)

        frames.around(entity) {
            frames.capturePreBlock(entity, 9.0F)
            frames.activate(entity, container) // descendant migrated body entered
            frames.activate(entity, container) // migrated super body entered on the same target frame/container
            assertTrue(frames.active(entity, container))
            assertEquals(4.0F, frames.finalDamage(entity, container, 9.0F))
        }
        assertEquals(0, frames.depth)

        assertEquals("early", frames.around(entity) { "early" })
        assertEquals(0, frames.depth)
        assertFailsWith<IllegalStateException> {
            frames.around(entity) { throw IllegalStateException("source failure") }
        }
        assertEquals(0, frames.depth)
    }

    private data class Receipt(
        val lastHurt: Float,
        val effectDamage: Float,
        val criteria: Pair<Float, Float>,
        val absorptionSetterArguments: List<Float>,
        val finalAbsorption: Float,
        val healthDamage: Float,
        val containerNewDamage: Float,
        val containerInflictedDamage: Float,
        val manualPostFields: Pair<Float, Float>?,
        val manualPosts: Int,
        val outerPosts: Int,
        val onDamageTaken: Int,
        val frameDepthAfter: Int
    )

    private fun runLegacy(raw: Float, initialAbsorption: Float, pre: (Float) -> Float): Receipt {
        val frames = FrameModel()
        val entity = Any()
        val container = ModelContainer()
        val setterArguments = mutableListOf<Float>()
        var absorption = initialAbsorption
        var lastHurt = Float.NaN
        var effectDamage = Float.NaN
        var healthDamage = 0.0F
        var criteria = Float.NaN to Float.NaN
        var postFields: Pair<Float, Float>? = null
        var manualPosts = 0
        var outerPosts = 0
        var onDamageTaken = 0

        frames.around(entity) {
            frames.capturePreBlock(entity, raw)
            frames.activate(entity, container)

            container.setNewDamage(raw)
            var damage = container.newDamage
            if (damage > 0.0F) {
                var final = max(damage - absorption, 0.0F)
                val firstAbsorptionArgument = absorption - (damage - final)
                setterArguments += firstAbsorptionArgument
                absorption = max(firstAbsorptionArgument, 0.0F)
                container.setNewDamage(final)
                final = pre(final)
                container.setNewDamage(final) // CommonHooks Pre event result in the active container
                if (final > 10.0F) final = (log10(final.toDouble()) * 20.0 - 10.0).toFloat()
                if (final != 0.0F) {
                    container.setNewDamage(final)
                    container.captureInflictedDamage()
                    healthDamage = final
                    val secondAbsorptionArgument = absorption - final
                    setterArguments += secondAbsorptionArgument
                    absorption = max(secondAbsorptionArgument, 0.0F)
                    postFields = container.inflictedDamage to container.newDamage
                    manualPosts++
                }
            }

            lastHurt = raw // target stores the pre-reduction local before the shared reload point
            effectDamage = frames.finalDamage(entity, container, raw)
            criteria = frames.criterionOriginal(entity, container, raw) to
                frames.criterionFinal(entity, container, effectDamage)
            if (!frames.active(entity, container)) onDamageTaken++
            if (!frames.active(entity, container)) outerPosts++
        }

        return Receipt(lastHurt, effectDamage, criteria, setterArguments, absorption, healthDamage,
            container.newDamage, container.inflictedDamage, postFields, manualPosts, outerPosts, onDamageTaken, frames.depth)
    }

    private class ModelContainer {
        var newDamage = 0.0F
            private set
        var inflictedDamage = 0.0F
            private set

        fun setNewDamage(value: Float) {
            require(value >= 0.0F && !value.isNaN())
            newDamage = value
        }

        fun captureInflictedDamage() {
            inflictedDamage = newDamage
        }
    }

    private class FrameModel {
        private data class Frame(
            val entity: Any,
            var container: ModelContainer? = null,
            var preBlockDamage: Float = 0.0F,
            var finalDamage: Float = 0.0F,
            var preBlockCaptured: Boolean = false,
            var finalDamageCaptured: Boolean = false,
            var active: Boolean = false
        )

        private val frames = ArrayDeque<Frame>()
        val depth: Int get() = frames.size

        fun <T> around(entity: Any, body: () -> T): T {
            val frame = Frame(entity)
            frames.push(frame)
            try {
                return body()
            } finally {
                check(frames.peek() === frame)
                frames.pop()
            }
        }

        fun capturePreBlock(entity: Any, damage: Float) {
            val frame = requireCurrent(entity)
            check(!frame.preBlockCaptured)
            frame.preBlockDamage = damage
            frame.preBlockCaptured = true
        }

        fun activate(entity: Any, container: ModelContainer) {
            val frame = requireCurrent(entity)
            check(frame.preBlockCaptured)
            check(!frame.active || frame.container === container)
            frame.container = container
            frame.active = true
        }

        fun active(entity: Any, container: ModelContainer): Boolean {
            val frame = current(entity)
            return frame != null && frame.active && frame.container === container
        }

        fun finalDamage(entity: Any, container: ModelContainer, nativeDamage: Float): Float {
            val frame = current(entity)
            if (frame == null || !frame.active || frame.container !== container) return nativeDamage
            check(!frame.finalDamageCaptured)
            frame.finalDamage = container.newDamage
            frame.finalDamageCaptured = true
            return frame.finalDamage
        }

        fun criterionOriginal(entity: Any, container: ModelContainer, nativeDamage: Float): Float {
            val frame = current(entity)
            return if (frame != null && frame.active && frame.container === container) frame.preBlockDamage else nativeDamage
        }

        fun criterionFinal(entity: Any, container: ModelContainer, nativeDamage: Float): Float {
            val frame = current(entity)
            if (frame == null || !frame.active || frame.container !== container) return nativeDamage
            check(frame.finalDamageCaptured)
            return frame.finalDamage
        }

        private fun requireCurrent(entity: Any): Frame = checkNotNull(current(entity))

        private fun current(entity: Any): Frame? = frames.peek()?.takeIf { it.entity === entity }
    }

    private fun sourceMob(): String = """
        package example;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.LivingEntity;
        import net.neoforged.neoforge.common.CommonHooks;
        public class SourceMob extends LivingEntity {
            @Override protected void actuallyHurt(DamageSource source, float damage) {
                if (!this.isInvulnerableTo(source)) {
                    this.damageContainers.peek().setNewDamage(damage);
                    damage = this.damageContainers.peek().getNewDamage();
                    if (damage <= 0.0F) return;
                    float f1 = damage;
                    this.damageContainers.peek().setNewDamage(f1);
                    f1 = CommonHooks.onLivingDamagePre(this, this.damageContainers.peek());
                    if (f1 > 10.0F) f1 = (float) (Math.log10(f1) * 20.0 - 10.0);
                    if (f1 != 0.0F) {
                        this.damageContainers.peek().setNewDamage(f1);
                        record(f1);
                        CommonHooks.onLivingDamagePost(this, this.damageContainers.peek());
                    }
                }
            }
            private void record(float amount) {}
        }
    """

    private fun hierarchySource(): String = """
        package example;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.LivingEntity;
        import net.neoforged.neoforge.common.CommonHooks;
        public class BaseMob extends LivingEntity {
            @Override protected void actuallyHurt(DamageSource source, float damage) {
                // keep-source-body
                if (!this.isInvulnerableTo(source)) {
                    this.damageContainers.peek().setNewDamage(damage);
                    float f1 = CommonHooks.onLivingDamagePre(this, this.damageContainers.peek());
                    if (f1 != 0.0F) {
                        this.damageContainers.peek().setNewDamage(f1);
                        record(f1);
                        CommonHooks.onLivingDamagePost(this, this.damageContainers.peek());
                    }
                }
            }
            protected void record(float amount) {}
        }
        class ChildMob extends BaseMob {
            @Override protected void actuallyHurt(DamageSource source, float damage) {
                int serverLevel = 1;
                int serverLevel2 = 2;
                super.actuallyHurt(source, damage);
                if (!this.isInvulnerableTo(source)) {
                    this.damageContainers.peek().setNewDamage(damage);
                    float f1 = CommonHooks.onLivingDamagePre(this, this.damageContainers.peek());
                    if (f1 != 0.0F) {
                        this.damageContainers.peek().setNewDamage(f1);
                        record(f1 + serverLevel + serverLevel2);
                        CommonHooks.onLivingDamagePost(this, this.damageContainers.peek());
                    }
                }
            }
        }
    """

    private fun aliasMob(): String = """
        package example;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.LivingEntity;
        import net.neoforged.neoforge.common.CommonHooks;
        import net.neoforged.neoforge.common.damagesource.DamageContainer;
        public class AliasMob extends LivingEntity {
            @Override protected void actuallyHurt(DamageSource source, float damage) {
                DamageContainer container = this.damageContainers.peek();
                if (!this.isInvulnerableTo(source)) {
                    container.setNewDamage(damage);
                    float f1 = CommonHooks.onLivingDamagePre(this, container);
                    if (f1 != 0.0F) {
                        container.setNewDamage(f1);
                        CommonHooks.onLivingDamagePost(this, container);
                    }
                }
            }
        }
    """

    private fun replayMob(): String = """
        package example;
        import net.minecraft.world.damagesource.DamageSource;
        import net.minecraft.world.entity.LivingEntity;
        import net.neoforged.neoforge.common.CommonHooks;
        public class ReplayMob extends LivingEntity {
            @Override protected void actuallyHurt(DamageSource source, float damage) {
                if (!this.isInvulnerableTo(source)) {
                    this.damageContainers.peek().setNewDamage(damage);
                    float f1 = CommonHooks.onLivingDamagePre(this, this.damageContainers.peek());
                    if (f1 != 0.0F) {
                        this.damageContainers.peek().setNewDamage(f1);
                        CommonHooks.onLivingDamagePost(this, this.damageContainers.peek());
                    }
                }
            }
            void replay(DamageSource source, float damage) { this.actuallyHurt(source, damage); }
        }
    """

    private fun sourceApi(): Map<String, String> = mapOf(
        "net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel {}
        """,
        "net/minecraft/world/damagesource/DamageSource.java" to """
            package net.minecraft.world.damagesource;
            public class DamageSource {}
        """,
        "net/neoforged/neoforge/common/damagesource/DamageContainer.java" to """
            package net.neoforged.neoforge.common.damagesource;
            public class DamageContainer {
                private float damage;
                public void setNewDamage(float value) { damage = value; }
                public float getNewDamage() { return damage; }
                public void captureInflictedDamage() {}
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import java.util.Stack;
            import net.minecraft.world.damagesource.DamageSource;
            import net.neoforged.neoforge.common.damagesource.DamageContainer;
            public class LivingEntity {
                protected Stack<DamageContainer> damageContainers = new Stack<>();
                protected boolean isInvulnerableTo(DamageSource source) { return false; }
                protected void actuallyHurt(DamageSource source, float damage) {}
            }
        """,
        "net/neoforged/neoforge/common/CommonHooks.java" to """
            package net.neoforged.neoforge.common;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.common.damagesource.DamageContainer;
            public final class CommonHooks {
                public static float onLivingDamagePre(LivingEntity entity, DamageContainer container) { return container.getNewDamage(); }
                public static void onLivingDamagePost(LivingEntity entity, DamageContainer container) {}
            }
        """
    )
}
