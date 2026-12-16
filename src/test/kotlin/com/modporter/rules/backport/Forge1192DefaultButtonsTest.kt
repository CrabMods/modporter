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

class Forge1192DefaultButtonsTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192DefaultButtons
    private val button = "net.minecraft.client.gui.components.Button"
    private val component = "net.minecraft.network.chat.Component"
    private val screen = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
    private val helper = "modporter\$boundedButton"
    private val head = "Button.builder(message, press)"
    private val bounds = ".bounds(x, y, 120, 20)"
    private val chain = "$head$bounds.build()"
    private val instance = """
        package sample;
        import $button;
        import $component;
        class Choices {
            Button make(Component message, Button.OnPress press, int x, int y) {
                return $chain;
            }
        }
    """.trimIndent()

    private fun put(path: String, text: String): Path {
        val file = root.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
        return file
    }

    private fun planned(text: String, edits: Int = 0, holds: Int = 0): String {
        val file = put("src/main/java/sample/Choices.java", text)
        val report = pass.analyze(root)
        assertEquals(text, file.readText())
        assertTrue(report.errors.isEmpty() && report.skipped.isEmpty() && report.fallbacks.isEmpty(), report.toString())
        assertEquals(edits, report.changes.size, report.toString())
        assertEquals(holds, report.refusals.size, report.toString())
        assertEquals(report, pass.apply(root))
        val after = file.readText()
        if (edits == 0) assertEquals(text, after) else {
            assertFalse(after.contains("Button.builder("))
            val again = pass.analyze(root)
            assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
        }
        return after
    }

    private fun holds(text: String) = planned(text, holds = 1)

    @Test fun theDefaultFieldComesBetweenArgumentLists() {
        val out = planned(instance, 2)
        assertTrue("return $helper(message, press, Button.NO_TOOLTIP, x, y, 120, 20);" in out)
        assertTrue("private static Button $helper(Component label, Button.OnPress press," in out)
        assertTrue("Button.OnTooltip tooltip, int x, int y, int width, int height)" in out)
        assertTrue("return new Button(x, y, width, height, label, press, tooltip);" in out)
    }

    @Test fun staticContextDoesNotRequireAnInstance() {
        planned(instance.replace("Button make", "static Button make"), 2)
    }

    @Test fun methodArgumentsAreNotTransposedOrRepeated() {
        val out = planned(instance.replace(head, "Button.builder(fetch(), listen())")
            .replace(bounds, ".bounds(x++, x + y, ++y, x / y)"), 2)
        assertTrue("return $helper(fetch(), listen(), Button.NO_TOOLTIP, x++, x + y, ++y, x / y);" in out)
    }

    @Test fun keepLazyConditionalEvaluationAndEmitTheBridgeOnce() {
        val out = planned(instance.replace("return $chain", "return x > y ? $chain : $chain"), 3)
        assertTrue("return x > y ? $helper(" in out)
        assertTrue(" : $helper(" in out)
        assertEquals(2, out.split("private static Button $helper").size)
    }

    @Test fun bothLambdaBodiesAndBoundsKeepTheirOwnComments() {
        val out = planned(instance.replace(head, "Button.builder(message, b -> { log(b); /* keep */ })")
            .replace(bounds, "\n          .bounds(x, y, /* measured */ 120, 20)"), 2)
        assertTrue("b -> { log(b); /* keep */ }, Button.NO_TOOLTIP,\n          x, y, /* measured */ 120, 20" in out)
    }

    @Test fun crlfAndTabsDoNotShiftSourceSpans() {
        val out = planned(instance.replace("    ", "\t").replace("\n", "\r\n"), 2)
        assertFalse("\n" in out.replace("\r\n", ""))
    }

    @Test fun containerScreenWithUnrelatedOnDemandImports() {
        val text = instance.replace("class Choices {", "import $screen;\nimport java.util.*;\n" +
            "abstract class Choices extends AbstractContainerScreen<ChestMenu> {")
        val out = planned(text.replace(chain, "addRenderableWidget($chain)"), 2)
        assertTrue("addRenderableWidget($helper(" in out)
    }

    @Test fun anEarlierScreenPassOwnsDirectScreenSubclasses() {
        planned(instance.replace("class Choices {", "import net.minecraft.client.gui.screens.Screen;\n" +
            "abstract class Choices extends Screen {"))
    }

    @Test fun builderEscapesNeedASeparateRule() {
        holds(instance.replace(chain, head))
        holds(instance.replace(chain, "$head.build()"))
        holds(instance.replace(bounds, ".pos(x, y).size(90, 10)"))
    }

    @Test fun customNarrationTooltipAndForgeFactoryAreNotDefaults() {
        holds(instance.replace(bounds, "$bounds.tooltip(null)"))
        holds(instance.replace(bounds, ".createNarration(src -> src.get())$bounds"))
        holds(instance.replace(".build()", ".build(builder -> null)"))
    }

    @Test fun noExplicitTypeArgumentsOrDifferentArity() {
        holds(instance.replace("Button.builder", "Button.<Object>builder"))
        holds(instance.replace(bounds, ".<Integer>bounds(x, y, 120, 20)"))
        holds(instance.replace(bounds, ".bounds(x, y, 120)"))
        holds(instance.replace(head, "Button.builder(message)"))
    }

    @Test fun typeReceiversMustBeProven() {
        holds(instance.replace("import $button;", "import net.minecraft.client.gui.components.*;"))
        holds(instance.replace("import $component;", ""))
        holds(instance.replace(head, "$button.builder(message, press)"))
    }

    @Test fun staticImportsAndMethodReferencesAreSeparateLinkage() {
        holds(instance.replace("class Choices", "import static $button.builder;\nclass Choices")
            .replace(head, "builder(message, press)"))
        holds(instance.replace("class Choices", "import static $button.*;\nclass Choices")
            .replace(head, "builder(message, press)"))
        holds(instance.replace(chain, "Button::builder"))
    }

    @Test fun shadowingFieldsAndParametersAreNotNativeFactories() {
        holds(instance.replace("class Choices {", "class Choices { Factory Button;"))
        holds(instance.replace("int x", "Factory Button"))
        holds(instance.replace("return", "Factory Button = local; return"))
    }

    @Test fun typePatternCannotCaptureButton() {
        holds(instance.replace("return $chain;", "if (message instanceof Factory Button) return $chain; return null;"))
    }

    @Test fun memberTypesAndTypeParametersCannotCaptureTheBridge() {
        holds(instance.replace("class Choices {", "class Choices { static class Button {}"))
        holds(instance.replace("Button make", "<Component> Button make"))
    }

    @Test fun doNotIntroduceAMethodOnAnUnprovedHost() {
        holds(instance.replace("Choices {", "Choices<T> {"))
        holds(instance.replace("Choices {", "Choices extends Base {"))
        holds(instance.replace("Choices {", "Choices implements Runner {"))
        holds(instance.replace("class Choices", "@Mixin(Service.class) class Choices"))
    }

    @Test fun initializersAndNestedClassesStayClosed() {
        holds(instance.replace("class Choices {", "class Choices { static class Inner {") + "}")
        holds(instance.replace("class Choices {", "class Choices { Button first = $chain;"))
        holds(instance.replace("return $chain;", "return new Object() { Button get() { return $chain; } }.get();"))
    }

    @Test fun aHelperNameAlreadyInUseStopsTheWholePlan() {
        holds(instance.replace("class Choices {", "class Choices { static int $helper;"))
    }

    @Test fun overlappingSpansCannotPartiallyRewrite() {
        holds(instance.replace(head, "Button.builder(message, b -> sink($chain))"))
    }

    @Test fun noncanonicalPunctuationNeverDropsAComment() {
        holds(instance.replace("Button.builder", "Button /* owner */ .builder"))
        holds(instance.replace(bounds, " /* next */ $bounds"))
        holds(instance.replace(".build()", ".build(/* comment */)"))
    }

    @Test fun distinctOwnerAndCommentDoNotGiveAFalseHit() {
        planned(instance.replace("import $button;", "import alternate.Button;"))
        planned(instance.replace(head, "other.Button.builder(message, press)"))
        planned(instance.replace(chain, "null /* $chain */"))
    }

    @Test fun earlierLegacyConstructorsAreNotRewritten() {
        planned(instance.replace(chain, "new Button(x, y, 120, 20, message, press)"))
    }

    @Test fun generatedSdkOwnerIsARealConflict() {
        put("src/generated/java/other/Mask.java", "package net.minecraft.client.gui.components; class Button {}")
        holds(instance)
    }

    @Test fun anSdkTypeInTestsIsNotAFreeName() {
        put("src/test/java/other/Shadow.java", "package net.minecraft.network.chat; interface Component {}")
        holds(instance)
    }

    @Test fun aBuilderMixinDisablesAnOtherwiseWellFormedCall() {
        put("src/main/java/other/Changes.java", "package other; @Mixin($button.Builder.class) class Changes {}")
        holds(instance)
    }

    @Test fun aRefusalInAnotherFileLeavesEveryCallIntact() {
        val other = instance.replace("Choices", "Second").replace(bounds, ".width(120)")
        val second = put("src/main/java/sample/Second.java", other)
        holds(instance)
        assertEquals(other, second.readText())
    }

    @Test fun unrelatedAtypicalNamesDoNotOverrideAnExplicitSingleImport() {
        put("src/main/java/sample/Button.java", "package sample; class Button {}")
        planned(instance, 2)
    }
}
