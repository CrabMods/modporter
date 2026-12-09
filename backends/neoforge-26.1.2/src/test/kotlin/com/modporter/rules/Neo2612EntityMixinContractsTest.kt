package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityMixinContracts
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Neo2612EntityMixinContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, text: String) =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private data class BoundFixture(
        val root: Path,
        val api: Path,
        val units: List<CompilationUnit>,
        val mixins: Neo2612GeneratedMixins,
        val planner: Neo2612EntityMixinContracts
    ) {
        fun printed(): List<String> = units.map { unit ->
            LexicalPreservingPrinter.print(unit).also { assertPrintMatches(unit, it) }
        }
    }

    private fun setup(name: String, sources: Map<String, String>): BoundFixture {
        val root = temp.resolve(name).createDirectories()
        root.resolve("gradle.properties").writeText("mod_id=example\n")
        val api = root.resolve("api")
        val src = root.resolve("src/main/java")
        apiStubs().forEach { (rel, text) -> put(api, rel, text) }
        val files = sources.map { (rel, text) -> put(src, rel, text) }

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(src, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        val mixins = Neo2612GeneratedMixins()
        val planner = Neo2612EntityMixinContracts(root, units, mixins)
        return BoundFixture(root, api, units, mixins, planner)
    }

    @Test fun `entity fluid mixin rewrites shadows and injects and generated helper updates Tracker via nestmate lookup`() {
        val fluidMixin = """
            package example.mixin;
            import net.minecraft.world.entity.Entity;
            import net.neoforged.neoforge.fluids.FluidType;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Entity.class)
            public abstract class FluidMixin {
                @Shadow(remap = false) protected abstract void setFluidTypeHeight(FluidType type, double height);
                @Shadow(remap = false) private FluidType forgeFluidTypeOnEyes;
                @Inject(method = "updateFluidHeightAndDoFluidPushing()V", at = @At("RETURN"), remap = false)
                private void example${'$'}fluidHeight(CallbackInfo ci) {
                    setFluidTypeHeight(FluidType.WATER, 0.75D);
                }
                @Inject(method = "updateFluidOnEyes", at = @At("RETURN"))
                private void example${'$'}fluidEyes(CallbackInfo ci) {
                    if (!forgeFluidTypeOnEyes.isAir()) return;
                    forgeFluidTypeOnEyes = FluidType.WATER;
                }
            }
        """
        val fixture = setup("entity-fluid", mapOf("example/mixin/FluidMixin.java" to fluidMixin))
        fixture.units.forEach { fixture.planner.plan(it).forEach { action -> action() } }
        val printed = fixture.printed().single()
        assertFalse(printed.contains("@Shadow"), printed)
        assertFalse(printed.contains("updateFluidHeightAndDoFluidPushing"), printed)
        assertFalse(printed.contains("updateFluidOnEyes"), printed)
        assertContains(printed, "LegacyEntityFluidInteraction.setFluidTypeHeight((net.minecraft.world.entity.Entity) (Object) this, FluidType.WATER, 0.75D)")
        assertContains(printed, "if (!com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteraction.getEyeFluidType((net.minecraft.world.entity.Entity) (Object) this).isAir()) return;")
        assertContains(printed, "com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteraction.setEyeFluidType((net.minecraft.world.entity.Entity) (Object) this, FluidType.WATER);")
        assertContains(printed, "method = \"updateFluidInteraction()Z\"")
        assertContains(printed, "Lnet/minecraft/world/entity/EntityFluidInteraction;update(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;)V")
        assertContains(printed, "org.spongepowered.asm.mixin.Unique")

        val generated = fixture.planner.generated()
        assertEquals(3, generated.size)
        generated.forEach { (path, content) -> path.parent.createDirectories(); path.writeText(content) }
        val registered = fixture.mixins.registered(fixture.root)
        assertEquals(4, registered.size)
        val interactionMixin = registered.single { it.name == "LegacyEntityFluidInteractionMixin" }
        assertEquals("net.minecraft.world.entity.EntityFluidInteraction", interactionMixin.target)
        assertContains(interactionMixin.source, "MethodHandles.lookup()")
        assertTrue(registered.any { it.name == "LegacyEntityBaseTickLavaMixin" && it.target == "net.minecraft.world.entity.Entity" })
        assertTrue(registered.any { it.name == "LegacyLavaFluidBaseTickDedupeMixin" && it.target == "net.minecraft.world.level.material.LavaFluid" })
        assertTrue(registered.any { it.name == "LegacyLavaCauldronBaseTickDedupeMixin" && it.target == "net.minecraft.world.level.block.LavaCauldronBlock" })

        // Verify runtime nestmate MethodHandles.Lookup path against a synthetic EntityFluidInteraction$Tracker.
        val runtime = temp.resolve("fluid-runtime").createDirectories()
        val runtimeInputs = linkedMapOf(
            "net/neoforged/neoforge/fluids/FluidType.java" to """
                package net.neoforged.neoforge.fluids;
                public class FluidType {
                    public static final FluidType EMPTY = new FluidType(true);
                    public static final FluidType WATER = new FluidType(false);
                    private final boolean air;
                    public FluidType(boolean air) { this.air = air; }
                    public boolean isAir() { return air; }
                }
            """,
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    private final EntityFluidInteraction interaction = new EntityFluidInteraction();
                    public EntityFluidInteraction getFluidInteraction() { return interaction; }
                }
            """,
            "net/minecraft/world/entity/EntityFluidInteraction.java" to """
                package net.minecraft.world.entity;
                import java.lang.invoke.MethodHandles;
                import java.util.HashMap;
                import java.util.Map;
                import net.neoforged.neoforge.fluids.FluidType;
                public class EntityFluidInteraction implements com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteractionAccess {
                    private final Map<FluidType, Object> trackerByFluid = new HashMap<>();
                    private EntityFluidInteraction.Tracker getTrackerFor(FluidType fluid) {
                        return (EntityFluidInteraction.Tracker) trackerByFluid.computeIfAbsent(fluid, k -> new Tracker());
                    }
                    public double getFluidHeight(FluidType fluid) {
                        Tracker t = (Tracker) trackerByFluid.get(fluid);
                        return t == null ? 0.0D : t.height;
                    }
                    public FluidType getFirstEyeInFluid() {
                        for (Map.Entry<FluidType, Object> e : trackerByFluid.entrySet()) {
                            if (((Tracker) e.getValue()).eyesInside) return e.getKey();
                        }
                        return FluidType.EMPTY;
                    }
                    @Override
                    public void modporter${'$'}setFluidTypeHeight(FluidType type, double height) {
                        com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteraction.applyHeight(
                            this, trackerByFluid, MethodHandles.lookup(), type, height);
                    }
                    @Override
                    public FluidType modporter${'$'}setEyeFluidType(FluidType type) {
                        return com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteraction.applyEyeFluid(
                            this, trackerByFluid, MethodHandles.lookup(), type);
                    }
                    private static class Tracker {
                        private double height;
                        private boolean eyesInside;
                        private int idleTicks = 5;
                    }
                }
            """,
            "com/modporter/generated/example/v2612/entityfluid/LegacyEntityFluidInteractionAccess.java" to
                generated.values.single { "interface LegacyEntityFluidInteractionAccess" in it },
            "com/modporter/generated/example/v2612/entityfluid/LegacyEntityFluidInteraction.java" to
                generated.values.single { "class LegacyEntityFluidInteraction " in it },
            "probe/Driver.java" to """
                package probe;
                import net.minecraft.world.entity.Entity;
                import net.neoforged.neoforge.fluids.FluidType;
                import com.modporter.generated.example.v2612.entityfluid.LegacyEntityFluidInteraction;
                public class Driver {
                    public static String run() {
                        Entity e = new Entity();
                        LegacyEntityFluidInteraction.setFluidTypeHeight(e, FluidType.WATER, 0.85D);
                        FluidType before = LegacyEntityFluidInteraction.getEyeFluidType(e);
                        FluidType set = LegacyEntityFluidInteraction.setEyeFluidType(e, FluidType.WATER);
                        FluidType after = LegacyEntityFluidInteraction.getEyeFluidType(e);
                        return before.isAir() + ":" + e.getFluidInteraction().getFluidHeight(FluidType.WATER) + ":" + (set == FluidType.WATER) + ":" + (!after.isAir());
                    }
                }
            """
        )
        val paths = runtimeInputs.map { (rel, text) -> put(runtime, rel, text).toString() }
        val classes = runtime.resolve("classes").createDirectories()
        val err = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, err, err,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), err.toString())
        val trace = URLClassLoader(arrayOf(classes.toUri().toURL()), null).use {
            it.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
        assertEquals("true:0.85:true:true", trace)
    }

    @Test fun `humanoid model setupAnim mixin retargets to HumanoidRenderState and captures LivingEntity`() {
        val modelMixin = """
            package example.mixin;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(HumanoidModel.class)
            public abstract class SitMixin {
                @Shadow @Final public ModelPart rightLeg;
                @Inject(method = "Lnet/minecraft/client/model/HumanoidModel;setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
                        at = @At("TAIL"), cancellable = true, require = 1)
                private void example${'$'}sit(LivingEntity entity, float swing, float speed, float age, float yaw, float pitch, CallbackInfo ci) {
                    rightLeg.xRot = -1.5F;
                }
            }
        """
        val fixture = setup("humanoid-setup", mapOf("example/mixin/SitMixin.java" to modelMixin))
        fixture.units.forEach { fixture.planner.plan(it).forEach { action -> action() } }
        val printed = fixture.printed().single()
        assertFalse(printed.contains("setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V"), printed)
        assertContains(printed, "method = \"setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V\"")
        assertContains(printed, "at = @org.spongepowered.asm.mixin.injection.At(\"TAIL\")")
        assertContains(printed, "cancellable = true, require = 1")
        assertContains(printed, "modporterState.getRenderData(com.modporter.generated.example.v2612.client.entity.LegacyHumanoidSetupAnim.ENTITY_KEY)")
        assertContains(printed, "modporterState.walkAnimationPos, modporterState.walkAnimationSpeed, modporterState.ageInTicks, modporterState.yRot, modporterState.xRot, modporterCi")

        val generated = fixture.planner.generated().entries.single()
        assertContains(generated.value, "Identifier.fromNamespaceAndPath(\"example\", \"humanoid_render_entity\")")
        val registered = fixture.mixins.registered(fixture.root).single()
        assertEquals("net.minecraft.client.renderer.entity.LivingEntityRenderer", registered.target)
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, registered.side)
        assertContains(registered.source, "LegacyHumanoidSetupAnim.ENTITY_KEY")
    }

    @Test fun `unsupported HEAD entity fluid injection refuses before mutation`() {
        val headMixin = """
            package example.mixin;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Entity.class)
            public abstract class BadFluidMixin {
                @Inject(method = "updateFluidOnEyes", at = @At("HEAD"))
                private void bad(CallbackInfo ci) {}
            }
        """
        assertFailsWith<IllegalArgumentException> {
            setup("head-fluid", mapOf("example/mixin/BadFluidMixin.java" to headMixin))
        }
    }

    @Test fun `entity subclass overriding lavaHurt emits baseTick lava dispatch and dedupe mixins`() {
        val customMob = """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            public class LavaTrackMob extends LivingEntity {
                public int lavaCalls = 0;
                @Override
                public void lavaHurt() {
                    lavaCalls++;
                }
            }
        """
        val fixture = setup("lava-hurt-override", mapOf("example/LavaTrackMob.java" to customMob))
        val generated = fixture.planner.generated()
        assertEquals(1, generated.size)
        assertContains(generated.values.single(), "interface LegacyEntityBaseTickLavaAccess")
        val registered = fixture.mixins.registered(fixture.root)
        assertEquals(3, registered.size)
        assertTrue(registered.all { it.side == Neo2612GeneratedMixins.Side.COMMON })
        val entityMixin = registered.single { it.name == "LegacyEntityBaseTickLavaMixin" }
        assertContains(entityMixin.source, "getFluidFallDistanceModifier")
        assertContains(entityMixin.source, "this.lavaIgnite();")
        assertContains(entityMixin.source, "this.lavaHurt();")
        val lavaFluidMixin = registered.single { it.name == "LegacyLavaFluidBaseTickDedupeMixin" }
        assertContains(lavaFluidMixin.source, "modporter${'$'}hasBaseTickLavaDispatched")
        val cauldronMixin = registered.single { it.name == "LegacyLavaCauldronBaseTickDedupeMixin" }
        assertContains(cauldronMixin.source, "modporter${'$'}hasBaseTickLavaDispatched")
    }

    private fun apiStubs(): Map<String, String> = mapOf(
        "net/neoforged/neoforge/fluids/FluidType.java" to "package net.neoforged.neoforge.fluids; public class FluidType { public static final FluidType WATER = new FluidType(); public boolean isAir() { return false; } }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> {}",
        "net/minecraft/client/model/geom/ModelPart.java" to "package net.minecraft.client.model.geom; public class ModelPart { public float xRot; }",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }",
        "org/spongepowered/asm/mixin/Shadow.java" to "package org.spongepowered.asm.mixin; public @interface Shadow { boolean remap() default true; }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; boolean remap() default true; boolean cancellable() default false; int require() default -1; }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }"
    )
}
