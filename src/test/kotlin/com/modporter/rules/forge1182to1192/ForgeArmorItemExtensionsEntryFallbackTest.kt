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
        val file = writeHook("", "(original = null)")
        val input = file.readText()
        val pass = ForgeArmorItemExtensions()
        val expected = listOf("${project.relativize(file)}: $why; armor import left unchanged")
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
