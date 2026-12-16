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

class Forge1192DropParametersTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192DropParameters
    private val loot = "net.minecraft.world.level.storage.loot"
    private val api = "import $loot.LootParams;"
    private val oldApi = "import $loot.LootContext;"
    private val state = "BlockState state"
    private val param = "LootParams.Builder request"
    private val key = "LootContextParams.BLOCK_ENTITY"
    private val read = "BlockEntity value = request.getOptionalParameter($key);"
    private val tail = "return super.getDrops(state, request);"
    private val text = """
        package sample;
        import java.util.List;
        import net.minecraft.world.level.block.BaseEntityBlock;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
        $api
        public abstract class Warehouse extends BaseEntityBlock {
            protected Warehouse(Properties settings) { super(settings); }
            @Override public List<ItemStack> getDrops($state, $param) {
                $read
                if (value != null) return List.of(new ItemStack(this));
                $tail
            }
        }
    """.trimIndent()

    private fun expected(input: String) =
        input.replace(api, oldApi).replace(param, "LootContext.Builder request")

    private fun put(path: String, text: String): Path {
        val file = root.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
        return file
    }

    private fun planned(text: String, edits: Int = 0, holds: Int = 0): String {
        val file = put("src/main/java/sample/Warehouse.java", text)
        val report = pass.analyze(root)
        assertEquals(text, file.readText())
        assertTrue(report.errors.isEmpty() && report.skipped.isEmpty() && report.fallbacks.isEmpty(), report.toString())
        assertEquals(edits, report.changes.size, report.toString())
        assertEquals(holds, report.refusals.size, report.toString())
        assertEquals(report, pass.apply(root))
        val after = file.readText()
        if (edits == 0) assertEquals(text, after) else {
            assertFalse(after.contains("import $loot.LootParams;"))
            val again = pass.analyze(root)
            assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
        }
        return after
    }

    private fun holds(text: String) = planned(text, holds = 1)

    @Test fun optionalReadAndTailRemainVerbatim() {
        assertEquals(expected(text), planned(text, 2))
    }

    @Test fun directlyExtendingBlockUsesTheSameNativeSlot() {
        val source = text.replace("BaseEntityBlock", "Block")
        assertEquals(expected(source), planned(source, 2))
    }

    @Test fun anUnusedCallbackParameterStillNeedsTheLegacyDescriptor() {
        val source = text.substringBefore(read) + "return List.of();\n    }\n}"
        assertEquals(expected(source), planned(source, 2))
    }

    @Test fun multipleIndependentReadsKeepTheirEvaluationPositions() {
        val source = text.replace(read, read + "\n        " + read.replace("value", "again"))
        assertEquals(expected(source), planned(source, 2))
    }

    @Test fun preserveCommentedNamesAndWindowsNewlines() {
        val source = text.replace("public abstract", "/* LootParams.Builder Foo */ public abstract")
            .replace("\n", "\r\n").replace("    ", "\t")
        assertEquals(expected(source), planned(source, 2))
    }

    @Test fun overlayOnlyTheQualifierEvenAcrossATokenGap() {
        val source = text.replace(param, "LootParams /* reads */ .Builder request")
        assertEquals(expected(text).replace("LootContext.Builder", "LootContext /* reads */ .Builder"),
            planned(source, 2))
    }

    @Test fun parametersNeedNotUseSpecificSpellings() {
        val source = text.replace("request", "loot").replace("state,", "model,")
        assertEquals(expected(text).replace("request", "loot").replace("state,", "model,"), planned(source, 2))
    }

    @Test fun requiredKeyAbsenceChangesExceptionType() {
        holds(text.replace("getOptionalParameter", "getParameter"))
    }

    @Test fun noArbitraryAnotherKey() {
        holds(text.replace(key, "LootContextParams.THIS_ENTITY"))
    }

    @Test fun noInferredResultReceiver() {
        holds(text.replace("BlockEntity value", "var value"))
    }

    @Test fun noLocalBuilderAliases() {
        holds(text.replace(read, "var alias = request; $read"))
    }

    @Test fun noReassignment() {
        holds(text.replace(read, "request = null; $read"))
    }

    @Test fun noCaptureByARunnable() {
        holds(text.replace(read, "Runnable callback = () -> request.getLevel(); $read"))
    }

    @Test fun noTypeShapedMethodReference() {
        holds(text.replace(read, "java.util.function.Supplier<?> level = request::getLevel; $read"))
    }

    @Test fun noBuilderMutation() {
        holds(text.replace(read, "$read request.withParameter($key, value);"))
    }

    @Test fun dispatchIsNotReboundToThis() {
        holds(text.replace("super.getDrops", "this.getDrops"))
    }

    @Test fun cannotSubstituteANullParameter() {
        holds(text.replace(tail, "return super.getDrops(state, null);"))
    }

    @Test fun noReorderedOrRepeatedSuperCalls() {
        holds(text.replace(tail, "super.getDrops(state, request); $tail"))
    }

    @Test fun doNotRouteAnUnverifiedParent() {
        holds(text.replace("extends BaseEntityBlock", "extends Wrapper"))
    }

    @Test fun arbitraryInterfacesCanIntroduceAnotherDefaultMethod() {
        holds(text.replace("extends BaseEntityBlock", "extends BaseEntityBlock implements Extra"))
    }

    @Test fun overloadedMethodSetIsNotClosed() {
        holds(text.replace("@Override", "void getDrops(Object a, Object b) {} @Override"))
    }

    @Test fun callbackRequiresOverride() {
        holds(text.replace("@Override ", ""))
    }

    @Test fun projectOverrideAnnotationIsNotProof() {
        put("src/main/java/sample/Override.java", "package sample; @interface Override {}")
        holds(text)
    }

    @Test fun anotherUseInTheUnitPreventsPartialImportEdits() {
        holds(text.replace("@Override", "LootParams.Builder more; @Override"))
    }

    @Test fun aLegacyNameAlreadyInScopeCannotBeCaptured() {
        holds(text.replace(api, "$oldApi\n$api"))
    }

    @Test fun annotationNamesMatterAsWellAsSimpleTypes() {
        holds(text.replace("public abstract", "@LootContext public abstract"))
    }

    @Test fun projectNativeRedeclarationInAGeneratedSet() {
        put("src/generated/java/unrelated/Other.java", "package $loot; class LootContext {}")
        holds(text)
    }

    @Test fun peersCanIntroduceAClientOfTheOldSignature() {
        put("src/test/java/sample/Caller.java",
            "package sample; class Caller { Object read(Warehouse w) { return w.getDrops(null, null); } }")
        holds(text)
    }

    @Test fun explicitBuilderSubclassInAnotherSourceSet() {
        put("src/test/java/sample/Custom.java", "package sample; $api class Custom extends LootParams.Builder {}")
        holds(text)
    }

    @Test fun anonymousBuilderIsUnproved() {
        put("src/test/java/sample/Custom.java",
            "package sample; $api class Custom { Object field = new LootParams.Builder(null) {}; }")
        holds(text)
    }

    @Test fun customSubclassCanChangeTheOverloadSet() {
        put("src/main/java/sample/Custom.java", "package sample; abstract class Custom extends Warehouse {}")
        holds(text)
    }

    @Test fun anUnresolvedMixinTargetCannotBeCertified() {
        put("src/main/java/sample/Hook.java",
            "package sample; @org.spongepowered.asm.mixin.Mixin(targets = Some.TARGET) class Hook {}")
        holds(text)
    }

    @Test fun unrelatedDirectMixinIsNotABuilderOverride() {
        put("src/main/java/sample/Hook.java",
            "package sample; @org.spongepowered.asm.mixin.Mixin(Something.class) class Hook {}")
        planned(text, 2)
    }

    @Test fun noPartialRewriteWhenAPeerDoesNotParse() {
        put("src/generated/java/sample/Broken.java", "package sample; class Broken {")
        holds(text)
    }

    @Test fun visitorDoesNotAcceptStaticImports() {
        holds(text.replace(api, "$api\nimport static sample.Keys.KEY;"))
    }

    @Test fun aForeignKeyOwnerIsUnproved() {
        holds(text.replace("$loot.parameters.LootContextParams", "sample.Keys.LootContextParams"))
    }

    @Test fun aSameNamedProjectClassRemainsAProjectClass() {
        planned("package sample; class Warehouse { static class LootParams {} LootParams request; }")
    }

    @Test fun noEditsInsideCommentsOrStrings() {
        planned("package sample; /* $api */ class Warehouse { String field = \"LootParams.Builder\"; }")
    }

    @Test fun creatingALootBuilderNeedsItsOwnContract() {
        holds("package sample; $api class Warehouse { Object field = new LootParams.Builder(null); }")
    }

    @Test fun aRejectedSeparateFileKeepsItsOwnImportAndDiagnostic() {
        val source = "package sample; $api class Other { LootParams.Builder sample; }"
        val other = put("src/main/java/sample/Other.java", source)
        val file = put("src/main/java/sample/Warehouse.java", text)
        val preview = pass.analyze(root)
        assertEquals(text, file.readText())
        assertEquals(2, preview.changes.size)
        assertEquals(other, preview.refusals.single().file)
        assertEquals(preview, pass.apply(root))
        assertEquals(expected(text), file.readText())
        assertEquals(source, other.readText())
        assertTrue(pass.analyze(root).changes.isEmpty())
    }
}
