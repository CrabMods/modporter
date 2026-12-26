package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612AvatarModelFlow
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
        val planner: Neo2612EntityMixinContracts,
        val flow: Neo2612AvatarModelFlow
    ) {
        fun printed(): List<String> = units.map { unit ->
            LexicalPreservingPrinter.print(unit).also { assertPrintMatches(unit, it) }
        }
    }

    private fun setup(name: String, sources: Map<String, String>, clientMixins: List<String> = emptyList()): BoundFixture {
        val root = temp.resolve(name).createDirectories()
        root.resolve("gradle.properties").writeText("mod_id=example\n")
        if (clientMixins.isNotEmpty()) {
            val entries = clientMixins.joinToString(",") { "\"$it\"" }
            put(root, "src/main/resources/test.mixins.json", """{"package":"example","client":[$entries]}""")
        }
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
        val flow = Neo2612AvatarModelFlow(units, solver)
        val planner = Neo2612EntityMixinContracts(root, units, mixins, avatarModelFlow = flow)
        return BoundFixture(root, api, units, mixins, planner, flow)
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
                @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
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
        assertContains(printed, "modporterState.getRenderData(com.modporter.generated.example.v2612.client.entity.LegacyHumanoidSetupAnim.ENTITY_KEY)")
        assertContains(printed, "modporterState.walkAnimationPos, modporterState.walkAnimationSpeed, modporterState.ageInTicks, modporterState.yRot, modporterState.xRot, modporterCi")

        val generated = fixture.planner.generated().entries.single()
        assertContains(generated.value, "Identifier.fromNamespaceAndPath(\"example\", \"humanoid_render_entity\")")
        val registered = fixture.mixins.registered(fixture.root).single()
        assertEquals("net.minecraft.client.renderer.entity.LivingEntityRenderer", registered.target)
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, registered.side)
        assertContains(registered.source, "LegacyHumanoidSetupAnim.ENTITY_KEY")
    }

    @Test fun `owner qualified player hooks preserve cancellation and reject mixed selector lists`() {
        val modelHook = """
            package example.mixin;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(PlayerModel.class)
            abstract class AvatarMixin {
                @Inject(method = "Lnet/minecraft/client/model/PlayerModel;setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
                    at = @At("HEAD"), cancellable = true, require = 1)
                private void before(LivingEntity entity, float walk, float speed, float age, float yaw, float pitch, CallbackInfo ci) {
                    ci.cancel();
                }
            }
        """
        val rendererHook = """
            package example.mixin;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(value = {PlayerRenderer.class}, priority = 1010)
            abstract class RendererMixin {
                @Inject(method = "Lnet/minecraft/client/renderer/entity/player/PlayerRenderer;setupRotations(Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;FFFF)V",
                    at = @At("HEAD"), cancellable = true, require = 1)
                private void before(LivingEntity entity, PoseStack pose, float age, float yaw, float partial, float scale, CallbackInfo ci) {
                    ci.cancel();
                }
            }
        """
        val fixture = setup("avatar-owners", mapOf(
            "example/mixin/AvatarMixin.java" to modelHook,
            "example/mixin/RendererMixin.java" to rendererHook
        ))
        fixture.units.forEach { fixture.planner.plan(it).forEach { action -> action() } }
        val (model, renderer) = fixture.printed()
        assertContains(model, "setupAnim(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V")
        assertContains(renderer, "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V")
        assertContains(renderer, "net.minecraft.client.renderer.entity.player.AvatarRenderer.class")
        assertContains(renderer, "priority = 1010")
        assertFalse(renderer.contains("@Mixin(PlayerRenderer.class)"))
        assertFalse(renderer.contains("import net.minecraft.client.renderer.entity.player.PlayerRenderer;"))
        val mixedRenderer = rendererHook.replace("{PlayerRenderer.class}", "{PlayerRenderer.class, LivingEntity.class}")
        val rendererFailure = assertFailsWith<IllegalArgumentException> {
            setup("avatar-mixed-renderer-owners", mapOf("example/mixin/RendererMixin.java" to mixedRenderer))
        }
        assertContains(rendererFailure.message.orEmpty(), "one literal source PlayerRenderer mixin target")
        assertContains(renderer, "modporterState.partialTick, modporterScale, modporterCi")
        assertFalse(renderer.contains("getGameTimeDeltaPartialTick"))
        for (printed in listOf(model, renderer)) {
            assertContains(printed, "cancellable = true")
            assertContains(printed, "require = 1")
            assertContains(printed, "ci.cancel()")
            assertContains(printed, "modporterCi")
        }

        val mixed = modelHook.replace("method = \"", "method = {\"unrelated\", \"")
            .replace("FFFFF)V\",", "FFFFF)V\"},")
        val failure = assertFailsWith<IllegalArgumentException> {
            setup("avatar-mixed-selectors", mapOf("example/mixin/AvatarMixin.java" to mixed))
        }
        assertContains(failure.message.orEmpty(), "mixes setupAnim with another target")
    }

    @Test fun `unused private player ear shadow is removed but referenced or unfamiliar ones refuse`() {
        val modelHook = """
            package example.mixin;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(PlayerModel.class)
            abstract class EarMixin {
                @Shadow @Final private ModelPart ear;
                @Shadow @Final private boolean slim;
                @Inject(method = "setupAnim", at = @At("TAIL"))
                private void after(LivingEntity entity, float walk, float speed, float age, float yaw, float pitch, CallbackInfo ci) {}
            }
        """
        val source = "example/mixin/EarMixin.java"
        val fixture = setup("avatar-untouched-ear", mapOf(source to modelHook))
        fixture.units.forEach { fixture.planner.plan(it).forEach { action -> action() } }
        val (model) = fixture.printed()
        assertFalse(model.contains("ModelPart ear"))
        assertContains(model, "boolean slim")
        assertContains(model, "AvatarRenderState")
        assertTrue(fixture.planner.notes().any { it.section == "Unused player model ear shadow retired" })

        for ((index, bad) in listOf(
            modelHook.replace("CallbackInfo ci) {}", "CallbackInfo ci) { this.ear.xRot++; }"),
            modelHook.replace("private ModelPart ear;", "public ModelPart ear;"),
            modelHook.replace("private ModelPart ear;", "private ModelPart ear, extra;")
        ).withIndex()) {
            val failure = assertFailsWith<IllegalArgumentException> {
                setup("avatar-ear-reject-$index", mapOf(source to bad))
            }
            assertContains(failure.message.orEmpty(), "Cannot discard")
        }
        val reflected = assertFailsWith<IllegalArgumentException> {
            setup("avatar-ear-reflection", mapOf(source to modelHook,
                "example/Reflective.java" to "package example; class Reflective { String field = \"ear\"; }"))
        }
        assertContains(reflected.message.orEmpty(), "referenced @Shadow")
    }

    @Test fun `avatar model identity and state travel together without translating unrelated models`() {
        val hook = """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(PlayerModel.class)
            abstract class ModelBridge<T extends LivingEntity> extends HumanoidModel<T> {
                private PoseWork work;
                ModelBridge(ModelPart part) { super(part); }
                @Inject(method = "Lnet/minecraft/client/model/PlayerModel;setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
                    at = @At("HEAD"), cancellable = true)
                protected void before(T entity, float walk, float speed, float age, float yaw, float pitch, CallbackInfo ci) {
                    PlayerModel model = (PlayerModel) (Object) this;
                    work = new PoseWork(model, age);
                    if (age < 0) ci.cancel();
                }
                @Inject(method = "setupAnim", at = @At("TAIL"))
                protected void after(T entity, float walk, float speed, float age, float yaw, float pitch, CallbackInfo ci) {
                    if (work != null) Look.use(work);
                    work = null;
                }
            }
        """
        val storage = """
            package example;
            import net.minecraft.client.model.PlayerModel;
            final class PoseWork {
                private final PlayerModel model;
                private final float age;
                PoseWork(PlayerModel model, float age) { this.model = model; this.age = age; }
                public PlayerModel raw() { return model; }
                void rotate() { model.head.xRot = age; }
            }
        """
        val reader = """
            package example;
            final class Look {
                static float use(PoseWork x) {
                    x.rotate();
                    return x.raw().rightArmPose.isTwoHanded() ? x.raw().attackTime : x.raw().getHead().xRot;
                }
            }
        """
        val untouched = """
            package example;
            import net.minecraft.client.model.PlayerModel;
            interface Legacy { PlayerModel ownModel(); }
        """
        val inputs = linkedMapOf("example/ModelBridge.java" to hook, "example/PoseWork.java" to storage,
            "example/Look.java" to reader, "example/Legacy.java" to untouched)
        val fixture = setup("avatar-model-flow", inputs)
        assertTrue(fixture.flow.ownsPlayerModel(fixture.units[1]))
        assertFalse(fixture.flow.ownsPlayerModel(fixture.units[3]))
        assertEquals(3, fixture.flow.claimedNodes().size)
        fixture.units.forEach { unit ->
            fixture.planner.plan(unit).forEach { it() }
            fixture.flow.plan(unit).forEach { it() }
        }
        val (migratedMixin, migratedStorage, migratedReader, other) = fixture.printed()
        assertContains(migratedMixin, "HumanoidModel<net.minecraft.client.renderer.entity.state.AvatarRenderState>")
        assertContains(migratedMixin, "new PoseWork(model, age, modporterAvatarFrame)")
        assertContains(migratedMixin, "modporterCi, modporterState")
        assertContains(migratedMixin, "cancellable = true")
        assertContains(migratedMixin, "ci.cancel()")
        assertContains(migratedMixin, "Look.use(work)")
        assertContains(migratedStorage, "import net.minecraft.client.model.player.PlayerModel;")
        assertContains(migratedStorage, "this.modporterAvatarFrame = modporterAvatarFrame")
        assertContains(migratedStorage, "return this.modporterAvatarFrame.attackTime")
        assertContains(migratedStorage, "return this.modporterAvatarFrame.rightArmPose")
        assertContains(migratedStorage, "model.head.xRot = age")
        assertContains(migratedReader, "x.modporter\$state_attackTime()")
        assertContains(migratedReader, "x.modporter\$state_rightArmPose().isTwoHanded()")
        assertContains(migratedReader, "x.raw().getHead().xRot")
        assertContains(other, "import net.minecraft.client.model.PlayerModel;")

        for ((i, invalid) in listOf(
            reader.replace("x.rotate();", "x.rotate(); x.raw().attackTime++;"),
            reader.replace("x.rotate();", "x.rotate(); (x.raw().attackTime)++;"),
            reader.replace("x.rotate();", "x.rotate(); Object escaped = x.raw();"),
            reader.replace("x.rotate();", "x.rotate(); new PoseWork(null, 0);")
        ).withIndex()) {
            val error = assertFailsWith<IllegalArgumentException> {
                setup("avatar-flow-reject-$i", inputs + ("example/Look.java" to invalid))
            }
            assertTrue(error.message.orEmpty().contains("ModelBridge#before"), error.toString())
        }
        val nonFinal = storage.replace("final class PoseWork", "class PoseWork")
        val subclass = "package example; class OtherPose extends PoseWork { OtherPose() { super(null, 0); } }"
        val extensionError = assertFailsWith<IllegalArgumentException> {
            setup("avatar-flow-reject-subclass", inputs + mapOf(
                "example/PoseWork.java" to nonFinal, "example/OtherPose.java" to subclass))
        }
        assertContains(extensionError.message.orEmpty(), "subclassing the native model storage")
        val dynamic = "package example; class ReflectivePose { Object query(PoseWork x) { return x.getClass().getDeclaredMethods(); } }"
        val reflectionError = assertFailsWith<IllegalArgumentException> {
            setup("avatar-flow-reject-reflection", inputs + ("example/ReflectivePose.java" to dynamic))
        }
        assertContains(reflectionError.message.orEmpty(), "potential reflection")
    }

    @Test fun `deny-only nameplate keeps native event precedence and runs once per route`() {
        val policy = """
            package example;
            import net.minecraft.client.model.EntityModel;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            import example.Veto;
            @Mixin(LivingEntityRenderer.class)
            public abstract class LegacyNametag<T extends LivingEntity, M extends EntityModel<T>> extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                protected LegacyNametag(EntityRendererProvider.Context ctx) { super(ctx); }
                @Inject(method = "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;)Z", at = @At("HEAD"), cancellable = true)
                protected void decide(T entity, CallbackInfoReturnable<Boolean> call) {
                    Veto.note("source-check");
                    if (!Veto.hidden(entity)) return;
                    Veto.note("source-deny");
                    call.setReturnValue(false);
                }
            }
        """
        val evidence = """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            public final class Veto {
                public static final java.util.List<String> EVENTS = new java.util.ArrayList<>();
                public static void note(String item) { EVENTS.add(item); }
                public static boolean hidden(LivingEntity entity) { return entity.hidden; }
            }
        """
        val source = "example/LegacyNametag.java"
        val fixture = setup("nameplate-veto", linkedMapOf(source to policy, "example/Veto.java" to evidence),
            clientMixins = listOf("LegacyNametag"))
        // Compare the body itself, independently of the host printer's line ending.
        val original = fixture.units.first().getType(0).asClassOrInterfaceDeclaration().methods.single().body.orElseThrow().clone()
        fixture.units.forEach { unit -> fixture.planner.plan(unit).forEach { it() } }
        val (retired, state) = fixture.printed()
        assertFalse(retired.contains("@Mixin") || retired.contains("@Inject") || retired.contains("extends EntityRenderer") || retired.contains("decide("))
        val generatedVeto = fixture.planner.generated().entries.single { it.key.fileName.toString() == "LegacyLivingNameVisibilityVeto.java" }
        val helper = generatedVeto.value
        assertEquals(original, com.github.javaparser.StaticJavaParser.parse(helper).getType(0).asClassOrInterfaceDeclaration().methods.single().body.orElseThrow())
        assertContains(helper, "public static void decide(")
        assertFalse(helper.contains("package example;"), "Helper must live outside the source mixin package")
        assertEquals(setOf("LegacyNametag"), fixture.mixins.retired(fixture.root).getValue("test.mixins.json"))
        val sources = fixture.mixins.registered(fixture.root)
        assertEquals(2, sources.size)
        assertTrue(sources.all { it.side == Neo2612GeneratedMixins.Side.CLIENT })
        val living = sources.single { it.name == "LegacyLivingNameVisibilityMixin" }.source
        val avatar = sources.single { it.name == "LegacyAvatarNameVisibilityMixin" }.source
        assertTrue(living.startsWith("// SPDX-License-Identifier: Apache-2.0"), living)
        assertTrue(avatar.startsWith("// SPDX-License-Identifier: Apache-2.0"), avatar)
        assertContains(living, "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;D)Z")
        assertContains(living, "if ((Object) this instanceof net.minecraft.client.renderer.entity.player.AvatarRenderer<?>) return;")
        assertContains(avatar, "shouldShowName(Lnet/minecraft/world/entity/Avatar;D)Z")
        assertFalse(avatar.contains("instanceof"))
        assertTrue(sources.all { it.source.contains("com.modporter.generated.example.v2612.client.entity.LegacyLivingNameVisibilityVeto.decide(entity, callback)") })
        assertTrue(sources.all { !it.source.contains("example.LegacyNametag") })
        assertTrue(sources.all { !it.source.contains("CanRender") })

        val exactPrivateBody = { sourceText: String ->
            val c = com.github.javaparser.StaticJavaParser.parse(sourceText.replace("@PACKAGE@", "evidence"))
            val m = c.getType(0).asClassOrInterfaceDeclaration().methods.single()
            m.annotations.clear(); m.toString()
        }
        // Java model of the proven native edges: explicit event -> bypass; default -> outer dispatch;
        // avatar fall-through enters its own living super then possibly allows a native exception.
        // Use the actual emitted method bodies, not a rewritten duplicate.
        val model = """
            package example;
            public final class Routes {
                public static class Living {
                    ${exactPrivateBody(living)}
                    protected boolean living(net.minecraft.world.entity.LivingEntity entity) {
                        var cb = new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean>();
                        modporter${'$'}vetoName(entity, 12d, cb);
                        if (cb.value != null) return cb.value;
                        Veto.note("native-living");
                        return true;
                    }
                    public boolean draw(net.minecraft.world.entity.LivingEntity entity, String event) {
                        return switch(event) { case "TRUE" -> true; case "FALSE" -> false; default -> living(entity); };
                    }
                }
                public static class Avatar extends net.minecraft.client.renderer.entity.player.AvatarRenderer<net.minecraft.world.entity.Avatar> {
                    ${exactPrivateBody(avatar)}
                    public boolean draw(net.minecraft.world.entity.Avatar entity, String event) {
                        if (event.equals("TRUE")) return true;
                        if (event.equals("FALSE")) return false;
                        var cb = new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean>();
                        modporter${'$'}vetoName(entity, 12d, cb);
                        if (cb.value != null) return cb.value;
                        Veto.note("native-avatar");
                        return living(entity) || true;
                    }
                }
            }
        """
        val generatedRoot = fixture.root.resolve("nameplateHarness")
        val files = listOf(
            put(generatedRoot, source, retired),
            put(generatedRoot, "com/modporter/generated/example/v2612/client/entity/LegacyLivingNameVisibilityVeto.java", helper),
            put(generatedRoot, "example/Veto.java", state),
            put(generatedRoot, "example/Routes.java", model),
            put(generatedRoot, "net/minecraft/client/renderer/entity/player/AvatarRenderer.java",
                "package net.minecraft.client.renderer.entity.player; public class AvatarRenderer<T> extends example.Routes.Living {}")
        ) + Files.walk(fixture.api).use { stream -> stream.filter { it.extension == "java" }.toList() }
        val out = fixture.root.resolve("nameplateClasses").createDirectories()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "-d", out.toString(), *files.map { it.toString() }.toTypedArray()))
        URLClassLoader(arrayOf(out.toUri().toURL()), null).use { loader ->
            val names = loader.loadClass("example.Veto").getField("EVENTS").get(null) as MutableList<*>
            for ((kind, typeName) in listOf("Living" to "LivingEntity", "Avatar" to "Avatar")) {
                val renderer = loader.loadClass("example.Routes\$$kind")
                val entityType = loader.loadClass("net.minecraft.world.entity.$typeName")
                val call = renderer.getMethod("draw", entityType, String::class.java)
                val r = renderer.getConstructor().newInstance()
                val e = entityType.getConstructor().newInstance()
                val hidden = entityType.getField("hidden")
                fun verify(value: Boolean, event: String, result: Boolean, vararg order: String) {
                    hidden.setBoolean(e, value); names.clear()
                    assertEquals(result, call.invoke(r, e, event))
                    assertEquals(order.toList(), names.toList())
                }
                verify(true, "TRUE", true)
                verify(true, "FALSE", false)
                verify(true, "DEFAULT", false, "source-check", "source-deny")
                if (kind == "Avatar") verify(false, "DEFAULT", true, "source-check", "native-avatar", "native-living")
                else verify(false, "DEFAULT", true, "source-check", "native-living")
            }
        }
        val truePolicy = policy.replace("setReturnValue(false)", "setReturnValue(true)")
        val wrongValue = assertFailsWith<IllegalArgumentException> {
            setup("nameplate-true-refuses", linkedMapOf(source to truePolicy, "example/Veto.java" to evidence), clientMixins = listOf("LegacyNametag"))
        }
        assertContains(wrongValue.message.orEmpty(), "literal false")
        val exposed = policy.replace("call.setReturnValue(false);", "call.cancel();")
        assertFailsWith<IllegalArgumentException> {
            setup("nameplate-escaping-refuses", linkedMapOf(source to exposed, "example/Veto.java" to evidence), clientMixins = listOf("LegacyNametag"))
        }
    }

    @Test fun `jump veto runs once before stock movement or server accounting and leaves mobs alone`() {
        val hook = """
            package example;
            import example.Guard;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Player.class)
            public abstract class JumpMixin extends LivingEntity {
                protected JumpMixin(EntityType<? extends LivingEntity> type, Level level) {super(type,level);}
                @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
                private void deny(CallbackInfo callback) {
                    if (Guard.blockJump((Player) (Object) this)) callback.cancel();
                }
                @Inject(method = "someOtherHook", at = @At("HEAD"))
                private void untouched(CallbackInfo callback) {}
            }
        """
        val support = """
            package example;
            import net.minecraft.world.entity.player.Player;
            public class Guard {
                public static final java.util.List<String> TRACE = new java.util.ArrayList<>();
                public static boolean blockJump(Player player) { TRACE.add("veto"); return player.hidden; }
            }
        """
        val name = "example/JumpMixin.java"
        val fixture = setup("split-player-jump", linkedMapOf(name to hook, "example/Guard.java" to support))
        fixture.units.forEach { unit -> fixture.planner.plan(unit).forEach { it() } }
        val (migrated, guard) = fixture.printed()
        assertContains(migrated, "extends net.minecraft.world.entity.Avatar")
        assertContains(migrated, "someOtherHook")
        assertFalse(migrated.contains("jumpFromGround"))
        assertFalse(migrated.contains("void deny"))
        val generated = fixture.planner.generated().entries.single()
        assertContains(generated.value, "Guard.blockJump(modporterJumpPlayer)")
        assertTrue(generated.value.startsWith("// SPDX-License-Identifier: Apache-2.0"), generated.value)
        assertContains(generated.value, "callback.cancel()")
        val registered = fixture.mixins.registered(fixture.root)
        assertTrue(registered.all { it.side == Neo2612GeneratedMixins.Side.COMMON })
        val inherited = registered.single { it.name == "LegacyLivingPlayerJumpMixin" }.source
        val server = registered.single { it.name == "LegacyServerPlayerJumpMixin" }.source
        assertTrue(inherited.startsWith("// SPDX-License-Identifier: Apache-2.0"), inherited)
        assertTrue(server.startsWith("// SPDX-License-Identifier: Apache-2.0"), server)
        assertContains(inherited, "player instanceof net.minecraft.server.level.ServerPlayer")
        assertFalse(server.contains("instanceof"))
        val emittedJavaParser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration().setLanguageLevel(
                com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))
        fun method(text: String) = emittedJavaParser.parse(text.replace("@PACKAGE@", "evidence")).result.orElseThrow()
            .getType(0).asClassOrInterfaceDeclaration().methods.single().also { it.annotations.clear() }.toString()
        val files = linkedMapOf(
            "example/Guard.java" to guard,
            "com/modporter/generated/example/v2612/entity/LegacyPlayerJumpVeto.java" to generated.value,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity extends Entity {
                    public boolean hidden;
                    ${method(inherited)}
                    public void jump() {
                        var callback = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo();
                        modporter${'$'}playerJump(callback);
                        if (!callback.canceled) example.Guard.TRACE.add("motion");
                    }
                }
            """,
            "net/minecraft/world/entity/Avatar.java" to "package net.minecraft.world.entity; public class Avatar extends LivingEntity {}",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Avatar {}",
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.player.Player {
                    ${method(server)}
                    @Override public void jump() {
                        var callback = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo();
                        modporter${'$'}playerJump(callback);
                        if (!callback.canceled) {
                            super.jump();
                            example.Guard.TRACE.add("stat");
                            example.Guard.TRACE.add("exhaustion");
                        }
                    }
                }
            """,
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to
                "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public boolean canceled; public void cancel() { canceled = true; } }"
        )
        val sourceDir = fixture.root.resolve("jumpHarness")
        val all = files.map { (path, text) -> put(sourceDir, path, text) } + listOf(fixture.api.resolve("net/minecraft/world/entity/Entity.java"))
        val out = fixture.root.resolve("jumpHarnessClasses").createDirectories()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "-d", out.toString(), *all.map { it.toString() }.toTypedArray()))
        URLClassLoader(arrayOf(out.toUri().toURL()), null).use { loader ->
            val trace = loader.loadClass("example.Guard").getField("TRACE").get(null) as MutableList<*>
            fun exercise(type: String, hidden: Boolean, vararg expected: String) {
                val c = loader.loadClass(type)
                val e = c.getConstructor().newInstance()
                c.getField("hidden").setBoolean(e, hidden); trace.clear()
                c.getMethod("jump").invoke(e)
                assertEquals(expected.toList(), trace.toList())
            }
            exercise("net.minecraft.world.entity.LivingEntity", true, "motion")
            exercise("net.minecraft.world.entity.player.Player", true, "veto")
            exercise("net.minecraft.world.entity.player.Player", false, "veto", "motion")
            exercise("net.minecraft.server.level.ServerPlayer", true, "veto")
            exercise("net.minecraft.server.level.ServerPlayer", false, "veto", "motion", "stat", "exhaustion")
        }
        val foreign = hook.replace("Guard.blockJump((Player) (Object) this)", "Guard.blockJump(null)")
        val failure = assertFailsWith<IllegalArgumentException> {
            setup("jump-no-self-refuses", linkedMapOf(name to foreign, "example/Guard.java" to support))
        }
        assertContains(failure.message.orEmpty(), "native Player self-cast")
    }

    @Test fun `shared knockback sprint wrapper keeps only the attack call origin`() {
        val hook = """
            package example;
            import net.minecraft.world.entity.player.Player;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
            @Mixin(Player.class)
            public abstract class AttackMixin {
                @WrapWithCondition(method = "attack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;setSprinting(Z)V"))
                public boolean guard(Player actor, boolean sprint) {
                    return actor.allowSprint(sprint);
                }
            }
        """
        val path = "example/AttackMixin.java"
        val fixture = setup("attack-local-sprint", mapOf(path to hook))
        fixture.units.forEach { unit -> fixture.planner.plan(unit).forEach { it() } }
        val migrated = fixture.printed().single()
        assertContains(migrated, "attack(Lnet/minecraft/world/entity/Entity;)V")
        assertContains(migrated, "causeExtraKnockback(Lnet/minecraft/world/entity/Entity;FLnet/minecraft/world/phys/Vec3;)V")
        assertContains(migrated, "return actor.allowSprint(sprint);")
        assertFalse(migrated.contains("method = \"attack\""))
        val c = com.github.javaparser.StaticJavaParser.parse(migrated).getType(0).asClassOrInterfaceDeclaration()
        val members = c.members.joinToString("\n") { member ->
            member.annotations.clear()
            member.toString()
        }
        // Use emitted methods directly in a Java model of the verified bytecode call graph.
        // The generated wrapped operation on attack seeds exactly one helper entry.
        val nativePlayer = """
            package net.minecraft.world.entity.player;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.phys.Vec3;
            public class Player {
                public boolean approved;
                public final java.util.List<String> trace = new java.util.ArrayList<>();
                ${members}
                public boolean allowSprint(boolean sprint) {
                    trace.add("condition:" + sprint);
                    return approved;
                }
                public void attack(Entity target, float power, Vec3 delta, Runnable during) {
                    modporter${'$'}attackSprintOrigin(this, target, power, delta, args -> {
                        Player receiver = (Player) args[0];
                        receiver.shared((Entity) args[1], (Float) args[2], (Vec3) args[3], during);
                        return null;
                    });
                }
                public void shared(Entity target, float power, Vec3 delta, Runnable during) {
                    modporter${'$'}attackSprintScope(target, power, delta, args -> {
                        if (during != null) during.run();
                        if (modporter${'$'}attackSprintApply(this, false)) trace.add("write");
                        return null;
                    });
                }
                public static void exercise() {
                    var p = new Player();
                    var other = new Player();
                    var e = new Entity();
                    var d = new Vec3();
                    p.shared(e, 1f, d, null);
                    check(p.trace, "write");
                    p.trace.clear();
                    p.attack(e, 1f, d, null);
                    check(p.trace, "condition:false");
                    p.trace.clear();
                    p.approved = true;
                    p.attack(e, 1f, d, null);
                    check(p.trace, "condition:false", "write");
                    p.trace.clear();
                    p.approved = false;
                    p.attack(e, 1f, d, () -> {
                        p.shared(e, 1f, d, null);
                        other.shared(e, 1f, d, null);
                        p.attack(e, 1f, d, null);
                    });
                    check(p.trace, "write", "condition:false", "condition:false");
                    check(other.trace, "write");
                    p.trace.clear();
                    try {
                        p.attack(e, 1f, d, () -> { throw new IllegalStateException("expected"); });
                        throw new AssertionError("missing exception");
                    } catch (IllegalStateException expected) {
                        if (!expected.getMessage().equals("expected")) throw expected;
                    }
                    p.shared(e, 1f, d, null);
                    check(p.trace, "write");
                    if (modporter${'$'}attackSprintFrames.get() != null) throw new AssertionError("thread-local leaked");
                }
                static void check(java.util.List<String> have, String... expected) {
                    if (!have.equals(java.util.List.of(expected))) throw new AssertionError(have.toString());
                }
            }
        """
        val root = fixture.root.resolve("sprintHarness")
        val files = linkedMapOf(
            "net/minecraft/world/entity/player/Player.java" to nativePlayer,
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
            "com/llamalad7/mixinextras/injector/wrapoperation/Operation.java" to "package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<T> { T call(Object... args); }"
        ).map { (name, text) -> put(root, name, text) }
        val out = fixture.root.resolve("sprintHarnessClasses").createDirectories()
        assertEquals(0, requireNotNull(ToolProvider.getSystemJavaCompiler())
            .run(null, null, null, "-proc:none", "-d", out.toString(), *files.map { it.toString() }.toTypedArray()))
        URLClassLoader(arrayOf(out.toUri().toURL()), null).use { loader ->
            loader.loadClass("net.minecraft.world.entity.player.Player").getMethod("exercise").invoke(null)
        }
        val wrong = hook.replace("method = \"attack\"", "method = \"stabAttack\"")
        val error = assertFailsWith<IllegalArgumentException> { setup("sprint-refuse-foreign-origin", mapOf(path to wrong)) }
        assertContains(error.message.orEmpty(), "another call-site scope")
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
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public boolean hidden; protected LivingEntity(EntityType<?> t, net.minecraft.world.level.Level l) {} public LivingEntity() {} }",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { public boolean allowSprint(boolean sprint) { return true; } }",
        "net/minecraft/world/entity/Avatar.java" to "package net.minecraft.world.entity; public class Avatar extends LivingEntity {}",
        "net/minecraft/client/model/EntityModel.java" to "package net.minecraft.client.model; public class EntityModel<T> {}",
        "net/minecraft/client/renderer/entity/EntityRenderer.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderer<T> { protected EntityRenderer(EntityRendererProvider.Context c) {} }",
        "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to "package net.minecraft.client.renderer.entity; public interface EntityRendererProvider { class Context {} }",
        "net/minecraft/client/renderer/entity/LivingEntityRenderer.java" to "package net.minecraft.client.renderer.entity; public class LivingEntityRenderer {}",
        "net/minecraft/client/renderer/entity/RenderLayerParent.java" to "package net.minecraft.client.renderer.entity; public interface RenderLayerParent<T,M> {}",
        "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> { public enum ArmPose { EMPTY; public boolean isTwoHanded() { return false; } } public float attackTime; public ArmPose leftArmPose, rightArmPose; public net.minecraft.client.model.geom.ModelPart head; public HumanoidModel() {} public HumanoidModel(net.minecraft.client.model.geom.ModelPart part) {} public net.minecraft.client.model.geom.ModelPart getHead() { return head; } }",
        "net/minecraft/client/model/PlayerModel.java" to "package net.minecraft.client.model; public class PlayerModel<T> extends HumanoidModel<T> { private final net.minecraft.client.model.geom.ModelPart ear = null; }",
        "net/minecraft/client/renderer/entity/player/PlayerRenderer.java" to "package net.minecraft.client.renderer.entity.player; public class PlayerRenderer {}",
        "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
        "net/minecraft/client/model/geom/ModelPart.java" to "package net.minecraft.client.model.geom; public class ModelPart { public float xRot; }",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; int priority() default 1000; }",
        "org/spongepowered/asm/mixin/Final.java" to "package org.spongepowered.asm.mixin; public @interface Final {}",
        "org/spongepowered/asm/mixin/Shadow.java" to "package org.spongepowered.asm.mixin; public @interface Shadow { boolean remap() default true; }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; boolean remap() default true; boolean cancellable() default false; int require() default -1; }",
        "com/llamalad7/mixinextras/injector/v2/WrapWithCondition.java" to "package com.llamalad7.mixinextras.injector.v2; public @interface WrapWithCondition { String[] method(); org.spongepowered.asm.mixin.injection.At at(); }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<T> extends CallbackInfo { public T value; public void setReturnValue(T result) { value=result; } }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }"
    )
}
