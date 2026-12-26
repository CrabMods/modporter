// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityRendering
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612LivingRenderHeads
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Neo2612LivingRenderHeadsTest {
    @TempDir
    lateinit var temp: Path

    private val legacySelector =
        "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"
    private val callbackInterface = "com.modporter.generated.example.v2612.client.entity.LegacyLivingRenderHead"
    private val callbackMethod = "modporter\$example\$livingRenderHead"

    @Test
    fun `typed render HEAD injector becomes a source-owned callback with native and legacy entry hooks`() {
        val fixture = fixture("positive")
        val unit = fixture.unit("example.LivingHeadMixin")
        val handler = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "onRender" }
        val other = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "otherHead" }
        val originalBody = handler.body.orElseThrow()
        val originalStatements = originalBody.statements.toList()
        val originalParameters = handler.parameters.toList()
        val originalOther = other.clone()

        val actions = fixture.rendering.plan(unit) + fixture.heads.plan(unit)
        assertTrue(actions.isNotEmpty())
        actions.forEach { it() }

        val callback = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == callbackMethod }
        assertSame(originalBody, callback.body.orElseThrow())
        originalStatements.forEachIndexed { index, statement ->
            assertSame(statement, callback.body.orElseThrow().getStatement(index))
        }
        assertSame(originalParameters[0], callback.getParameter(0))
        assertSame(originalParameters[2], callback.getParameter(1))
        assertSame(originalParameters[3], callback.getParameter(2))
        assertEquals(
            listOf(
                "net.minecraft.world.entity.LivingEntity",
                "float",
                "com.mojang.blaze3d.vertex.PoseStack"
            ),
            callback.parameters.map { it.type.resolve().describe() }
        )
        assertTrue(callback.isPublic)
        assertFalse(callback.isPrivate)
        assertTrue(callback.isAnnotationPresent("Override"))
        assertFalse(callback.isAnnotationPresent("Inject"))
        assertTrue(unit.getClassByName("LivingHeadMixin").orElseThrow().implementedTypes.any { it.toString() == callbackInterface })
        assertSame(other, unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "otherHead" })
        assertEquals(originalOther, other)

        val printed = fixture.heads.printed(unit, LexicalPreservingPrinter.print(unit))
        assertPrintMatches(unit, printed)
        assertContains(printed, "public void $callbackMethod(")
        assertContains(printed, "CallbackProbe.record(entity, partialTick, poseStack);")
        assertContains(printed, "@Inject(method = \"isEntityUpsideDown\", at = @At(\"HEAD\"))")

        val generated = fixture.heads.generated()
        assertEquals(1, generated.size)
        val (callbackPath, callbackSource) = generated.entries.single()
        assertEquals(
            fixture.root.resolve("src/main/java/${callbackInterface.replace('.', '/')}.java"),
            callbackPath
        )
        assertContains(
            callbackSource,
            "void $callbackMethod(LivingEntity entity, float partialTick, PoseStack poseStack);"
        )
        assertJavaParses(callbackSource)

        val native = fixture.mixins.registered(fixture.root).single()
        assertEquals("LegacyLivingRenderHeadMixin", native.name)
        assertEquals("net.minecraft.client.renderer.entity.LivingEntityRenderer", native.target)
        assertEquals("net/minecraft/client/renderer/entity/LivingEntityRenderer.java", native.targetSource)
        assertEquals(
            "6a289c0a2fd141aeb726b3f0d8b2d5601eae7b9d9ed302cc0bbd28eb722feedc",
            native.targetSourceSha256
        )
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, native.side)
        val nativeSource = native.source.replace("@PACKAGE@", fixture.mixins.packageName(fixture.root))
        val nativeUnit = parseJava(nativeSource)
        val nativeHandler = nativeUnit.findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "modporter\$legacyLivingRenderHead" }
        val injection = nativeHandler.getAnnotationByName("Inject").orElseThrow() as NormalAnnotationExpr
        val descriptor = injection.findAll(StringLiteralExpr::class.java)
            .single { it.value.startsWith("submit(") }.value
        assertEquals(
            "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;" +
                "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;" +
                "Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            descriptor
        )
        assertEquals("HEAD", injection.findAll(StringLiteralExpr::class.java).single { it.value == "HEAD" }.value)
        val nativeBody = nativeHandler.body.orElseThrow().toString()
        assertContains(
            nativeBody,
            "state.getRenderData(com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer.WEARER)"
        )
        assertContains(nativeBody, "LivingEntityRenderer.submit state has no legacy live entity")
        assertContains(nativeBody, "instanceof $callbackInterface callback")
        assertContains(nativeBody, "callback.$callbackMethod(entity, state.partialTick, poseStack);")
        assertFalse(nativeSource.contains("submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))

        val rendering = fixture.rendering.generated()
        assertTrue(rendering.keys.any { it.fileName.toString() == "LegacyArmorWearer.java" })
        val legacySource = rendering.entries.single { it.key.fileName.toString() == "LegacyLivingEntityRenderer.java" }.value
        val legacyUnit = parseJava(legacySource)
        val legacyRender = legacyUnit.findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "render" && it.parameters.size == 6 }
        val first = legacyRender.body.orElseThrow().statements.first().toString()
        assertContains(first, "instanceof $callbackInterface modporterRootHead")
        assertContains(first, "modporterRootHead.$callbackMethod(entity, partialTick, poseStack);")
        val legacyBody = legacyRender.body.orElseThrow().toString()
        assertTrue(legacyBody.indexOf("$callbackMethod(entity, partialTick, poseStack)") < legacyBody.indexOf("LegacySubmissions.own"))
        assertTrue(legacyBody.indexOf("$callbackMethod(entity, partialTick, poseStack)") < legacyBody.indexOf("RenderLivingEvent.Pre"))
        val submit = legacyUnit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "submit" }
        assertFalse(submit.body.orElseThrow().toString().contains(callbackMethod))

        val stable = LexicalPreservingPrinter.print(unit)
        val secondMixins = Neo2612GeneratedMixins()
        val secondRendering = Neo2612EntityRendering(
            fixture.root,
            fixture.units.values.toList(),
            fixture.solver,
            secondMixins
        )
        val second = Neo2612LivingRenderHeads(
            fixture.root,
            fixture.units.values.toList(),
            secondMixins,
            secondRendering
        )
        assertFalse(second.used)
        assertTrue(second.plan(unit).isEmpty())
        assertTrue(second.generated().isEmpty())
        assertTrue(secondMixins.registered(fixture.root).isEmpty())
        assertEquals(stable, LexicalPreservingPrinter.print(unit))
    }

    @Test
    fun `each removed legacy injector argument must be unread`() {
        val reads = linkedMapOf(
            "yaw" to "if (yaw > 0.0F) CallbackProbe.calls++;",
            "buffers" to "buffers.toString();",
            "packedLight" to "int copiedLight = packedLight;",
            "callback" to "callback.toString();"
        )
        reads.forEach { (parameter, read) ->
            val parsed = parsed("used-$parameter", mixinSource(body = read))
            val unit = parsed.unit("example.LivingHeadMixin")
            val before = LexicalPreservingPrinter.print(unit)
            val failure = assertFailsWith<IllegalArgumentException> {
                parsed.heads()
            }
            assertContains(failure.message.orEmpty(), "reads legacy-only parameter $parameter")
            assertEquals(before, LexicalPreservingPrinter.print(unit))
            assertTrue(parsed.mixins.registered(parsed.root).isEmpty())
        }
    }

    @Test
    fun `descriptor cancellation slice locals shift and parameter changes refuse before mutation`() {
        val cases = listOf(
            Refusal(
                "plain-selector",
                mixinSource(inject = "@Inject(method = \"render\", at = @At(\"HEAD\"))"),
                "needs exact 1.21.1 render descriptor"
            ),
            Refusal(
                "cancellable",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(\"HEAD\"), cancellable = true)"),
                "must be non-cancellable"
            ),
            Refusal(
                "slice",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(\"HEAD\"), slice = @Slice(from = @At(\"HEAD\")))"),
                "cannot preserve extra @Inject members"
            ),
            Refusal(
                "locals",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(\"HEAD\"), locals = LocalCapture.CAPTURE_FAILHARD)"),
                "cannot preserve extra @Inject members"
            ),
            Refusal(
                "shifted",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(value = \"HEAD\", shift = At.Shift.AFTER))"),
                "needs an unshifted plain @At(\"HEAD\")"
            ),
            Refusal(
                "annotated-parameter",
                mixinSource().replace("float yaw", "@Deprecated float yaw"),
                "needs exact 1.21.1 parameters"
            ),
            Refusal(
                "changed-parameter",
                mixinSource().replace("float yaw", "double yaw"),
                "needs exact 1.21.1 parameters"
            )
        )
        cases.forEach { refusal -> assertRefusal(refusal) }
    }

    @Test
    fun `multiple callbacks direct references and generated names refuse before registration`() {
        val duplicate = """
            @Inject(method = "$legacySelector", at = @At("HEAD"))
            private void secondRender(
                    LivingEntity entity, float yaw, float partialTick, PoseStack poseStack,
                    MultiBufferSource buffers, int packedLight, CallbackInfo callback) {
                CallbackProbe.record(entity, partialTick, poseStack);
            }
        """.trimIndent()
        assertRefusal(
            Refusal(
                "multiple",
                mixinSource(extraMembers = duplicate),
                "Several LivingEntityRenderer render HEAD injectors"
            )
        )
        assertRefusal(
            Refusal(
                "direct-call",
                mixinSource(extraMembers = """
                    private void direct(LivingEntity entity, PoseStack poseStack, MultiBufferSource buffers) {
                        this.onRender(entity, 0.0F, 0.0F, poseStack, buffers, 0, new CallbackInfo());
                    }
                """.trimIndent()),
                "Direct source call"
            )
        )
        assertRefusal(
            Refusal(
                "method-reference",
                mixinSource(extraMembers = "private final Object reference = this::onRender;"),
                "Method reference"
            )
        )
        assertRefusal(
            Refusal(
                "method-collision",
                mixinSource(extraMembers = "public void $callbackMethod(LivingEntity entity, float partialTick, PoseStack poseStack) {}"),
                "collides"
            )
        )
        assertRefusal(
            Refusal(
                "generated-type-collision",
                mixinSource(),
                "collides",
                mapOf(
                    "com/modporter/generated/example/v2612/client/entity/LegacyLivingRenderHead.java" to
                        "package com.modporter.generated.example.v2612.client.entity; public interface LegacyLivingRenderHead {}"
                )
            )
        )
    }

    @Test
    fun `wrapper annotations refuse and unrelated mixins emit no callback`() {
        val wrapperInject = mixinSource().replace(
            "import org.spongepowered.asm.mixin.injection.Inject;",
            "import example.Inject;"
        )
        assertRefusal(Refusal("wrapper-inject", wrapperInject, "not a wrapper"))

        val wrapperMixin = mixinSource().replace(
            "import org.spongepowered.asm.mixin.Mixin;",
            "import example.Mixin;"
        )
        assertRefusal(Refusal("wrapper-mixin", wrapperMixin, "not a wrapper"))

        val parsed = parsed(
            "unrelated",
            mixinSource(
                inject = "@Inject(method = \"isEntityUpsideDown\", at = @At(\"HEAD\"))",
                parameters = "LivingEntity entity, CallbackInfo callback"
            )
        )
        val heads = parsed.heads()
        assertFalse(heads.used)
        assertTrue(parsed.units.values.all { heads.plan(it).isEmpty() })
        assertTrue(heads.generated().isEmpty())
        assertTrue(parsed.mixins.registered(parsed.root).isEmpty())
    }

    @Test
    fun `pre-model render injector with generic entity parameter and legacy renderer shell maps to submitModel BEFORE`() {
        val beforeModelTarget =
            "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"
        val source = """
            package example;

            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.EntityModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(LivingEntityRenderer.class)
            public abstract class LivingHeadMixin<T extends LivingEntity, M extends EntityModel<T>> extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                protected LivingHeadMixin(EntityRendererProvider.Context context) {
                    super(context);
                }

                @Inject(method = "$legacySelector", at = @At(value = "INVOKE", target = "$beforeModelTarget", shift = At.Shift.BEFORE))
                public void pushDown(T entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight, CallbackInfo ci) {
                    CallbackProbe.record(entity, partialTick, poseStack);
                }
            }
        """.trimIndent()
        val parsed = parsed("before-model", source)
        val heads = parsed.heads()
        val unit = parsed.unit("example.LivingHeadMixin")
        val actions = parsed.rendering.plan(unit) + heads.plan(unit)
        assertTrue(actions.isNotEmpty())
        actions.forEach { it() }

        val printed = heads.printed(unit, LexicalPreservingPrinter.print(unit))
        assertPrintMatches(unit, printed)
        assertContains(printed, "public abstract class LivingHeadMixin implements $callbackInterface")
        assertFalse(printed.contains("extends EntityRenderer"), printed)
        assertFalse(printed.contains("RenderLayerParent"), printed)
        assertFalse(printed.contains("super(context)"), printed)
        assertContains(printed, "public void $callbackMethod(net.minecraft.world.entity.LivingEntity entity, float partialTick, PoseStack poseStack)")

        val native = parsed.mixins.registered(parsed.root).single { it.name == "LegacyLivingRenderHeadMixin" }
        val nativeSource = native.source.replace("@PACKAGE@", parsed.mixins.packageName(parsed.root))
        assertJavaParses(nativeSource)
        assertContains(
            nativeSource,
            "target = \"Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModel(" +
                "Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;" +
                "Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;" +
                "ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer\$CrumblingOverlay;)V\", shift = At.Shift.BEFORE"
        )

        val legacySource = parsed.rendering.generated().entries
            .single { it.key.fileName.toString() == "LegacyLivingEntityRenderer.java" }.value
        val legacyBody = parseJava(legacySource).findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "render" && it.parameters.size == 6 }
            .body.orElseThrow().toString()
        assertContains(legacyBody, "modporterRootBeforeModel.$callbackMethod(entity, partialTick, poseStack);")
        assertTrue(legacyBody.indexOf("RenderLivingEvent.Pre") < legacyBody.indexOf("modporterRootBeforeModel.$callbackMethod"))
        assertTrue(legacyBody.indexOf("modporterRootBeforeModel.$callbackMethod") < legacyBody.indexOf("this.model.renderToBuffer"))
    }

    @Test
    fun `pre-model render injector refuses shift AFTER wrong target and direct type parameter usage in body`() {
        val beforeModelTarget =
            "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"
        assertRefusal(
            Refusal(
                "before-model-after",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(value = \"INVOKE\", target = \"$beforeModelTarget\", shift = At.Shift.AFTER))"),
                "needs an unshifted plain @At(\"HEAD\")"
            )
        )
        assertRefusal(
            Refusal(
                "before-model-wrong-target",
                mixinSource(inject = "@Inject(method = \"$legacySelector\", at = @At(value = \"INVOKE\", target = \"Lnet/minecraft/client/model/EntityModel;other()V\", shift = At.Shift.BEFORE))"),
                "needs an unshifted plain @At(\"HEAD\")"
            )
        )
        assertRefusal(
            Refusal(
                "generic-body-type-param",
                """
                    package example;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.renderer.MultiBufferSource;
                    import net.minecraft.client.renderer.entity.LivingEntityRenderer;
                    import net.minecraft.world.entity.LivingEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(LivingEntityRenderer.class)
                    public abstract class LivingHeadMixin<T extends LivingEntity> {
                        @Inject(method = "$legacySelector", at = @At(value = "INVOKE", target = "$beforeModelTarget", shift = At.Shift.BEFORE))
                        private void onRender(T entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight, CallbackInfo ci) {
                            T copy = entity;
                            CallbackProbe.record(copy, partialTick, poseStack);
                        }
                    }
                """.trimIndent(),
                "references mixin type parameter directly"
            )
        )
    }

    @Test
    fun `emitted native and legacy hooks execute source callback with exact identity and virtual order`() {
        val parsed = parsed(
            "execution",
            mixinSource(ownerTail = "extends LivingEntityRenderer<LivingEntity, ProbeModel>")
        )
        val heads = parsed.heads()
        val unit = parsed.unit("example.LivingHeadMixin")
        (parsed.rendering.plan(unit) + heads.plan(unit)).forEach { it() }
        val transformed = heads.printed(unit, LexicalPreservingPrinter.print(unit))
        assertPrintMatches(unit, transformed)

        val callbackSource = heads.generated().values.single()
        val registered = parsed.mixins.registered(parsed.root).single { it.name == "LegacyLivingRenderHeadMixin" }
        val mixinPackage = parsed.mixins.packageName(parsed.root)
        val nativeSource = registered.source.replace("@PACKAGE@", mixinPackage)
        val nativeHandler = parseJava(nativeSource).findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "modporter\$legacyLivingRenderHead" }
        val legacySource = parsed.rendering.generated().entries
            .single { it.key.fileName.toString() == "LegacyLivingEntityRenderer.java" }.value
        val legacyFirst = parseJava(legacySource).findAll(MethodDeclaration::class.java)
            .single { it.nameAsString == "render" && it.parameters.size == 6 }
            .body.orElseThrow().statements.first().toString()
        assertContains(legacyFirst, "modporterRootHead.$callbackMethod(entity, partialTick, poseStack);")

        val sourceRoot = temp.resolve("living-head-execution-sources").createDirectories()
        writeExecutionSources(
            sourceRoot,
            transformed,
            callbackSource,
            mixinPackage,
            nativeSource,
            nativeHandler.toString(),
            nativeHandler.nameAsString,
            legacyFirst
        )
        assertEquals(
            "native|missing|plain|cancel|legacy-plain|no-super|one-super|double-super",
            compileAndInvoke(sourceRoot)
        )
    }

    @Test
    fun `multi-point setupAnim RETURN and setupRotations hooks with remap migrate to native submit and setupRotations while refusing CallbackInfo reads`() {
        val setupAnimTarget =
            "Lnet/minecraft/client/model/EntityModel;setupAnim(Lnet/minecraft/world/entity/Entity;FFFFF)V"
        val source = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(LivingEntityRenderer.class)
            public class LivingHeadMixin<T extends LivingEntity> {
                @Inject(method = "setupRotations", remap = true, at = @At(value = "RETURN"))
                protected void onRotations(T entity, PoseStack poseStack, float bob, float yBodyRot, float partialTick, float scale, CallbackInfo ci) {
                    CallbackProbe.record(entity, partialTick, poseStack);
                }
                @Inject(method = "$legacySelector", remap = false, at = @At(value = "INVOKE", target = "$setupAnimTarget", shift = At.Shift.BEFORE))
                protected void onBeforeAnim(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight, CallbackInfo ci) {
                    CallbackProbe.record(entity, yaw + partialTick + packedLight, poseStack);
                    buffers.toString();
                }
                @Inject(method = "$legacySelector", remap = true, at = @At(value = "INVOKE", target = "$setupAnimTarget", shift = At.Shift.AFTER))
                protected void onAfterAnim(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight, CallbackInfo ci) {
                    CallbackProbe.record(entity, partialTick, poseStack);
                }
                @Inject(method = {"Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;$legacySelector"}, remap = false, at = @At(value = "RETURN"))
                protected void onReturn(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight, CallbackInfo ci) {
                    CallbackProbe.record(entity, partialTick, poseStack);
                }
            }
        """.trimIndent()
        val parsed = parsed("multi-point-living", source)
        val heads = parsed.heads()
        assertTrue(heads.used)
        val unit = parsed.unit("example.LivingHeadMixin")
        heads.plan(unit).forEach { it() }
        val printed = heads.printed(unit, LexicalPreservingPrinter.print(unit))
        assertContains(printed, "implements $callbackInterface")
        assertContains(printed, "public void modporter\$example\$livingSetupRotationsReturn(net.minecraft.world.entity.LivingEntity entity, PoseStack poseStack, float bob, float yBodyRot, float partialTick, float scale)")
        assertContains(printed, "public void modporter\$example\$livingRenderBeforeSetupAnim(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight)")
        assertContains(printed, "public void modporter\$example\$livingRenderAfterSetupAnim(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight)")
        assertContains(printed, "public void modporter\$example\$livingRenderReturn(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight)")
        val nativeMixin = parsed.mixins.registered(parsed.root).single { it.name == "LegacyLivingRenderHeadMixin" }.source
        assertContains(nativeMixin, "Lnet/minecraft/client/model/EntityModel;setupAnim(Ljava/lang/Object;)V")
        assertContains(nativeMixin, "setupRotations(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V")
        assertContains(nativeMixin, "state.bodyRot, state.partialTick, poseStack, buffers, state.lightCoords")
        assertContains(nativeMixin, "state.ageInTicks, bodyRot, state.partialTick, scale")

        // Negative guard: reading CallbackInfo on RETURN hook must still fail closed.
        assertRefusal(
            Refusal(
                "multi-point-reads-ci",
                source.replace("CallbackProbe.record(entity, partialTick, poseStack);\n    }\n}", "ci.toString();\n    }\n}"),
                "reads legacy-only parameter ci"
            )
        )
    }

    private fun assertRefusal(refusal: Refusal) {
        val parsed = parsed(refusal.name, refusal.source, refusal.extraSources)
        val unit = parsed.unit("example.LivingHeadMixin")
        val before = LexicalPreservingPrinter.print(unit)
        val failure = assertFailsWith<IllegalArgumentException> { parsed.heads() }
        assertContains(failure.message.orEmpty(), refusal.message)
        assertEquals(before, LexicalPreservingPrinter.print(unit))
        assertTrue(parsed.mixins.registered(parsed.root).isEmpty())
    }

    private fun fixture(name: String): Fixture {
        val parsed = parsed(name, mixinSource())
        return Fixture(parsed, parsed.heads())
    }

    private fun parsed(name: String, source: String, extraSources: Map<String, String> = emptyMap()): Parsed {
        val root = temp.resolve(name).createDirectories()
        val apiRoot = temp.resolve("api-$name").createDirectories()
        put(root, "gradle.properties", "mod_id=example")
        API.forEach { (relative, text) -> put(apiRoot, relative, text) }
        val sources = linkedMapOf(
            "example/LivingHeadMixin.java" to source,
            "example/CallbackProbe.java" to """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.world.entity.LivingEntity;
                public final class CallbackProbe {
                    public static int calls;
                    public static LivingEntity entity;
                    public static float partialTick;
                    public static PoseStack poseStack;
                    public static void record(LivingEntity value, float partial, PoseStack pose) {
                        calls++;
                        entity = value;
                        partialTick = partial;
                        poseStack = pose;
                    }
                }
            """,
            "example/ProbeModel.java" to """
                package example;
                public abstract class ProbeModel
                        extends net.minecraft.client.model.EntityModel<net.minecraft.world.entity.LivingEntity> {}
            """,
            "example/ProbeRenderer.java" to """
                package example;
                public abstract class ProbeRenderer extends
                        net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.world.entity.LivingEntity, ProbeModel> {}
            """
        )
        sources.putAll(extraSources)
        val sourceRoot = root.resolve("src/main/java")
        val files = sources.mapValues { (relative, text) -> put(sourceRoot, relative, text) }
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = files.mapValues { (_, file) ->
            LexicalPreservingPrinter.setup(parser.parse(file).result.orElseThrow())
        }
        val mixins = Neo2612GeneratedMixins()
        val rendering = Neo2612EntityRendering(root, units.values.toList(), solver, mixins)
        return Parsed(root, units, solver, mixins, rendering)
    }

    private fun mixinSource(
        inject: String = "@Inject(method = \"$legacySelector\", at = @At(\"HEAD\"))",
        body: String = "CallbackProbe.record(entity, partialTick, poseStack);",
        parameters: String = """
            LivingEntity entity, float yaw, float partialTick, PoseStack poseStack,
            MultiBufferSource buffers, int packedLight, CallbackInfo callback
        """.trimIndent(),
        extraMembers: String = "",
        ownerTail: String = ""
    ) = """
        package example;

        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.LivingEntityRenderer;
        import net.minecraft.world.entity.LivingEntity;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.Slice;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
        import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

        @Mixin(LivingEntityRenderer.class)
        public abstract class LivingHeadMixin $ownerTail {
            $inject
            private void onRender($parameters) {
                $body
            }

            @Inject(method = "isEntityUpsideDown", at = @At("HEAD"))
            private static void otherHead(LivingEntity entity, CallbackInfoReturnable<Boolean> callback) {}

            $extraMembers
        }
    """.trimIndent()

    private fun writeExecutionSources(
        sourceRoot: Path,
        transformed: String,
        callbackSource: String,
        mixinPackage: String,
        nativeSource: String,
        nativeMethod: String,
        nativeMethodName: String,
        legacyFirst: String
    ) {
        API.forEach { (relative, source) -> put(sourceRoot, relative, source) }
        put(sourceRoot, "${callbackInterface.replace('.', '/')}.java", callbackSource)
        put(sourceRoot, "${mixinPackage.replace('.', '/')}/LegacyLivingRenderHeadMixin.java", nativeSource)
        put(sourceRoot, "example/LivingHeadMixin.java", transformed)
        put(sourceRoot, "example/ProbeModel.java", """
            package example;
            public abstract class ProbeModel
                    extends net.minecraft.client.model.EntityModel<net.minecraft.world.entity.LivingEntity> {}
        """)
        put(sourceRoot, "net/minecraft/util/context/ContextKey.java", """
            package net.minecraft.util.context;
            public final class ContextKey<T> {}
        """)
        put(sourceRoot, "net/minecraft/client/renderer/entity/state/LivingEntityRenderState.java", """
            package net.minecraft.client.renderer.entity.state;
            import java.util.IdentityHashMap;
            import java.util.Map;
            import net.minecraft.util.context.ContextKey;
            public class LivingEntityRenderState {
                public float partialTick;
                private final Map<ContextKey<?>, Object> data = new IdentityHashMap<>();
                public <T> void setRenderData(ContextKey<T> key, T value) { this.data.put(key, value); }
                @SuppressWarnings("unchecked")
                public <T> T getRenderData(ContextKey<T> key) { return (T) this.data.get(key); }
            }
        """)
        put(sourceRoot, "net/minecraft/client/renderer/SubmitNodeCollector.java", """
            package net.minecraft.client.renderer;
            public final class SubmitNodeCollector {}
        """)
        put(sourceRoot, "net/minecraft/client/renderer/state/level/CameraRenderState.java", """
            package net.minecraft.client.renderer.state.level;
            public final class CameraRenderState {}
        """)
        put(sourceRoot, "com/modporter/generated/example/v2612/client/entity/LegacyArmorWearer.java", """
            package com.modporter.generated.example.v2612.client.entity;
            import net.minecraft.util.context.ContextKey;
            import net.minecraft.world.entity.LivingEntity;
            public final class LegacyArmorWearer {
                public static final ContextKey<LivingEntity> WEARER = new ContextKey<>();
            }
        """)
        put(sourceRoot, "example/CallbackProbe.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.world.entity.LivingEntity;
            public final class CallbackProbe {
                public static int calls;
                public static LivingEntity entity;
                public static float partialTick;
                public static PoseStack poseStack;
                public static final StringBuilder TRACE = new StringBuilder();
                public static void reset() {
                    calls = 0;
                    entity = null;
                    partialTick = Float.NaN;
                    poseStack = null;
                    TRACE.setLength(0);
                }
                public static void record(LivingEntity value, float partial, PoseStack pose) {
                    calls++;
                    entity = value;
                    partialTick = partial;
                    poseStack = pose;
                    TRACE.append("callback|");
                }
                public static void mark(String value) { TRACE.append(value).append('|'); }
            }
        """)
        val carrierImports = """
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.SubmitNodeCollector;
            import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
            import net.minecraft.client.renderer.state.level.CameraRenderState;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        """.trimIndent()
        put(sourceRoot, "example/WovenRenderer.java", """
            package example;
            $carrierImports
            public final class WovenRenderer extends LivingHeadMixin {
                $nativeMethod
                public void fire(LivingEntityRenderState state, PoseStack poseStack) {
                    $nativeMethodName(
                        state, poseStack, new SubmitNodeCollector(), new CameraRenderState(), new CallbackInfo()
                    );
                }
            }
        """)
        put(sourceRoot, "example/PlainRenderer.java", """
            package example;
            $carrierImports
            public final class PlainRenderer extends
                    net.minecraft.client.renderer.entity.LivingEntityRenderer<LivingEntity, ProbeModel> {
                $nativeMethod
                public void fire(LivingEntityRenderState state, PoseStack poseStack) {
                    $nativeMethodName(
                        state, poseStack, new SubmitNodeCollector(), new CameraRenderState(), new CallbackInfo()
                    );
                }
            }
        """)
        put(sourceRoot, "example/LegacyExecution.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.world.entity.LivingEntity;
            public final class LegacyExecution {
                public static class Base {
                    public void render(
                            LivingEntity entity, float yaw, float partialTick,
                            PoseStack poseStack, boolean cancelPre) {
                        $legacyFirst
                        CallbackProbe.mark("own");
                        CallbackProbe.mark("pre");
                        if (cancelPre) return;
                        CallbackProbe.mark("body");
                    }
                }
                public static class CallbackRenderer extends Base implements $callbackInterface {
                    @Override
                    public void $callbackMethod(LivingEntity entity, float partialTick, PoseStack poseStack) {
                        CallbackProbe.record(entity, partialTick, poseStack);
                    }
                }
                public static final class Plain extends Base {}
                public static final class NoSuper extends CallbackRenderer {
                    @Override
                    public void render(
                            LivingEntity entity, float yaw, float partialTick,
                            PoseStack poseStack, boolean cancelPre) {
                        CallbackProbe.mark("override");
                    }
                }
                public static final class OneSuper extends CallbackRenderer {
                    @Override
                    public void render(
                            LivingEntity entity, float yaw, float partialTick,
                            PoseStack poseStack, boolean cancelPre) {
                        CallbackProbe.mark("before");
                        super.render(entity, yaw, partialTick + 0.25F, poseStack, cancelPre);
                        CallbackProbe.mark("after");
                    }
                }
                public static final class DoubleSuper extends CallbackRenderer {
                    @Override
                    public void render(
                            LivingEntity entity, float yaw, float partialTick,
                            PoseStack poseStack, boolean cancelPre) {
                        super.render(entity, yaw, partialTick, poseStack, cancelPre);
                        super.render(entity, yaw, partialTick, poseStack, cancelPre);
                    }
                }
            }
        """)
        put(sourceRoot, "example/LivingHeadExecutionProbe.java", executionProbe())
    }

    private fun executionProbe() = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer;
        import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
        import net.minecraft.world.entity.LivingEntity;
        public final class LivingHeadExecutionProbe {
            private static void check(boolean condition, String message) {
                if (!condition) throw new AssertionError(message);
            }
            private static LivingEntityRenderState state(LivingEntity entity, float partialTick) {
                LivingEntityRenderState state = new LivingEntityRenderState();
                state.partialTick = partialTick;
                if (entity != null) state.setRenderData(LegacyArmorWearer.WEARER, entity);
                return state;
            }
            public static String verify() {
                LivingEntity entity = new LivingEntity();
                PoseStack pose = new PoseStack();
                WovenRenderer woven = new WovenRenderer();
                CallbackProbe.reset();
                woven.fire(state(entity, 0.625F), pose);
                check(CallbackProbe.calls == 1, "native callback count");
                check(CallbackProbe.entity == entity, "native entity identity");
                check(CallbackProbe.partialTick == 0.625F, "native partial tick");
                check(CallbackProbe.poseStack == pose, "native pose identity");
                check(CallbackProbe.TRACE.toString().equals("callback|"), "native trace");

                CallbackProbe.reset();
                try {
                    woven.fire(state(null, 0.5F), pose);
                    throw new AssertionError("missing context accepted");
                } catch (IllegalStateException expected) {
                    check(
                        expected.getMessage().equals("LivingEntityRenderer.submit state has no legacy live entity"),
                        "missing context message"
                    );
                }
                check(CallbackProbe.calls == 0, "missing context called callback");

                PlainRenderer plain = new PlainRenderer();
                CallbackProbe.reset();
                plain.fire(state(entity, 0.75F), pose);
                plain.fire(state(null, 0.75F), pose);
                check(CallbackProbe.calls == 0, "interface-absent callback");

                CallbackProbe.reset();
                new LegacyExecution.CallbackRenderer().render(entity, 0.0F, 0.25F, pose, true);
                check(CallbackProbe.calls == 1, "cancelled legacy callback count");
                check(CallbackProbe.entity == entity, "cancelled legacy entity");
                check(CallbackProbe.partialTick == 0.25F, "cancelled legacy partial tick");
                check(CallbackProbe.poseStack == pose, "cancelled legacy pose");
                check(CallbackProbe.TRACE.toString().equals("callback|own|pre|"), "cancelled legacy order");

                CallbackProbe.reset();
                new LegacyExecution.Plain().render(entity, 0.0F, 0.25F, pose, false);
                check(CallbackProbe.calls == 0, "plain legacy callback");
                check(CallbackProbe.TRACE.toString().equals("own|pre|body|"), "plain legacy order");

                CallbackProbe.reset();
                new LegacyExecution.NoSuper().render(entity, 0.0F, 0.25F, pose, false);
                check(CallbackProbe.calls == 0, "no-super callback");
                check(CallbackProbe.TRACE.toString().equals("override|"), "no-super order");

                CallbackProbe.reset();
                new LegacyExecution.OneSuper().render(entity, 0.0F, 0.25F, pose, false);
                check(CallbackProbe.calls == 1, "one-super callback count");
                check(CallbackProbe.partialTick == 0.5F, "one-super passed partial tick");
                check(CallbackProbe.poseStack == pose, "one-super pose identity");
                check(
                    CallbackProbe.TRACE.toString().equals("before|callback|own|pre|body|after|"),
                    "one-super order"
                );

                CallbackProbe.reset();
                new LegacyExecution.DoubleSuper().render(entity, 0.0F, 0.25F, pose, false);
                check(CallbackProbe.calls == 2, "double-super callback count");
                check(
                    CallbackProbe.TRACE.toString().equals(
                        "callback|own|pre|body|callback|own|pre|body|"
                    ),
                    "double-super order"
                );
                return "native|missing|plain|cancel|legacy-plain|no-super|one-super|double-super";
            }
        }
    """.trimIndent()

    private fun compileAndInvoke(sourceRoot: Path): String {
        val classes = temp.resolve("living-head-execution-classes").createDirectories()
        val sources = Files.walk(sourceRoot).use { paths ->
            paths.filter { it.toString().endsWith(".java") }.sorted().toList()
        }
        val diagnostics = ByteArrayOutputStream()
        val arguments = listOf(
            "--release",
            "17",
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-d",
            classes.toString()
        ) + sources.map(Path::toString)
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(
            0,
            compiler.run(null, diagnostics, diagnostics, *arguments.toTypedArray()),
            diagnostics.toString("UTF-8")
        )
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.LivingHeadExecutionProbe")
                .getMethod("verify")
                .invoke(null) as String
        }
    }

    private fun parseJava(source: String): CompilationUnit = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
    ).parse(source).result.orElseThrow()

    private fun assertJavaParses(source: String) {
        parseJava(source)
    }

    private fun put(root: Path, relative: String, source: String): Path {
        val file = root.resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private data class Parsed(
        val root: Path,
        val units: Map<String, CompilationUnit>,
        val solver: CombinedTypeSolver,
        val mixins: Neo2612GeneratedMixins,
        val rendering: Neo2612EntityRendering
    ) {
        fun unit(name: String): CompilationUnit = units.values.single {
            it.primaryType.flatMap { type -> type.fullyQualifiedName }.orElse(null) == name
        }

        fun heads() = Neo2612LivingRenderHeads(root, units.values.toList(), mixins, rendering)
    }

    private class Fixture(private val parsed: Parsed, val heads: Neo2612LivingRenderHeads) {
        val root = parsed.root
        val units = parsed.units
        val solver = parsed.solver
        val mixins = parsed.mixins
        val rendering = parsed.rendering

        fun unit(name: String) = parsed.unit(name)
    }

    private data class Refusal(
        val name: String,
        val source: String,
        val message: String,
        val extraSources: Map<String, String> = emptyMap()
    )

    private companion object {
        val API = mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to
                "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to
                "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/world/entity/Entity.java" to
                "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to
                "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/client/model/EntityModel.java" to """
                package net.minecraft.client.model;
                public abstract class EntityModel<T extends net.minecraft.world.entity.Entity> {}
            """,
            "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to """
                package net.minecraft.client.renderer.entity;
                public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                    class Context {}
                }
            """,
            "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public abstract class EntityRenderer<T extends net.minecraft.world.entity.Entity> {
                    protected EntityRenderer(EntityRendererProvider.Context context) {}
                }
            """,
            "net/minecraft/client/renderer/entity/RenderLayerParent.java" to """
                package net.minecraft.client.renderer.entity;
                public interface RenderLayerParent<T extends net.minecraft.world.entity.Entity, M extends net.minecraft.client.model.EntityModel<T>> {}
            """,
            "net/minecraft/client/renderer/entity/LivingEntityRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public abstract class LivingEntityRenderer<
                        T extends net.minecraft.world.entity.LivingEntity,
                        M extends net.minecraft.client.model.EntityModel<T>> {
                    public void render(
                            T entity, float yaw, float partialTick,
                            com.mojang.blaze3d.vertex.PoseStack poseStack,
                            net.minecraft.client.renderer.MultiBufferSource buffers,
                            int packedLight) {}
                    public static boolean isEntityUpsideDown(net.minecraft.world.entity.LivingEntity entity) { return false; }
                }
            """,
            "org/spongepowered/asm/mixin/Mixin.java" to """
                package org.spongepowered.asm.mixin;
                public @interface Mixin { Class<?>[] value() default {}; }
            """,
            "org/spongepowered/asm/mixin/injection/At.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface At {
                    String value();
                    Shift shift() default Shift.NONE;
                    int by() default 0;
                    String target() default "";
                    int ordinal() default -1;
                    int opcode() default -1;
                    String[] args() default {};
                    enum Shift { NONE, BEFORE, AFTER, BY }
                }
            """,
            "org/spongepowered/asm/mixin/injection/Slice.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface Slice {
                    At from() default @At("HEAD");
                    At to() default @At("TAIL");
                }
            """,
            "org/spongepowered/asm/mixin/injection/Inject.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface Inject {
                    String[] method();
                    At at();
                    boolean cancellable() default false;
                    boolean remap() default true;
                    Slice slice() default @Slice;
                    org.spongepowered.asm.mixin.injection.callback.LocalCapture locals()
                        default org.spongepowered.asm.mixin.injection.callback.LocalCapture.NO_CAPTURE;
                }
            """,
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to """
                package org.spongepowered.asm.mixin.injection.callback;
                public class CallbackInfo { public CallbackInfo() {} }
            """,
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to """
                package org.spongepowered.asm.mixin.injection.callback;
                public class CallbackInfoReturnable<T> extends CallbackInfo {}
            """,
            "org/spongepowered/asm/mixin/injection/callback/LocalCapture.java" to """
                package org.spongepowered.asm.mixin.injection.callback;
                public enum LocalCapture { NO_CAPTURE, CAPTURE_FAILHARD }
            """,
            "example/Inject.java" to """
                package example;
                public @interface Inject {
                    String[] method();
                    org.spongepowered.asm.mixin.injection.At at();
                }
            """,
            "example/Mixin.java" to """
                package example;
                public @interface Mixin { Class<?>[] value() default {}; }
            """
        )
    }
}
