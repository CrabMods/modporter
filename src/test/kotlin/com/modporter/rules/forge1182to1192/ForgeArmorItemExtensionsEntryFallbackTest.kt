package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeArmorItemExtensionsEntryFallbackTest {
    @TempDir lateinit var project: Path

    @Test fun capturesBeforeAuthoredWriteAndReturnsTheCapturedValue() {
        val out = rewrite("")
        val capture = out.indexOf("final HumanoidModel<?> modporterArmorEntryFallback = original;")
        val assignment = out.indexOf("final HumanoidModel<?> modporterArmorResult = (original = null);")
        val result = out.indexOf("return modporterArmorResult == null ? modporterArmorEntryFallback : modporterArmorResult;")
        assertTrue(capture >= 0 && capture < assignment && assignment < result)
    }

    @Test fun existingBaseAndFirstSuffixAreNotTaken() {
        val out = rewrite("int modporterArmorEntryFallback; int modporterArmorEntryFallback1;")
        assertTrue(out.contains("final HumanoidModel<?> modporterArmorEntryFallback2 = original;"))
        assertTrue(out.contains("== null ? modporterArmorEntryFallback2 :"))
    }

    @Test fun bothTemporariesAvoidFieldsReferencedByTheReturnExpression() {
        val expression = "modporterArmorResult1 ? modporterArmorResult : (original = null)"
        val out = rewrite(
            "HumanoidModel<?> modporterArmorResult; boolean modporterArmorResult1; " +
                "int modporterArmorEntryFallback; int modporterArmorEntryFallback1;",
            expression,
        )
        assertTrue(out.contains("final HumanoidModel<?> modporterArmorEntryFallback2 = original;"))
        assertTrue(out.contains("final HumanoidModel<?> modporterArmorResult2 = $expression;"))
        assertTrue(out.contains("return modporterArmorResult2 == null ? modporterArmorEntryFallback2 : modporterArmorResult2;"))
    }

    @Test fun resultUsesFirstFreeSuffixEvenWithHigherSuffixesPresent() {
        val out = rewrite("int modporterArmorResult; int modporterArmorResult2;")
        assertTrue(out.contains("final HumanoidModel<?> modporterArmorResult1 = (original = null);"))
        assertTrue(out.contains("return modporterArmorResult1 == null ? modporterArmorEntryFallback : modporterArmorResult1;"))
    }

    @Test fun escapedFieldUsesItsJavaNameForFreshnessOnly() {
        val field = "modporterArmorResul\\u0074"
        val out = rewrite("HumanoidModel<?> $field;", field)
        assertTrue(out.contains("final HumanoidModel<?> modporterArmorResult1 = $field;"))
        assertTrue(out.contains("return modporterArmorResult1 == null ? modporterArmorEntryFallback : modporterArmorResult1;"))
    }

    @Test fun mainTargetDeclarationPreservesTheHook() {
        assertTargetConflict("src/main/java")
    }

    @Test fun generatedTargetDeclarationPreservesTheHook() {
        assertTargetConflict("src/generated/java")
    }

    @Test fun unavailableCensusDoesNotBypassTheOwnerGuard() {
        declareInterface("src/main/java", "net.minecraftforge.client.extensions.common")
        project.resolve("src/generated/java").createDirectories()
            .resolve("Unfinished.java").writeText("public class Unfinished {")
        assertRetained("armor source-owner census unavailable")
    }

    @Test fun sameSimpleNameInAnotherPackageAllowsTheHook() {
        declareInterface("src/main/java", "example.client")
        val out = rewrite("")
        assertTrue(out.contains("import net.minecraftforge.client.extensions.common.IClientItemExtensions;"))
        assertTrue(out.contains("getHumanoidArmorModel("))
    }

    private val referenceMembers = """
        private interface Hook {
            HumanoidModel<?> apply(LivingEntity entity, ItemStack stack, EquipmentSlot slot, HumanoidModel<?> model);
        }
        private static Hook saved;
        private static HumanoidModel<?> save(HumanoidModel<?> model, Hook hook) {
            saved = hook;
            return model;
        }
    """.trimIndent()

    @Test fun preservesSelfReferenceAndDeclarationWhenTheHelperMayKeepTheHook() {
        val file = writeHook(referenceMembers, "save(original, this::getArmorModel)")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun preservesTheOriginalDirectCallRefusal() {
        val file = writeHook("", "entity == null ? original : this.getArmorModel(null, stack, slot, original)")
        assertSkipped(file, "armor hook has an unproven callback or result shape")
    }

    private val otherMethod = """
        public HumanoidModel<?> getArmorModel(LivingEntity entity, ItemStack stack,
                EquipmentSlot slot, HumanoidModel<?> model) { return null; }
    """.trimIndent()

    @Test fun anotherObjectMaySupplyTheMethodReference() {
        val member = referenceMembers + " class Preview { $otherMethod } Preview other = new Preview();"
        val out = rewrite(member, "save(original, other::getArmorModel)")
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains("save(original, other::getArmorModel)"))
    }

    @Test fun qualifiedOuterThisStillRefersToTheEnclosingItem() {
        val member = referenceMembers + " " + otherMethod
        val expression = "save(original, ArmorFallbackReassignment.this::getArmorModel)"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    private val deferredMembers = referenceMembers + "\n" + """
        private static class Deferred {
            Deferred next() { return this; }
            HumanoidModel<?> orElse(HumanoidModel<?> model) { return model; }
        }
        private static Deferred defer(Hook hook) {
            saved = hook;
            return new Deferred();
        }
    """.trimIndent()

    @Test fun preservesSelfReferenceOnTheReceiverOfTheReturnCall() {
        val file = writeHook(deferredMembers, "defer(this::getArmorModel).orElse(original)")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun followsAChainOfReceiverCallsBeforeDeciding() {
        val file = writeHook(deferredMembers, "defer(this::getArmorModel).next().orElse(original)")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun aNamedReceiverMaySupplyAChainedReference() {
        val member = deferredMembers + " class Preview { $otherMethod } Preview other = new Preview();"
        val expression = "defer(other::getArmorModel).orElse(original)"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun aChainedOuterThisStillBelongsToTheItem() {
        val expression = "defer(ArmorFallbackReassignment.this::getArmorModel).orElse(original)"
        val out = rewrite(deferredMembers + " " + otherMethod, expression)
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun aNestedAnonymousReceiverHasItsOwnThis() {
        val member = deferredMembers + " class Preview { $otherMethod }"
        val expression =
            "new Preview() { Deferred keep() { return defer(this::getArmorModel); } }.keep().orElse(original)"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun preservesASelfReferenceInsideAGroupedReturnCall() {
        val file = writeHook(referenceMembers, "(save(original, this::getArmorModel))")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun preservesAGroupedSelfReferenceArgument() {
        val file = writeHook(referenceMembers, "save(original, (this::getArmorModel))")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun groupingDoesNotHideASelfReferenceOnTheReceiverChain() {
        val file = writeHook(deferredMembers, "((defer(((this::getArmorModel))).next().orElse(original)))")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun keepsGroupingAroundAnotherObjectsMethodReference() {
        val member = referenceMembers + " class Preview { $otherMethod } Preview other = new Preview();"
        val expression = "(save(original, (other::getArmorModel)))"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun groupedOuterThisStillRefersToTheEnclosingItem() {
        val member = referenceMembers + " " + otherMethod
        val expression = "save(original, (ArmorFallbackReassignment.this::getArmorModel))"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun groupingDoesNotEnterAnotherAnonymousClassBody() {
        val member = deferredMembers + " class Preview { $otherMethod }"
        val expression =
            "(new Preview() { Deferred keep() { return defer((this::getArmorModel)); } }.keep().orElse(original))"
        val out = rewrite(member, expression)
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun preservesASelfReferenceOnAGroupedCallReceiver() {
        val file = writeHook(deferredMembers, "(defer(this::getArmorModel)).orElse(original)")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun preservesAReferenceOnGroupedThis() {
        val file = writeHook(deferredMembers, "defer((this)::getArmorModel).orElse(original)")
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun followsOnlyGroupedCallReceiversBackToTheReference() {
        val expression = "((defer(((this))::getArmorModel)).next()).orElse(original)"
        val file = writeHook(deferredMembers, expression)
        assertSkipped(file, "this::getArmorModel can expose the original null result; armor hook left unchanged")
    }

    @Test fun keepsAGroupedReferenceOnAnotherObject() {
        val member = deferredMembers + " class Preview { $otherMethod } Preview other = new Preview();"
        val expression = "(defer((other)::getArmorModel)).orElse(original)"
        val out = rewrite(member, expression)
        assertTrue(out.contains(member))
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun groupedQualifiedThisStillBelongsToTheEnclosingItem() {
        val expression = "(defer((ArmorFallbackReassignment.this)::getArmorModel)).orElse(original)"
        val out = rewrite(deferredMembers + " " + otherMethod, expression)
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun groupedCallReceiverDoesNotDescendIntoAnAnonymousClass() {
        val member = deferredMembers + " class Preview { $otherMethod }"
        val expression =
            "(new Preview() { Deferred keep() { return defer((this)::getArmorModel); } }.keep()).orElse(original)"
        val out = rewrite(member, expression)
        assertTrue(out.contains("getHumanoidArmorModel("))
        assertTrue(out.contains(expression))
    }

    @Test fun mainSourceDeclarationPreservesTheHook() {
        declareSourceHook("src/main/java", "net.minecraftforge.client")
        assertRetained("project declares net.minecraftforge.client.IItemRenderProperties")
    }

    @Test fun generatedSourceDeclarationPreservesTheHook() {
        declareSourceHook("src/generated/java", "net.minecraftforge.client")
        assertRetained("project declares net.minecraftforge.client.IItemRenderProperties")
    }

    @Test fun sourceInterfaceInAnotherPackageAllowsTheHook() {
        declareSourceHook("src/generated/java", "example.client")
        val out = rewrite("")
        assertTrue(out.contains("import net.minecraftforge.client.extensions.common.IClientItemExtensions;"))
        assertTrue(out.contains("getHumanoidArmorModel("))
    }

    @Test fun projectItemInMainKeepsTheOriginalRegistration() {
        declareItem("src/main/java")
        assertRetained("project declares net.minecraft.world.item.Item")
    }

    @Test fun projectItemInGeneratedSourcesKeepsTheOriginalRegistration() {
        declareItem("src/generated/java")
        assertRetained("project declares net.minecraft.world.item.Item")
    }

    @Test fun aDifferentPackageCanDeclareItem() {
        declareItem("src/generated/java", namespace = "example.support")
        assertTrue(rewrite("").contains("getHumanoidArmorModel("))
    }

    @Test fun anUnrelatedArmorItemDoesNotBlockAnItemHook() {
        declareItem("src/generated/java", name = "ArmorItem")
        assertTrue(rewrite("").contains("getHumanoidArmorModel("))
    }

    @Test fun aProjectArmorItemBlocksOnlyItsOwnHook() {
        declareItem("src/main/java", name = "ArmorItem")
        val file = writeHook("", "original")
        file.writeText(file.readText()
            .replace("import net.minecraft.world.item.Item;", "import net.minecraft.world.item.ArmorItem;")
            .replace("extends Item", "extends ArmorItem"))
        assertSkipped(file, "project declares net.minecraft.world.item.ArmorItem; armor import left unchanged")
    }

    @Test fun reachesTheItemThroughAnIntermediateSourceParent() {
        declareItem("src/generated/java")
        project.resolve("src/main/java/example").createDirectories().resolve("BaseHat.java").writeText(
            """
            package example;
            import net.minecraft.world.item.Item;
            public class BaseHat extends Item {
                public BaseHat(Properties options) { super(options); }
            }
            """.trimIndent(),
        )
        val file = writeHook("", "original")
        file.writeText(file.readText()
            .replace("import net.minecraft.world.item.Item;", "import example.BaseHat;")
            .replace("extends Item", "extends BaseHat"))
        assertSkipped(file, "project declares net.minecraft.world.item.Item; armor import left unchanged")
    }

    private fun declareItem(root: String, namespace: String = "net.minecraft.world.item", name: String = "Item") {
        val source = """
            package $namespace;
            public class $name {
                public static class Properties {}
                public $name(Properties options) {}
                public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.IItemRenderProperties> bind) {}
            }
        """.trimIndent()
        project.resolve(root).resolve(namespace.replace('.', '/')).createDirectories()
            .resolve("$name.java").writeText(source)
    }

    private fun declareSourceHook(root: String, namespace: String) {
        val source = """
            package $namespace;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ItemStack;

            public interface IItemRenderProperties {
                HumanoidModel<?> getArmorModel(LivingEntity user, ItemStack stack, EquipmentSlot slot, HumanoidModel<?> entry);
            }
        """.trimIndent()
        project.resolve(root).resolve(namespace.replace('.', '/')).createDirectories()
            .resolve("IItemRenderProperties.java").writeText(source)
    }

    private fun declareInterface(root: String, namespace: String) {
        project.resolve(root).resolve(namespace.replace('.', '/')).createDirectories()
            .resolve("IClientItemExtensions.java")
            .writeText("package $namespace; public interface IClientItemExtensions {}")
    }

    private fun assertTargetConflict(root: String) {
        val namespace = "net.minecraftforge.client.extensions.common"
        declareInterface(root, namespace)
        assertRetained("project declares $namespace.IClientItemExtensions")
    }

    private fun assertRetained(why: String) {
        assertSkipped(writeHook("", "(original = null)"), "$why; armor import left unchanged")
    }

    private fun assertSkipped(file: Path, reason: String) {
        val input = file.readText()
        val pass = ForgeArmorItemExtensions()
        val expected = listOf("${project.relativize(file)}: $reason")
        val analyze = pass.analyze(project)
        assertEquals(0, analyze.changeCount)
        assertEquals(expected, analyze.skipped)
        assertEquals(input, file.readText())
        val apply = pass.apply(project)
        assertEquals(0, apply.changeCount)
        assertEquals(expected, apply.skipped)
        assertEquals(input, file.readText())
    }

    private fun writeHook(member: String, expression: String): Path {
        val input = """
            import java.util.function.Consumer;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.client.IItemRenderProperties;
            
            public final class ArmorFallbackReassignment extends Item {
                $member
                public ArmorFallbackReassignment(Properties properties) { super(properties); }
            
                @Override
                public void initializeClient(Consumer<IItemRenderProperties> consumer) {
                    consumer.accept(new IItemRenderProperties() {
                        @Override
                        public HumanoidModel<?> getArmorModel(LivingEntity entity, ItemStack stack,
                                EquipmentSlot slot, HumanoidModel<?> original) {
                            return $expression;
                        }
                    });
                }
            }
        """.trimIndent()
        val file = project.resolve("src/main/java").createDirectories().resolve("ArmorFallbackReassignment.java")
        file.writeText(input)
        return file
    }

    private fun rewrite(member: String, expression: String = "(original = null)"): String {
        val file = writeHook(member, expression)
        val input = file.readText()
        val pass = ForgeArmorItemExtensions()
        val analyze = pass.analyze(project)
        assertEquals(1, analyze.changeCount)
        assertEquals(input, file.readText())
        val apply = pass.apply(project)
        assertEquals(1, apply.changeCount)
        assertTrue(apply.skipped.isEmpty())
        return file.readText()
    }
}
