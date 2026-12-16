package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ItemStackCopyTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192ItemStackCopy
    private val stack = "net.minecraft.world.item.ItemStack"
    private val helper = "net.minecraftforge.items.ItemHandlerHelper"
    private val call = "value.copyWithCount(1)"
    private val original = """
        package demo;
        import $stack;
        public class View {
            public static Object take(ItemStack value) {
                return $call;
            }
        }
    """.trimIndent()

    private fun plan(n: Int = 1, variable: String = "value") =
        "($variable.isEmpty() ? $stack.EMPTY : $helper.copyStackWithSize($variable, $n))"

    private fun source(file: String, text: String) = dir.resolve(file).also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private fun verify(before: String, expected: String, changes: Int = 1, refused: Int = 0) {
        val p = source("src/main/java/demo/View.java", before)
        val dry = pass.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(changes, dry.changes.size, dry.toString())
        assertEquals(refused, dry.refusals.size, dry.toString())
        assertEquals(before, p.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(expected, p.readText())
        if (changes > 0) {
            assertTrue(pass.apply(dir).changes.isEmpty())
            assertEquals(expected, p.readText())
        }
    }

    private fun hold(text: String) = verify(text, text, 0, 1)
    private fun untouched(text: String) = verify(text, text, 0, 0)
    private fun direct(text: String = original) = verify(text, text.replace(call, plan()))

    @Test fun registeredAfterExistingMatrixPasses() {
        assertEquals(setOf("forge1192-item-stack-copy"), pass.registeredRuleIds)
        assertTrue(pass.order > Forge1192StageMatrixFlow.order)
    }

    @Test fun emptyCheckMustGuardTheHelper() = direct()

    @Test fun fullyQualifiedParameterKeepsItsType() =
        direct(original.replace("import $stack;", "").replace("ItemStack value", "$stack value"))

    @Test fun finalParameterAndInstanceMemberNeedNoReceiverHoist() =
        direct(original.replace("static ", "").replace("ItemStack value", "final ItemStack value"))

    @Test fun returnFromExistingControlFlow() = direct(original.replace("return", "if (value == null) return null; return"))

    @Test fun chainedInvocationRemainsParenthesized() = direct(original.replace(call, "$call.getCount()"))

    @Test fun otherArgumentsStayInPlace() =
        direct(original.replace(call, "store(first(), $call, last())"))

    @Test fun initializerKeepsItsExistingVariableAndTrivia() =
        direct(original.replace("return $call;", "var item = $call; // original\n        return item;"))

    @Test fun tabAndCrLfOffsetsAndInlineSpace() {
        val text = original.replace("\n", "\r\n").replace("        return", "\treturn")
            .replace(call, "value . copyWithCount ( 1 )")
        verify(text, text.replace("value . copyWithCount ( 1 )", plan()))
    }

    @Test fun multipleIndependentSitesArePlannedTogether() {
        val before = original.replace("return $call;", "var first = $call; return value.copyWithCount(17);")
        verify(before, before.replace(call, plan()).replace("value.copyWithCount(17)", plan(17)), 2)
    }

    @Test fun maximumPositiveIntIsNotTruncated() =
        verify(original.replace("(1)", "(2147483647)"), original.replace(call, plan(2147483647)))

    @Test fun helperZeroShortcutWouldLoseTheOriginalCopy() = hold(original.replace("(1)", "(0)"))

    @Test fun countMustBeAPlainPositiveDecimalInt() {
        for (n in listOf("-2", "(1)", "0x1", "01", "1L", "1_0", "2147483648", "", "1, 2"))
            hold(original.replace("(1)", "($n)"))
    }

    @Test fun neverDeferAnArgumentReadWriteOrThrow() {
        for (n in listOf("value.getCount()", "next()", "++counter", "constant"))
            hold(original.replace("(1)", "($n)"))
    }

    @Test fun mixedUnsupportedShapeDiscardsTheEntirePlan() =
        hold(original.replace("return $call;", "var first = $call; return value.copyWithCount(0);"))

    @Test fun statementExpressionCannotBecomeAConditional() =
        hold(original.replace("return $call;", "$call; return value;"))

    @Test fun preserveInterveningTriviaAndUnprovedTypeArguments() {
        for (trivia in listOf("/*keep*/", "\n", "<String>"))
            hold(original.replace(".copy", ".$trivia" + "copy"))
    }

    @Test fun noMutableParameterOrDelayedCapture() {
        hold(original.replace("return", "value = value.copy(); return"))
        hold(original.replace("return", "return (java.util.function.Supplier<Object>) () ->"))
    }

    @Test fun referencesAreNotDirectCalls() {
        hold(original.replace(call, "value::copyWithCount"))
        hold(original.replace(call, "ItemStack::copyWithCount"))
    }

    @Test fun noSecondObservationOfAFieldOrLocalAlias() {
        hold(original.replace("public static Object take(ItemStack value)",
            "private static ItemStack value; public static Object take()"))
        hold(original.replace("ItemStack value", "ItemStack input").replace("return", "ItemStack value = input; return"))
        hold(original.replace(call, "ItemStack.EMPTY.copyWithCount(1)"))
    }

    @Test fun aPackageRootCanBeShadowedByAnyBinding() {
        hold(original.replace("value", "net"))
        hold(original.replace("return", "int net = 1; return"))
        hold(original.replace("public static", "private static int net; public static"))
        hold(original.replace("class View", "class View<net>"))
        hold(original.replace("return", "if ((Object) value instanceof String net) return null; return"))
    }

    @Test fun sourcesCannotRebindTheNativeClassOrHelper() {
        val f = "src/generated/java/other/Extra.java"
        for (decl in listOf("package net.minecraft.world.item; class ItemStack {}",
            "package net.minecraftforge.items; class ItemHandlerHelper {}",
            "package net; class minecraftforge {}", "package demo; class net {}")) {
            val p = source(f, decl)
            hold(original)
            assertEquals(decl, p.readText())
        }
    }

    @Test fun unreviewedAncestorsAndMembersCanChangeResolution() {
        hold(original.replace("class View", "class View extends Base"))
        hold(original.replace("class View", "class View implements API"))
        hold(original.replace("class View {", "class View { interface ItemStack { Object copyWithCount(int n); }"))
        hold(original.replace("static Object", "static <ItemStack> Object"))
    }

    @Test fun directEntityAncestryAndQualifiedCopy() {
        val view = original.replace("import $stack;", "import net.minecraft.world.entity.Entity;")
            .replace("class View", "abstract class View extends Entity").replace("ItemStack value", "$stack value")
        direct(view)
        source("src/test/java/other/Base.java", "package net.minecraft.commands; class CommandSource {}")
        hold(view)
    }

    @Test fun wildcardAndStaticImportsAreNotOwnerEvidence() {
        hold(original.replace("import $stack;", "import $stack; import side.*;"))
        hold(original.replace("import $stack;", "import $stack; import static side.Tools.net;"))
        untouched(original.replace("import $stack;", "import net.minecraft.world.item.*;"))
    }

    @Test fun aDifferentProjectTypeRetainsItsOwnMethod() {
        untouched(original.replace("import $stack;", "import sample.ItemStack;"))
        untouched(original.replace("ItemStack value", "Other value"))
        untouched(original.replace(call, "copyWithCount(1)"))
    }

    @Test fun documentationAndStringsAreNotCalls() {
        untouched(original.replace(call, "\"$call\""))
        untouched(original.replace(call, "value.copy() /* $call */"))
    }

    @Test fun openAdditionalLanguagesCannotCertifyAnOwner() {
        source("src/main/kotlin/demo/Test.kt", "package demo; class Demo")
        hold(original)
    }

    @Test fun aNestedBuildIsOnlyAnOwnerWitness() {
        val base = "src/support/"
        source(base + "build.gradle", "// not executed")
        source(base + "settings.gradle", "// not executed")
        val witness = source(base + "src/main/java/side/View.java", original.replace("package demo;", "package side;"))
        direct()
        assertTrue(call in witness.readText())
        witness.writeText("package net.minecraftforge.items; class ItemHandlerHelper {}")
        hold(original)
    }

    private val handler = """
        package demo;
        import $stack;
        import external.Builder;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
        @Mixin(value = Builder.class, remap = false)
        abstract class View {
            @Inject(method = "process", at = @At("HEAD"), cancellable = true)
            private static void observe(ItemStack value, CallbackInfoReturnable<Integer> answer) {
                var count = $call.getCount();
                answer.setReturnValue(count);
            }
        }
    """.trimIndent()

    @Test fun independentStaticHandlerKeepsEverySelector() = direct(handler)

    @Test fun doNotChangeRemappedOrNonHeadHandlers() {
        for (form in listOf(handler.replace("false", "true"), handler.replace("HEAD", "RETURN"),
            handler.replace("private static", "private"), handler.replace("process", "copyWithCount"),
            handler.replace("external.Builder", "net.minecraft.world.Builder"),
            handler.replace("injection.Inject", "injection.Shadow")))
            hold(form)
    }

    @Test fun aProjectTransformationOfTheCopyOwnerBlocksThePlan() {
        source("src/main/java/side/Hook.java", "package side; @Mixin(ItemStack.class) class Hook {}")
        hold(original)
    }

    @Test fun typedReferenceMustHoldForTheParameterToo() {
        val before = original.replace("Object take", "java.util.function.IntFunction<ItemStack> take")
        hold(before.replace(call, "value::copyWithCount"))
        hold(before.replace(call, "(value)::copyWithCount"))
    }

    @Test fun anUnboundReferenceCanBeFullyQualified() {
        val before = original.replace("Object take", "java.util.function.BiFunction<ItemStack,Integer,ItemStack> take")
        hold(before.replace(call, "$stack::copyWithCount"))
    }

    @Test fun nativeEmptyMemberReferenceIsNotAnUnrelatedType() {
        val before = original.replace("Object take", "java.util.function.IntFunction<ItemStack> take")
        hold(before.replace(call, "ItemStack.EMPTY::copyWithCount"))
        hold(before.replace(call, "$stack.EMPTY::copyWithCount"))
    }

    @Test fun boundProjectReferencesAreLeftAloneEvenWithTheNativeName() {
        val before = original.replace("Object take", "java.util.function.IntFunction<Object> take")
        untouched(before.replace("ItemStack value", "Other value").replace(call, "value::copyWithCount"))
        untouched(before.replace("ItemStack value", "Other ItemStack").replace(call, "ItemStack::copyWithCount"))
    }
}
