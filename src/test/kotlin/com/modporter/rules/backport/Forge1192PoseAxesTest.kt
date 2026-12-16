package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1192PoseAxesTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192PoseAxes
    private val body = """
        package proof;
        import com.mojang.blaze3d.vertex.PoseStack;
        import com.mojang.math.Axis;
        public final class Orbit {
            public static void turn(PoseStack pose, float degrees) {
                pose.pushPose();
                pose.translate(1.25D, 2, 3);
                pose.mulPose(Axis.ZN.rotationDegrees(degrees++));
                pose.scale(.95F, .95F, .95F);
                pose.mulPose(Axis.XP.rotation(-degrees));
                pose.popPose();
            }
        }
    """.trimIndent()
    private fun write(text: String, name: String = "Orbit", set: String = "main"): Path {
        val file = root.resolve("src/$set/java/proof/$name.java")
        file.parent.createDirectories()
        file.writeText(text)
        return file
    }
    private fun held(text: String) {
        val a = body.replace("Orbit", "Earlier")
        val before = write(a, "Earlier")
        val input = write(text)
        val dry = pass.analyze(root)
        assertEquals(1, dry.refusals.size, dry.toString())
        assertEquals(0, dry.changeCount)
        assertEquals(dry, pass.apply(root))
        assertEquals(text, input.readText())
        assertEquals(a, before.readText())
    }

    @Test fun preservesUnitsOrderAndOneEvaluationAcrossTheWholeFrame() {
        val source = body.replace("\n", "\r\n") + "\r\n// Axis.ZN must remain in this comment\r\n"
        val file = write(source)
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertEquals(source, file.readText())
        assertEquals(dry, pass.apply(root))
        val out = file.readText()
        assertTrue("pose.pushPose();" in out && "pose.popPose();" in out)
        val expected = listOf("mpPoseFrame.translate(pose, 1.25D, 2, 3);",
            "mpPoseFrame.rotate(pose, ModPortPose.ZN, ModPortPose.DEGREES, degrees++);",
            "mpPoseFrame.scale(pose, .95F, .95F, .95F);",
            "mpPoseFrame.rotate(pose, ModPortPose.XP, ModPortPose.RADIANS, -degrees);")
        val positions = expected.map(out::indexOf)
        assertTrue(positions.first() > 0 && positions.zipWithNext().all { it.first < it.second })
        assertTrue(out.endsWith("// Axis.ZN must remain in this comment\r\n"))
        assertFalse("\n" in out.replace("\r\n", ""))
        assertEquals(1, out.split("degrees++").size - 1)
        assertFalse("org.joml" in out || "Vector3f" in out || "import com.mojang.math.Axis;" in out)
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun holdsDoubleRoundingAndTargetTypedCallsAcrossTheWholeFamily() {
        // 2^53 + 2^29 + 1 is just above the float midpoint; via double it ties.
        val args = "1.25D, 2, 3"
        held(body.replace(args, "9007199791611905L, 0, 0"))
        held(body.replace(args, "0, -(9007199791611905L), 0"))
        held(body.replace(args, "0, 0, (long) degrees"))
        val poly = body.replace("public static void turn", """
            private static <T extends Number> T amount() { throw new UnsupportedOperationException(); }
            public static void turn
        """.trimIndent())
        held(poly.replace(args, "amount(), 0, 0"))
        held(poly.replace(args, "1D, amount(), degrees"))
        held(body.replace("pose.pushPose();", "long steps = 1L; pose.pushPose();")
            .replace(args, "degrees, 0, steps"))
    }

    @Test fun retainsFixedNumericTypesAndEvaluatesEachIndexOnce() {
        val args = "-(degrees), offsets[index++], (double) 9007199791611905L"
        val input = body.replace("float degrees)", "float degrees, int[] offsets, int index)")
            .replace("1.25D, 2, 3", args)
        val file = write(input)
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertEquals(input, file.readText())
        assertEquals(dry, pass.apply(root))
        val out = file.readText()
        assertTrue("mpPoseFrame.translate(pose, $args);" in out)
        assertEquals(1, out.split("index++").size - 1)
        assertTrue(out.indexOf("index++") < out.indexOf("degrees++"))
    }

    @Test fun refusesAliasesEscapesOtherRotationAlgebrasAndUnprovedDispatch() {
        for (bad in listOf(
            body.replace("final class", "class"),
            body.replace("static void", "void"),
            body.replace("PoseStack pose", "Other pose"),
            body.replace("Axis.ZN", "Axis.Z"),
            body.replace("Axis.XP.rotation", "Axis.XP.rotationDegreesAround"),
            body.replace("Axis.XP.rotation", "getAxis().rotation"),
            body.replace("Axis.XP", "/* retained */ Axis.XP"),
            body.replace("pose.pushPose();", "pose.pushPose(); var q = Axis.YP;"),
            body.replace("pose.pushPose();", "pose.pushPose(); pose.pushPose();"),
            body.replace("pose.popPose();", ""),
            body.replace("pose.popPose();", "pose.popPose(); pose.scale(.5F,1F,1F);"),
            body.replace("pose.pushPose();", "int mpPoseFrame = 1; pose.pushPose();"),
            body.replace("pose.pushPose();", "if (degrees != 0) pose.pushPose();"),
            body.replace("pose.pushPose();", "pose.pushPose(); snapshot(pose);"),
            body.replace("pose.pushPose();", "var m = pose.last().pose();"),
            body.replace("pose.pushPose();", "pose = other();"),
            body.replace("pose.pushPose();", "Runnable escape = pose::popPose; pose.pushPose();"),
            body.replace("pose.pushPose();", "Runnable escape = (pose)::pushPose; pose.pushPose();"),
            body.replace("pose.pushPose();", "int java = 2;"),
            body.replace("pose.pushPose();", "int ModPortPose = 2;"),
            body.replace("pose.pushPose();", "var Axis = new Custom();"),
            body.replace("pose.pushPose();", "Runnable r = () -> pose.pushPose();"),
            body.replace("public final", "import bogus.*; public final"),
            body.replace("public final", "import static bogus.Magic.Axis; public final")
        )) held(bad)
    }

    @Test fun inspectsSourceSetPeersBeforeChangingEitherFile() {
        for (peer in listOf(
            "package com.mojang.math; interface Axis {}",
            "package com.mojang.blaze3d.vertex; class PoseStack {}",
            "package java.nio; public class FloatBuffer {}",
            "package other; class Dynamic extends com.mojang.blaze3d.vertex.PoseStack {}",
            "package other; @Mixin(PoseStack.class) class Injected {}",
            "package other; class Settings { void f(){ System.setProperty(\"joml.fastmath\", \"true\"); }}",
            "package other; class Broken {"
        )) {
            write(peer, "Peer", "gameTest")
            held(body)
        }
        write("package unrelated; @Mixin(Level.class) class Weather {}", "Peer", "gameTest")
        // Every rejected transaction above left both candidates unmodified.
        val accepted = pass.apply(root)
        assertEquals(14, accepted.changeCount)
        for (name in listOf("Earlier", "Orbit")) {
            assertTrue("mpPoseFrame.rotate" in root.resolve("src/main/java/proof/$name.java").readText())
        }
    }

    private fun nestedFrame(): Path {
        val build = root.resolve("src/support/sample").createDirectories()
        build.resolve("settings.gradle").writeText("rootProject.name = 'sample'")
        build.resolve("build.gradle").writeText("// read-only witness")
        return write(body.replace("Orbit", "Another"), "Another", "support/sample/src/main")
    }

    @Test fun observesNestedFramesButEditsOnlyTheMainPoseFamily() {
        val file = write(body)
        val peer = nestedFrame()
        val readOnly = peer.readText()
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertEquals(body, file.readText())
        assertEquals(dry, pass.apply(root))
        assertTrue("mpPoseFrame.rotate" in file.readText())
        assertEquals(readOnly, peer.readText())
    }

    @Test fun nestedTestArithmeticSubstitutionAndOwnerConflictsHoldAllCandidates() {
        nestedFrame()
        for (source in listOf(
            "package peer; class Flags { Object source() { return System.getProperties(); } }",
            "package peer; class Replacement extends com.mojang.blaze3d.vertex.PoseStack {}",
            "package peer; @Mixin(PoseStack.class) class Changed {}",
            "package com.mojang.math; interface Axis {}",
            "package peer; class Invalid {"
        )) {
            val test = write(source, "Witness", "support/sample/src/test")
            held(body)
            assertEquals(source, test.readText())
        }
    }

    @Test fun nestedReferencesToPropertyMutatorsOrTheLiveMapHoldAllCandidates() {
        nestedFrame()
        for ((type, name) in listOf(
            "BiFunction<String, String, String>" to "setProperty",
            "Consumer<java.util.Properties>" to "setProperties",
            "Supplier<java.util.Properties>" to "getProperties"
        )) {
            val source = "package proof; class Witness { java.util.function.$type callback() { return System::$name; } }"
            val peer = write(source, "Witness", "support/sample/src/test")
            held(body)
            assertEquals(source, peer.readText())
        }
    }

    @Test fun aReadOnlyStringLookupReferenceIsNotTheMutableMap() {
        val file = write(body)
        nestedFrame()
        val source = "package proof; class Witness { java.util.function.Function<String, String> callback() { return System::getProperty; } }"
        val peer = write(source, "Witness", "support/sample/src/test")
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertEquals(body, file.readText())
        assertEquals(dry, pass.apply(root))
        assertTrue("mpPoseFrame.rotate" in file.readText())
        assertEquals(source, peer.readText())
    }

    @Test fun nestedPosePublicationRequiresTheSameCompleteJavaSnapshot() {
        val file = write(body)
        val peer = nestedFrame()
        val graph = requireNotNull(Forge1192JavaSources.coordinateWitness(root))
        assertFalse(Forge1192JavaSources.publishCoordinates(root, graph, mapOf(peer to "not main")))
        val changed = peer.readText() + "\n// peer changed"
        peer.writeText(changed)
        assertFalse(Forge1192JavaSources.publishCoordinates(root, graph, mapOf(file to "stale")))
        assertEquals(body, file.readText())
        assertEquals(changed, peer.readText())
        peer.resolveSibling("Other.kt").writeText("package proof")
        held(body)
        assertEquals(changed, peer.readText())
    }

    @Test fun checksTheRendererDescriptorAndTheParentConsumer() {
        val input = """
            package proof;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Axis;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            public class Orbit extends EntityRenderer<Orb> {
                @Override public void render(Orb orb, float yaw, float dt, PoseStack p, MultiBufferSource b, int light) {
                    p.pushPose();
                    p.mulPose(Axis.YP.rotationDegrees(yaw + dt));
                    p.popPose();
                    super.render(orb, yaw, dt, p, b, light);
                }
            }
        """.trimIndent()
        val q = write(input)
        assertEquals(4, pass.apply(root).changeCount)
        assertTrue("super.render(orb, yaw, dt, p, b, light);" in q.readText())
        held(input.replace("Orb orb", "Foreign orb"))
        held(input.replace("super.render", "dispatch.render"))
        held(input.replace("public void render", "public void draw"))
    }

    @Test fun acceptsItemRendererOnlyWithOneClosedHelperAndExactForwarding() {
        val input = """
            package proof;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Axis;
            import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            public final class Orbit extends BlockEntityWithoutLevelRenderer {
                @Override public void renderByItem(ItemStack s, ItemDisplayContext ctx, PoseStack p, MultiBufferSource b, int i, int j) {
                    transform(p);
                }
                private static void transform(PoseStack stack) {
                    stack.mulPose(Axis.XP.rotationDegrees(-90F));
                }
            }
        """.trimIndent()
        write(input)
        assertEquals(4, pass.analyze(root).changeCount)
        held(input.replace("transform(p);", "transform(other);"))
        held(input.replace("transform(p);", "transform(p); transform(p);"))
        held(input.replace("transform(p);", "for (int k = 0; k < 2; k++) transform(p);"))
        held(input.replace("private static", "public static"))
    }

    private fun shifted(args: String = "0, RISE + drift, 0"): String =
        body.replace("public static void turn", """
            private static final double RISE = .875D;
            public static void turn
        """.trimIndent()).replace("pose.pushPose();", """
            pose.pushPose();
            float drift = (float) Math.sin(degrees) * .125F;
        """.trimIndent()).replace("1.25D, 2, 3", args)

    private fun migratedCoordinate(input: String, args: String) {
        val file = write(input)
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertTrue(dry.refusals.isEmpty())
        assertEquals(input, file.readText())
        assertEquals(dry, pass.apply(root))
        val out = file.readText()
        val call = "mpPoseFrame.translate(pose, $args);"
        assertEquals(1, out.split(call).size - 1)
        assertTrue(out.indexOf("pose.pushPose()") < out.indexOf(call))
        assertTrue(out.indexOf(call) < out.indexOf("degrees++"))
        assertEquals(1, out.split("degrees++").size - 1)
        assertFalse("import com.mojang.math.Axis;" in out)
    }

    @Test fun directFloatingLocalWithAnOwnerConstantKeepsItsOriginalSum() {
        val args = "0, RISE + drift, 0"
        migratedCoordinate(shifted(args), args)
        val out = root.resolve("src/main/java/proof/Orbit.java").readText()
        assertEquals(1, out.split("Math.sin(degrees)").size - 1)
        assertTrue(out.indexOf("Math.sin(degrees)") < out.indexOf("RISE + drift"))
    }

    @Test fun retainsParameterLocalSubtractionAndUnaryGrouping() {
        val args = "drift - degrees, 0, -((RISE) - drift)"
        migratedCoordinate(shifted(args), args)
    }

    @Test fun integerAdditionKeepsOverflowBeforeAnyWidening() {
        val args = "0, left + right, 0"
        migratedCoordinate(shifted(args).replace("float degrees)", "float degrees, int left, int right)"), args)
    }

    @Test fun addingTwoLongOperandsIsNotAnExactFloatWidening() {
        held(shifted("0, dx + offset, 0").replace("float degrees)", "float degrees, long dx, long offset)"))
        held(shifted("0, dx + offset, 0").replace("float degrees)", "float degrees, long dx, int offset)"))
    }

    @Test fun aCloserLongVariableMustNotBeCertifiedFromAnOwnerField() {
        held(shifted("0, RISE + delta, 0").replace("float degrees)", "float degrees, int delta)")
            .replace("pose.pushPose();", "long RISE = 9007199791611905L; pose.pushPose();"))
    }

    @Test fun aNonDominatingLocalIsNotTheFieldAtTheCall() {
        held(shifted("0, RISE + delta, 0").replace("float degrees)", "float degrees, int delta)")
            .replace("double RISE = .875D;", "long RISE = 9007199791611905L;")
            .replace("pose.pushPose();", "{ float RISE = 1F; } pose.pushPose();"))
        held(shifted("0, RISE + delta, 0").replace("float degrees)", "float degrees, int delta)")
            .replace("double RISE = .875D;", "long RISE = 9007199791611905L;")
            .replace("pose.popPose();", "float RISE = 1F; pose.popPose();"))
    }

    @Test fun arithmeticRequiresTwoResolvedPrimitiveScalars() {
        held(shifted().replace("float drift =", "Float drift ="))
        held(shifted().replace("float drift =", "var drift ="))
        held(shifted().replace("float drift =", "float axis = 0F, drift ="))
        held(shifted().replace("static final double", "static double"))
        held(shifted().replace("RISE + drift", "RISE + ((Number) drift).floatValue()"))
        held(shifted().replace("RISE + drift", "RISE + drift++"))
    }

    @Test fun anExplicitPrimitiveCastDoesNotNeedAnAdditiveProof() {
        val args = "(double) (steps + tick), 0, 0"
        val input = shifted(args).replace("float degrees)", "float degrees, int tick)")
            .replace("pose.pushPose();", "long steps = 9007199791611905L; pose.pushPose();")
        migratedCoordinate(input, args)
        // The helper stages an extra unmodified peer, so the single-file check must run first.
        held(input.replace(args, "steps + tick, 0, 0"))
        held(shifted(args).replace("float degrees)", "float degrees, long steps, int tick)"))
    }

    @Test fun parentCallbackAndModelSinkRemainInOrderAroundATranslatedFrame() {
        val source = """
            package proof;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Axis;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.model.EntityModel;
            public class Orbit extends EntityRenderer<Orb> {
                private static final double HEIGHT = .75D;
                @Override public void render(Orb orb, float yaw, float dt, PoseStack p, MultiBufferSource b, int light) {
                    p.pushPose();
                    float sway = yaw * dt;
                    p.translate(0, HEIGHT + sway, 0);
                    p.mulPose(Axis.YP.rotationDegrees(yaw));
                    EntityModel<Orb> mesh = lookup(orb);
                    mesh.renderToBuffer(p, layer(b), light, 0, 1F, 1F, 1F, 1F);
                    p.popPose();
                    super.render(orb, yaw, dt, p, b, light);
                }
            }
        """.trimIndent()
        val file = write(source)
        val a = pass.analyze(root)
        assertEquals(5, a.changeCount, a.toString())
        assertEquals(a, pass.apply(root))
        val target = file.readText()
        val positions = listOf("p.pushPose()", "float sway = yaw * dt", "translate(p, 0, HEIGHT + sway, 0)",
            "rotate(p,", "mesh.renderToBuffer(", "p.popPose()", "super.render(").map { target.indexOf(it) }
        assertTrue(positions.all { it >= 0 } && positions.zipWithNext().all { it.first < it.second })
    }

    @Test fun retainsDecimalAndHexadecimalFloatingLiteralOperands() {
        val args = "drift + 0.375D, 0x1.0p-5F - degrees, degrees + 0.5F"
        migratedCoordinate(shifted(args), args)
    }

    @Test fun keepsTheSignOfZeroAndAnExplicitPositiveLiteral() {
        val args = "(-0.0F) - (drift), +(0x1.0p-4D) + degrees, degrees - (-.25F)"
        migratedCoordinate(shifted(args), args)
    }

    @Test fun keepsTheIntegerSubexpressionBeforeInvocationConversion() {
        val args = "tick + 0x7fff_ffff, -2147483648 - tick, 2147483647 + 1"
        val input = shifted(args).replace("float degrees)", "float degrees, int tick)")
        migratedCoordinate(input, args)
    }

    @Test fun doesNotPromoteLiteralLongResultsThroughDouble() {
        fun withTick(args: String) = shifted(args).replace("float degrees)", "float degrees, int tick)")
        held(withTick("9007199791611905L + tick, 0, 0"))
        held(withTick("tick - (-9007199791611905L), 0, 0"))
        held(withTick("tick + (long) 1, 0, 0"))
    }

    @Test fun aLiteralIsNotEvidenceForTheOtherBinding() {
        held(shifted("drift + 0.25F, 0, 0").replace("float drift =", "Float drift ="))
        held(shifted("drift + 1, 0, 0").replace("float drift =", "var drift ="))
        held(shifted("drift + 1, 0, 0").replace("float drift = (float) Math.sin(degrees) * .125F;",
            "long drift = 9007199791611905L;"))
        held(shifted("RISE + 0.5, 0, 0").replace("static final double", "static double"))
    }

    @Test fun rejectsMutatingAndUnresolvedOperandsRatherThanFolding() {
        held(shifted("1F + drift++, 0, 0"))
        held(shifted("++drift - 0.5F, 0, 0"))
        held(shifted("Math.sin(degrees) + 1D, 0, 0"))
        held(shifted("(drift + 1F) + degrees, 0, 0"))
    }

    private fun spaced(input: String, stackImport: String = "com.mojang.blaze3d.vertex.PoseStack") {
        val file = write(input)
        val dry = pass.analyze(root)
        assertEquals(7, dry.changeCount, dry.toString())
        assertEquals(input, file.readText())
        assertEquals(dry, pass.apply(root))
        val out = file.readText()
        assertTrue("import $stackImport;" in out)
        assertFalse("com.mojang.math" in out || "mulPose(" in out)
        assertEquals(1, out.split("degrees++").size - 1)
        assertEquals(2, out.split("mpPoseFrame.rotate(").size - 1)
        assertEquals(0, pass.analyze(root).changeCount)
    }

    @Test fun whitespaceBetweenAxisNameSegmentsDoesNotHideTheTransform() {
        spaced(body.replace("com.mojang.math.Axis", "com . mojang.math . Axis"))
    }

    @Test fun keepsTheActualPoseStackImportSpelling() {
        val stack = "com.mojang.blaze3d.vertex . PoseStack"
        spaced(body.replace("com.mojang.blaze3d.vertex.PoseStack", stack), stack)
    }

    @Test fun foldedImportsDoNotShiftEditsInTheMethod() {
        val stack = "com.mojang.blaze3d.\r\n    vertex.PoseStack"
        spaced(body.replace("com.mojang.blaze3d.vertex.PoseStack", stack)
            .replace("com.mojang.math.Axis", "com.mojang.\r\n    math.Axis"), stack)
    }

    @Test fun commentsInAnImportThatWouldBeRemovedHoldTheFamily() {
        held(body.replace("math.Axis", "math./*chosen*/Axis"))
        held(body.replace("math.Axis", "math.// keep the source\nAxis"))
    }

    @Test fun wildcardCandidatesCannotBeLeftBehindByASiblingEdit() {
        held(body.replace("math.Axis;", "math.*;"))
        held(body.replace("vertex.PoseStack;", "vertex.*;"))
        held(body.replace("math.Axis;", "math.*;").replace("vertex.PoseStack;", "vertex.*;"))
    }

    @Test fun observesStaticAxisImportsWithoutTreatingThemAsTypedBindings() {
        held(body.replace("import com.mojang.math.Axis;", "import static com.mojang.math.Axis.*;")
            .replace("Axis.ZN", "ZN").replace("Axis.XP", "XP"))
        held(body.replace("import com.mojang.math.Axis;", "import static com.mojang.math.Axis.XP;")
            .replace("Axis.ZN", "XP").replace("Axis.XP.rotation(", "XP.rotation("))
    }

    @Test fun qualifiedAxisAndStackPathsCannotBeSilentlySkipped() {
        held(body.replace("import com.mojang.math.Axis;", "").replace("Axis.", "com.mojang . math.Axis."))
        held(body.replace("import com.mojang.blaze3d.vertex.PoseStack;", "")
            .replace("PoseStack pose", "com.mojang.blaze3d.vertex . PoseStack pose"))
    }

    @Test fun alreadyUnsupportedOperationsHoldEvenWhenTheImportIsSplit() {
        held(body.replace("math.Axis", "math . Axis").replace("pose.popPose();", "pose.last(); pose.popPose();"))
    }

    @Test fun escapedNamesStillRequireTheOriginalSourceRangeProof() {
        held(body.replace("math.Axis", "math." + "\\" + "u0041xis"))
        held(body.replace("mulPose", "mul" + "\\" + "u0050ose"))
    }

    private val prose = "com.mojang.math.Axis and com.mojang.blaze3d.vertex.PoseStack with mulPose"
    private fun noCandidate(text: String) {
        val file = write(text)
        val dry = pass.analyze(root)
        assertTrue(dry.refusals.isEmpty(), dry.toString())
        assertEquals(0, dry.changeCount)
        assertEquals(dry, pass.apply(root))
        assertEquals(text, file.readText())
    }

    @Test fun proseDoesNotDeclareEitherNativeOwner() {
        noCandidate("package proof;\n/** $prose */\npublic final class Orbit {}")
        noCandidate("package proof;\npublic final class Orbit { static final String NAME = \"$prose\"; }")
    }

    @Test fun sameNamedProjectCallsAndAClassCommentAreNotNativeImports() {
        noCandidate("// $prose\n" + body.replace("com.mojang.math.Axis", "local.Axis")
            .replace("com.mojang.blaze3d.vertex.PoseStack", "local.PoseStack"))
    }

    @Test fun explicitProjectOwnerWinsOverAnOnDemandPackage() {
        noCandidate(body.replace("com.mojang.math.Axis;", "com.mojang.math.*;\nimport local.Axis;"))
        noCandidate(body.replace("vertex.PoseStack;", "vertex.*;\nimport local.PoseStack;"))
    }

    @Test fun aCommentInAPeerCannotSuppressAnActualCandidate() {
        val peer = "package proof;\n/** $prose */\npublic class Other {}"
        val other = write(peer, "Other")
        spaced(body)
        assertEquals(peer, other.readText())
    }
}
