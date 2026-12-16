package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192SoundFactoriesTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192SoundFactories
    private val factory = "SoundEvent.createVariableRangeEvent"
    private val fixed = "SoundEvent.createFixedRangeEvent"
    private val helper = "modporter\$variableSound"
    private val ranged = "modporter\$fixedSound"
    private val sound = "net.minecraft.sounds.SoundEvent"
    private val location = "net.minecraft.resources.ResourceLocation"
    private val ordinary = """
        package sample;
        import $sound;
        import $location;
        public class Pitch {
            static SoundEvent ring(ResourceLocation key, float span) {
                return $factory(key);
            }
        }
    """.trimIndent()
    private val rangedText = ordinary.replace("$factory(key)", "$fixed(key, span)")

    private fun put(relative: String, text: String): Path {
        val file = root.resolve(relative)
        file.parent.createDirectories()
        file.writeText(text)
        return file
    }

    private fun planned(text: String, changes: Int = 0, holds: Int = 0): String {
        val file = put("src/main/java/sample/Pitch.java", text)
        val report = pass.analyze(root)
        assertEquals(text, file.readText())
        assertTrue(report.errors.isEmpty() && report.skipped.isEmpty() && report.fallbacks.isEmpty(), report.toString())
        assertEquals(changes, report.changes.size, report.toString())
        assertEquals(holds, report.refusals.size, report.toString())
        assertEquals(report, pass.apply(root))
        val output = file.readText()
        if (changes == 0) assertEquals(text, output) else {
            assertTrue(pass.analyze(root).changes.isEmpty())
            assertTrue(pass.analyze(root).refusals.isEmpty())
            assertFalse(output.contains("createVariableRangeEvent"))
            assertFalse(output.contains("createFixedRangeEvent"))
        }
        return output
    }

    @Test fun variableRangeForwardsTheExactLocation() {
        val out = planned(ordinary, 2)
        assertTrue("return $helper(key);" in out)
        assertTrue("private static $sound $helper($location location)" in out)
        assertTrue("return new $sound(location);" in out)
        assertFalse("range" in out)
    }

    @Test fun fixedRangeIsAFloatParameterNotAnExpressionRewrite() {
        val out = planned(rangedText, 2)
        assertTrue("return $ranged(key, span);" in out)
        assertTrue("private static $sound $ranged($location location, float range)" in out)
        assertTrue("return new $sound(location, range);" in out)
    }

    @Test fun respectTheOrderOfPotentiallyThrowingArguments() {
        val text = rangedText.replace("$fixed(key, span)", "$fixed(next(key), evaluate(span))")
        val out = planned(text, 2)
        assertTrue("return $ranged(next(key), evaluate(span));" in out)
        assertEquals(1, out.split("next(key)").size - 1)
        assertEquals(1, out.split("evaluate(span)").size - 1)
    }

    @Test fun everyFloatingPointValuePassesThroughUnchanged() {
        for (arg in listOf("-0.0f", "Float.NaN", "Float.POSITIVE_INFINITY", "-14.5F"))
            assertTrue("$ranged(key, $arg)" in planned(rangedText.replace("key, span)", "key, $arg)"), 2))
    }

    @Test fun conversionAndUnboxingRemainAtTheCallSite() {
        for (type in listOf("int", "Float", "long", "float"))
            assertTrue("$ranged(key, span)" in planned(rangedText.replace("float span", "$type span"), 2))
    }

    @Test fun qualifiedFactoryDoesNotIntroduceAnImport() {
        val out = planned(ordinary.replace("import $sound;", "").replace("SoundEvent", sound), 2)
        assertFalse("import $sound;" in out)
    }

    @Test fun staticFieldsMayDelayTheCallInALambda() {
        val text = ordinary.substringBefore("    static") +
            "    static java.util.function.Supplier<SoundEvent> make = () -> $factory(new ResourceLocation(\"sample\", \"ping\"));\n}"
        assertTrue("() -> $helper(new ResourceLocation(\"sample\", \"ping\"))" in planned(text, 2))
    }

    @Test fun staticInitializerKeepsClassInitializationAfterLocationConstruction() {
        val text = ordinary.substringBefore("    static") +
            "    static { $factory(new ResourceLocation(\"sample\", \"ping\")); }\n}"
        assertTrue("static { $helper(new ResourceLocation" in planned(text, 2))
    }

    @Test fun nestedCallsAreIndependentNonOverlappingTokens() {
        val text = ordinary.replace("$factory(key)", "$factory($fixed(key, span).getLocation())")
        val out = planned(text, 3)
        assertTrue("$helper($ranged(key, span).getLocation())" in out)
    }

    @Test fun reuseOneDeclarationForEveryCallOfTheSameArity() {
        val out = planned(ordinary.replace("return", "if (span == 0) return $factory(null); return"), 3)
        assertEquals(1, out.split("private static $sound $helper(").size - 1)
    }

    @Test fun preserveTabsCrlfAndArgumentComments() {
        val out = planned(ordinary.replace("\n", "\r\n").replace("    ", "\t")
            .replace("$factory(key)", "$factory /*call*/ ( /*data*/ key )"), 2)
        assertTrue("$helper /*call*/ ( /*data*/ key )" in out)
        assertFalse("\n" in out.replace("\r\n", ""))
    }

    @Test fun fieldShadowsTheImportedTypeName() {
        planned(ordinary.replace("class Pitch {", "class Pitch { static Factory SoundEvent;"), holds = 1)
    }

    @Test fun parameterAndLocalShadowsStopThePlan() {
        planned(ordinary.replace("float span", "Factory SoundEvent"), holds = 1)
        planned(ordinary.replace("return", "Factory SoundEvent = load(); return"), holds = 1)
    }

    @Test fun wrongOwnerOrQuotedNameIsNotEvidence() {
        planned(ordinary.replace("import $sound;", "import alternate.SoundEvent;"))
        planned(ordinary.replace("$factory(key)", "null /* $factory(key) */"))
        planned(ordinary.replace("$factory(key)", "alternate.SoundEvent.createVariableRangeEvent(key)"))
        planned(ordinary.replace("$factory(key)", "new SoundEvent(key)"))
    }

    @Test fun wildcardAndExplicitStaticImportsStayClosed() {
        planned(ordinary.replace("import $sound;", "import net.minecraft.sounds.*;"), holds = 1)
        planned(ordinary.replace("import $sound;", "import $sound; import static $sound.*;")
            .replace(factory, "createVariableRangeEvent"), holds = 1)
        planned(ordinary.replace("import $sound;", "import $sound; import static $sound.createVariableRangeEvent;")
            .replace("return $factory", "return createVariableRangeEvent"), holds = 1)
    }

    @Test fun inheritedOrGenericScopesNeedAnIndependentProof() {
        planned(ordinary.replace("Pitch {", "Pitch extends Host {"), holds = 1)
        planned(ordinary.replace("Pitch {", "Pitch<T> {"), holds = 1)
        planned(ordinary.replace("Pitch {", "Pitch implements Marker {"), holds = 1)
        planned(ordinary.replace("static SoundEvent", "SoundEvent"), holds = 1)
    }

    @Test fun aMethodReferencePreservesAllCallsInTheFile() {
        val text = ordinary.replace("return", "java.util.function.Function<ResourceLocation, SoundEvent> f = " +
            "SoundEvent::createVariableRangeEvent; return")
        planned(text, holds = 1)
    }

    @Test fun refuseExplicitTypeArgumentsAndUnknownArity() {
        planned(ordinary.replace(factory, "SoundEvent.<Object>createVariableRangeEvent"), holds = 1)
        planned(ordinary.replace("$factory(key)", "$factory(key, span)"), holds = 1)
        planned(rangedText.replace("$fixed(key, span)", "$fixed(key)"), holds = 1)
    }

    @Test fun doNotRemoveCommentsBetweenReceiverAndMember() {
        planned(ordinary.replace(factory, "SoundEvent /*note*/ . createVariableRangeEvent"), holds = 1)
    }

    @Test fun neverStealAnExistingBridgeName() {
        planned(ordinary.replace("class Pitch {", "class Pitch { static int $helper;"), holds = 1)
        planned(rangedText.replace("class Pitch {", "class Pitch { static int $ranged;"), holds = 1)
    }

    @Test fun anExactGeneratedOwnerDisablesEveryChange() {
        put("src/generated/java/net/minecraft/sounds/SoundEvent.java",
            "package net.minecraft.sounds; class SoundEvent {}")
        planned(ordinary, holds = 1)
    }

    @Test fun replacementOfTheLocationTypeIsAlsoUnsafe() {
        put("src/main/java/net/minecraft/resources/ResourceLocation.java",
            "package net.minecraft.resources; class ResourceLocation {}")
        planned(rangedText, holds = 1)
    }

    @Test fun rejectAMixinOnANativeSoundOwnerInAPeerFile() {
        put("src/main/java/sample/Hooks.java",
            "package sample; @org.spongepowered.asm.mixin.Mixin($sound.class) class Hooks {}")
        planned(ordinary, holds = 1)
    }

    @Test fun literalNetNameCannotCaptureTheGeneratedSignature() {
        planned(ordinary.replace("class Pitch {", "class Pitch { static int net;"), holds = 1)
    }

    @Test fun aSeparateUnprovedSiteCancelsEarlierPlans() {
        val peer = ordinary.replace("class Pitch", "class Other").replace("static SoundEvent", "SoundEvent")
        val file = put("src/main/java/sample/Other.java", peer)
        planned(ordinary, holds = 1)
        assertEquals(peer, file.readText())
    }
}
