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

    private val construct = "LootParams.Builder request = new LootParams.Builder(world)"
    private val origin = "withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos))"
    private val tool = "withParameter(LootContextParams.TOOL, ItemStack.EMPTY)"
    private val actor = "withOptionalParameter(LootContextParams.THIS_ENTITY, actor)"
    private val entity = "withOptionalParameter(LootContextParams.BLOCK_ENTITY, world.getBlockEntity(pos))"
    private val consume = "world.getBlockState(pos).getDrops(request)"
    private val creation = """
        package sample;
        $api
        import $loot.parameters.LootContextParams;
        import java.util.List;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.phys.Vec3;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.core.BlockPos;
        public final class Warehouse {
            public static List<ItemStack> collect(ServerLevel world, BlockPos pos, Entity actor) {
                $construct
                        .$origin.$tool
                        .$actor.$entity;
                List<ItemStack> result = $consume;
                return result;
            }
        }
    """.trimIndent()

    private fun local(source: String) =
        assertEquals(source.replace("LootParams", "LootContext"), planned(source, 3))

    @Test fun localConstructionDoesNotReorderTheFourRegistrations() {
        local(creation)
    }

    @Test fun bothOptionalsCanBeOmitted() {
        val minimal = creation.replace(".$actor.$entity", "")
        assertFalse("withOptionalParameter" in minimal)
        local(minimal)
    }

    @Test fun eitherOptionalCanBeOmitted() {
        local(creation.replace(".$actor", ""))
        local(creation.replace(".$entity", ""))
    }

    @Test fun directResultWithEarlierTypedReceiver() {
        val source = creation.replace(construct, "BlockState state = world.getBlockState(pos);\n        $construct")
            .replace("List<ItemStack> result = $consume;\n        return result;", "return state.getDrops(request);")
        assertTrue("return state.getDrops(request);" in source)
        local(source)
    }

    @Test fun directLocalDeclarationsAlsoProveTheWorldAndPosition() {
        local(creation.replace("ServerLevel world, BlockPos pos", "ServerLevel input, BlockPos position")
            .replace(construct, "ServerLevel world = input; BlockPos pos = position; $construct"))
    }

    @Test fun preserveEveryTokenGapInTheDeclarationAndConstructor() {
        local(creation.replace("LootParams.Builder", "LootParams /* owner */ . Builder")
            .replace(".with", ". /* setup */ with").replace("\n", "\r\n\t"))
    }

    @Test fun neverRewriteTheWordInsideAnArgumentComment() {
        val source = creation.replace("Builder(world)", "Builder(/* LootParams */ world)")
        assertEquals(source.replace("LootParams;", "LootContext;").replace("LootParams.Builder", "LootContext.Builder"),
            planned(source, 3))
    }

    @Test fun aNullArgumentCouldSelectEitherTargetConstructor() {
        holds(creation.replace("Builder(world)", "Builder(null)"))
    }

    @Test fun noConstructorInferenceFromTheInitializerOfVar() {
        holds(creation.replace("ServerLevel world,", "ServerLevel input,")
            .replace(construct, "var world = input; $construct"))
    }

    @Test fun noInferredOrEscapingBuilder() {
        holds(creation.replace("LootParams.Builder request", "var request"))
        holds(creation.replace("return result;", "Object leaked = request; return result;"))
    }

    @Test fun doNotSkipAnInterveningStatementToFindTheConsumer() {
        holds(creation.replace("List<ItemStack> result", "actor.toString(); List<ItemStack> result"))
    }

    @Test fun aSecondConsumerCanObserveBuilderMutation() {
        holds(creation.replace("return result;", "return $consume;"))
    }

    @Test fun neverLowerACapturedOrReferencedBuilder() {
        holds(creation.replace("return result;", "Runnable job = () -> request.getLevel(); return result;"))
        holds(creation.replace("return result;", "java.util.function.Supplier<?> view = request::getLevel(); return result;"))
    }

    @Test fun anAnonymousBuilderCanOverrideNativeMethods() {
        holds(creation.replace("Builder(world)", "Builder(world) {}"))
    }

    @Test fun resolveOnlyTypedStockBlockStateProducers() {
        holds(creation.replace("world.getBlockState(pos)", "actor"))
        holds(creation.replace("List<ItemStack> result", "var result"))
    }

    @Test fun requireTheSameLevelAndPositionForTheDirectStateChain() {
        holds(creation.replace("Entity actor)", "Entity actor, ServerLevel second)")
            .replace("world.getBlockState", "second.getBlockState"))
        holds(creation.replace("Entity actor)", "Entity actor, BlockPos next)")
            .replace("atCenterOf(pos)", "atCenterOf(next)"))
    }

    @Test fun anImportDoesNotProveAnAliasedOriginFactory() {
        holds(creation.replace(construct, "Object Vec3 = null; $construct"))
        holds(creation.replace("net.minecraft.world.phys.Vec3", "foreign.Vec3"))
    }

    @Test fun entityKeyAndNullableWriteAreNotInterchangeable() {
        holds(creation.replace(actor, actor.replace("withOptionalParameter", "withParameter")))
        holds(creation.replace("THIS_ENTITY", "KILLER_ENTITY"))
    }

    @Test fun noAdditionalBuilderStepsOrDuplicateKeys() {
        holds(creation.replace(".$tool", ".$tool.$tool"))
        holds(creation.replace(".$entity", ".$entity.withLuck(1.0F)"))
    }

    @Test fun neverResortTheStagesToRecognizeAChain() {
        holds(creation.replace(".$origin.$tool", ".$tool.$origin"))
        holds(creation.replace(".$actor.$entity", ".$entity.$actor"))
    }

    @Test fun explicitTypeArgumentsAndDifferentOriginsRemainUnproven() {
        holds(creation.replace(origin, origin.replace("atCenterOf", "atLowerCornerOf")))
        holds(creation.replace(tool, "<ItemStack>$tool"))
    }

    @Test fun refuseWhenTheTargetOwnerNameIsInScope() {
        holds(creation.replace(construct, "Object LootContext = null; $construct"))
    }

    @Test fun reserveEveryUseOfTheImportedBuilder() {
        holds(creation.replace("public static", "LootParams.Builder field; public static"))
    }

    @Test fun generatedStateSubclassCanChangeDispatch() {
        put("src/generated/java/peer/State.java", "package peer; class State extends net.minecraft.world.level.block.state.BlockState {}")
        holds(creation)
    }

    @Test fun sameNamedNativeLevelInADifferentSourceSet() {
        put("src/generated/java/other/Classes.java", "package net.minecraft.server.level; class ServerLevel {}")
        holds(creation)
    }

    @Test fun aMixinForTheReceiverIsNotASafeDefault() {
        put("src/main/java/sample/State.java",
            "package sample; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.level.block.state.BlockState.class) class State {}")
        holds(creation)
    }

    @Test fun anUnrelatedEntityMixinDoesNotChangeTheSelectedBuilderMember() {
        put("src/main/java/sample/Person.java",
            "package sample; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.Entity.class) class Person {}")
        local(creation)
    }

    @Test fun constructorAndDirectCallbackCanBeChangedTogether() {
        val first = put("src/main/java/sample/Warehouse.java", text)
        val second = put("src/main/java/sample/Dropper.java", creation.replace("Warehouse", "Dropper"))
        val preview = pass.analyze(root)
        assertTrue(preview.refusals.isEmpty())
        assertEquals(5, preview.changes.size)
        assertEquals(text, first.readText())
        assertEquals(preview, pass.apply(root))
        assertEquals(expected(text), first.readText())
        assertEquals(creation.replace("Warehouse", "Dropper").replace("LootParams", "LootContext"), second.readText())
    }

    private val actorRead = "Entity source = request.getOptionalParameter(LootContextParams.THIS_ENTITY);"
    private val entityImport = "import net.minecraft.world.entity.Entity;"
    private val stockImport = "import net.minecraft.world.level.block.EntityBlock;"
    private val horizontal = text.replace("BaseEntityBlock", "HorizontalDirectionalBlock")
        .replace(api, "$stockImport\n$entityImport\n$api")
        .replace(read, "$actorRead\n        if (source != null) return List.of();\n        $read")
    private val parent = "extends HorizontalDirectionalBlock"
    private val installed = horizontal.replace(parent, "$parent implements EntityBlock, example.trait.Nameplate")
    private val module = "src/main/java/example/trait/Nameplate.java"

    private fun contract(body: String, suffix: String = "") =
        "package example.trait; public interface Nameplate$suffix { $body }"

    @Test fun preserveBothOptionalLookupsAndNativeSuperOnDirectHorizontalBlock() {
        assertEquals(expected(horizontal), planned(horizontal, 2))
    }

    @Test fun actorReadHasItsOwnValueTypeOnLegacyHosts() {
        val code = text.replace(api, "$entityImport\n$api").replace(read, "$actorRead\n$read")
        assertEquals(expected(code), planned(code, 2))
    }

    @Test fun twoDistinctReadsOfTheActorStayDistinct() {
        val code = horizontal.replace(actorRead, actorRead + "\n" + actorRead.replace("source", "second"))
        assertEquals(expected(code), planned(code, 2))
    }

    @Test fun aDirectStockInterfaceDoesNotMaskTheBuilder() {
        val code = horizontal.replace(parent, "$parent implements EntityBlock")
        assertEquals(expected(code), planned(code, 2))
    }

    @Test fun unrelatedNestedRecordsInAProjectInterfaceDoNotRebindTheLegacyType() {
        val member = contract("record Location(int x, int z) {} Location origin(); static int size(){ return 1; }")
        val file = put(module, member)
        assertEquals(expected(installed), planned(installed, 2))
        assertEquals(member, file.readText())
    }

    @Test fun explicitInterfaceImportsUseTheSameClosedProjectWitness() {
        put(module, contract("int channel();"))
        val code = installed.replace("example.trait.Nameplate", "Nameplate")
            .replace(api, "import example.trait.Nameplate;\n$api")
        assertEquals(expected(code), planned(code, 2))
    }

    @Test fun preserveAnUnrelatedMemberEnumWithoutReformatting() {
        put(module, contract("int channel();"))
        val code = installed.replace("@Override public", "public enum Kind { FIRST, SECOND }\n    @Override public")
        assertEquals(expected(code), planned(code, 2))
    }

    @Test fun anInheritedNestedTypeBeatsTheNewImport() {
        put(module, contract("class LootContext { public static class Builder {} }"))
        holds(installed)
    }

    @Test fun anInterfaceCanReplaceTheOriginalQualifierToo() {
        put(module, contract("class LootParams { public static class Builder {} }"))
        holds(installed)
    }

    @Test fun inheritedKeyFieldsDoNotBecomeSdkReads() {
        put(module, contract("int LootContextParams = 2;"))
        holds(installed)
    }

    @Test fun inheritedRecordNamesCannotReplaceTheActor() {
        put(module, contract("record Entity(int value) {}"))
        holds(installed)
    }

    @Test fun unknownContractsAreNotInferredFromTheirPackage() {
        holds(installed)
    }

    @Test fun doNotAssumeTheMembersOfAnExtendedInterface() {
        put(module, contract("int channel();", " extends java.lang.Runnable"))
        holds(installed)
    }

    @Test fun projectDefaultOverloadIsNotAClosedCallbackFamily() {
        put(module, contract("default int getDrops(int level) { return level; }"))
        holds(installed)
    }

    @Test fun genericInterfaceInstantiationNeedsAnotherProof() {
        put(module, contract("T id();", "<T>"))
        holds(installed.replace("trait.Nameplate", "trait.Nameplate<Integer>"))
    }

    @Test fun testOnlyDeclarationsCannotProveAMainInterface() {
        put(module.replace("/main/", "/test/"), contract("int channel();"))
        holds(installed)
    }

    @Test fun duplicateInterfaceEvenWithAnotherFilenameIsNotUnique() {
        put(module, contract("int channel();"))
        put("src/generated/java/other/Hidden.java", contract("class LootContext {}"))
        holds(installed)
    }

    @Test fun aTypeCanShadowTheFirstSegmentOfAQualifiedInterface() {
        put(module, contract("int channel();"))
        put("src/main/java/sample/example.java", "package sample; class example {}")
        holds(installed)
    }

    @Test fun anInterfaceMixinCanChangeTheContract() {
        put(module, contract("int channel();"))
        put("src/test/java/other/Config.java", "package other; @Mixin(example.trait.Nameplate.class) class Config {}")
        holds(installed)
    }

    @Test fun aProjectHorizontalBlockWithTheNativePackageIsNotNative() {
        put("src/test/java/peer/Redirect.java", "package net.minecraft.world.level.block; class HorizontalDirectionalBlock {}")
        holds(horizontal)
    }

    @Test fun anEnumOfTheLegacyNameCannotBeIgnored() {
        holds(horizontal.replace("@Override public", "enum LootContext { OTHER } @Override public"))
    }

    @Test fun anEnumConstantWithItsOwnClassIsOutsideTheShell() {
        holds(horizontal.replace("@Override public", "enum Kind { OTHER { int code(){return 1;} } } @Override public"))
    }

    @Test fun doNotUseARequiredActorReadInPlaceOfTheNullableRead() {
        holds(horizontal.replace(actorRead, actorRead.replace("getOptionalParameter", "getParameter")))
    }

    @Test fun inferredActorTypesAreOutsideTheProof() {
        holds(horizontal.replace(actorRead, actorRead.replace("Entity source", "var source")))
    }

    @Test fun aProjectEntityIsNotTheNativeActor() {
        holds(horizontal.replace(entityImport, "import example.actor.Entity;"))
    }

    @Test fun doNotRouteOtherEntityKeysBySharedErasure() {
        holds(horizontal.replace("THIS_ENTITY", "KILLER_ENTITY"))
    }

    @Test fun explicitActorGetterTypeArgumentsNeedASeparateProof() {
        holds(horizontal.replace(actorRead, actorRead.replace("request.", "request.<Entity>")))
    }

    @Test fun aBuilderCannotBeSharedEvenAfterAProvenRead() {
        holds(horizontal.replace(actorRead, "$actorRead Object extra = request;"))
    }

    private val pathBase = "src/main/java/buildings/"
    private val lower = """
        package buildings;
        import net.minecraft.world.level.block.Block;
        public abstract class Frame extends Block {
            protected Frame(Properties data) { super(data); }
            protected abstract boolean isLight();
        }
    """.trimIndent()
    private val upper = """
        package buildings;
        public class Sill extends Frame {
            public Sill(Properties settings) { super(settings); }
            protected boolean isLight() { return false; }
        }
    """.trimIndent()
    private val builtinWater = "net.minecraft.world.level.block.SimpleWaterloggedBlock"
    private val projectImport = "import buildings.Sill;"
    private val bridge = text.replace("import net.minecraft.world.level.block.BaseEntityBlock;",
        "$projectImport\nimport $builtinWater;").replace(
        "extends BaseEntityBlock", "extends Sill implements SimpleWaterloggedBlock")
    private val oldOverload = """
        public java.util.List<net.minecraft.world.item.ItemStack> getDrops(
            net.minecraft.world.level.block.state.BlockState state, $loot.LootContext.Builder previous) {
            return java.util.List.of();
        }
    """.trimIndent()
    private fun bases(middle: String = upper, parentText: String = lower): List<Path> =
        listOf(put(pathBase + "Sill.java", middle), put(pathBase + "Frame.java", parentText))

    private fun inject(base: String, fragment: String) = base.dropLast(1) + "\n$fragment\n}"
    private fun inheritsTrap(fragment: String) {
        bases(inject(upper, fragment))
        holds(bridge)
    }

    @Test fun importAndPackageEdgesAreTracedToTheStockBlock() {
        val parents = bases()
        assertEquals(expected(bridge), planned(bridge, 2))
        assertEquals(listOf(upper, lower), parents.map { it.readText() })
    }

    @Test fun stockSupportForWaterDoesNotDependOnAProjectIntermediate() {
        val host = text.replace("BaseEntityBlock", "Block").replace(api, "$api\nimport $builtinWater;")
            .replace("extends Block", "extends Block implements SimpleWaterloggedBlock")
        assertEquals(expected(host), planned(host, 2))
    }

    @Test fun samePackageSuperclassResolutionStillNeedsItsOwnNamedDeclaration() {
        val host = bridge.replace(projectImport, "")
        put("src/main/java/sample/Sill.java", upper.replace("package buildings;", "package sample;"))
        put("src/main/java/sample/Frame.java", lower.replace("package buildings;", "package sample;"))
        assertEquals(expected(host), planned(host, 2))
    }

    @Test fun aPlainProjectSuperclassUsesTheSameProofAsAWaterloggedClass() {
        val host = bridge.replace(" implements SimpleWaterloggedBlock", "")
        bases()
        assertEquals(expected(host), planned(host, 2))
    }

    @Test fun aConstructorParameterNameDoesNotSupplyAnInheritedType() {
        bases(upper.replace("settings", "LootContext"))
        assertEquals(expected(bridge), planned(bridge, 2))
    }

    @Test fun targetOverloadWouldCaptureSuperAfterDescriptorMigration() {
        inheritsTrap(oldOverload)
    }

    @Test fun aGrandparentTargetOverloadCapturesTheSameSuperCall() {
        bases(parentText = inject(lower, oldOverload))
        holds(bridge)
    }

    @Test fun aDistinctOwnerOverloadRemainsOutsideTheDescriptorProof() {
        inheritsTrap("public int getDrops(int n) { return n; }")
    }

    @Test fun aUnicodeEscapedGetDropsInAParentIsNotIgnored() {
        inheritsTrap(oldOverload.replace("getDrops", "getDro\\u0070s"))
    }

    @Test fun parentMemberTypeWinsOverAnAddedImport() {
        inheritsTrap("public static class LootContext { public static class Builder {} }")
    }

    @Test fun anInheritedSourceMemberMayAlreadyHaveCapturedTheUse() {
        inheritsTrap("public interface LootParams { interface Builder {} }")
    }

    @Test fun keyOwnerIsNotAssumedDespiteAnInheritedValue() {
        inheritsTrap("protected Object LootContextParams;")
    }

    @Test fun aSelfEdgeCannotCertifyItsOwnBase() {
        bases(upper.replace("extends Frame", "extends Sill"))
        holds(bridge)
    }

    @Test fun aLongerCycleIsNotAnOwnershipProof() {
        bases(parentText = lower.replace("extends Block", "extends Sill"))
        holds(bridge)
    }

    @Test fun unresolvedMiddleLinkCannotBeFilledInByItsSpelling() {
        put(pathBase + "Sill.java", upper)
        holds(bridge)
    }

    @Test fun testTreesDoNotProveTheProductionSuperclassShape() {
        put("src/test/java/buildings/Sill.java", upper)
        put("src/test/java/buildings/Frame.java", lower)
        holds(bridge)
    }

    @Test fun aMatchingImportRequiresAnExactSourcePath() {
        put(pathBase + "alias/Sill.java", upper)
        put(pathBase + "Frame.java", lower)
        holds(bridge)
    }

    @Test fun conflictingClassDefinitionsAcrossPeersCannotBeCollapsed() {
        bases()
        put("src/test/java/buildings/Frame.java", lower)
        holds(bridge)
    }

    @Test fun anIntermediateClassWithAnotherInterfaceNeedsItsOwnProof() {
        bases(upper.replace("extends Frame", "extends Frame implements Runnable"))
        holds(bridge)
    }

    @Test fun genericAncestorsAreNotAssumedToKeepTheSlot() {
        bases(parentText = lower.replace("class Frame", "class Frame<X>"))
        holds(bridge)
    }

    @Test fun directImportCannotPointAtAnExternalBlock() {
        bases(parentText = lower.replace("net.minecraft.world.level.block.Block;", "other.Block;"))
        holds(bridge)
    }

    @Test fun onDemandImportsDoNotResolveIntermediateClasses() {
        bases()
        holds(bridge.replace(projectImport, "import buildings.*;"))
    }

    @Test fun anImplicitNativeImportIsNotACertificateForTheRoot() {
        bases(parentText = lower.replace(".Block;", ".*;"))
        holds(bridge)
    }

    @Test fun targetNameInAnUnrelatedImportCannotSupplyTheContract() {
        bases()
        holds(bridge.replace(builtinWater, "other.SimpleWaterloggedBlock"))
    }

    @Test fun aMixinOnTheAncestorCanChangeDispatchBeforeItsConsumer() {
        bases()
        put("src/main/java/other/Hook.java", "package other; @Mixin(buildings.Frame.class) class Hook {}")
        holds(bridge)
    }

    @Test fun waterInterfacesRequireTheirForgeExtensionOwner() {
        bases()
        put("src/main/java/other/Mask.java",
            "package net.minecraftforge.common.extensions; interface IForgeBucketPickup {}")
        holds(bridge)
    }

    @Test fun aWaterPickupMixinCanIntroduceANewInheritedType() {
        bases()
        put("src/main/java/other/Hook.java", "package other; @Mixin(BucketPickup.class) class Hook {}")
        holds(bridge)
    }

    @Test fun aProjectLiquidInterfaceIsNotAssumedToHaveStockMembers() {
        bases()
        put("src/test/java/other/Supply.java", "package net.minecraft.world.level.block; interface LiquidBlockContainer {}")
        holds(bridge)
    }

    @Test fun compositionDoesNotLicenseARequiredGetter() {
        bases()
        holds(bridge.replace("getOptionalParameter", "getParameter"))
    }

    @Test fun callerAndDescendantScansRemainInEffectForTransitiveOwners() {
        bases()
        put("src/main/java/sample/More.java", "package sample; abstract class More extends Warehouse {}")
        holds(bridge)
    }

    private val demand = """
        package sample;
        import java.util.List;
        import net.minecraft.world.item.*;
        import net.minecraft.world.level.block.*;
        import net.minecraft.world.level.block.state.*;
        import net.minecraft.world.level.block.entity.*;
        import net.minecraft.core.*;
        $api
        public final class Warehouse extends Block implements EntityBlock {
            public Warehouse(Properties p) { super(p); }
            public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return null; }
            @Override public List<ItemStack> getDrops($state, $param) {
                return List.of();
            }
        }
    """.trimIndent()

    private fun moreImports(extra: String) = demand.replace(api, extra + "\n" + api)
    private val extraDuty = demand.replace("implements EntityBlock", "implements EntityBlock, Duty")
    private val duty = "package sample; public interface Duty { int estimate(); }"

    @Test fun singleDirectStockStarBlock() {
        assertEquals(expected(demand), planned(demand, edits = 2))
    }

    @Test fun knownSdkStarsDoNotImportSubpackages() {
        val code = moreImports("import net.minecraft.world.*; import net.minecraft.world.level.*;")
        assertEquals(expected(code), planned(code, edits = 2))
    }

    @Test fun bothStateAndBlockCanRetainTheirDirectImports() {
        val code = moreImports("import net.minecraft.world.level.block.Block;")
            .replace("block.state.*;", "block.state.BlockState;")
        assertEquals(expected(code), planned(code, edits = 2))
    }

    @Test fun projectContractInSamePackageCanBeProvenIndependentlyOfStars() {
        put("src/main/java/sample/Duty.java", duty.replace("int estimate();", "default int estimate() { return 2; }"))
        assertEquals(expected(extraDuty), planned(extraDuty, edits = 2))
    }

    @Test fun stockStarWithQualifiedProjectContract() {
        put("src/main/java/parts/Duty.java", "package parts; public interface Duty {}")
        val code = extraDuty.replace(", Duty", ", parts.Duty")
        assertEquals(expected(code), planned(code, edits = 2))
    }

    @Test fun siblingStarRequiresACanonicalPublicDeclaration() {
        put("src/main/java/work/orders/Note.java", "package work.orders; public class Note {}")
        val code = moreImports("import work.orders.*;").replace("package sample;", "package work.sample;")
        val file = put("src/main/java/work/sample/Warehouse.java", code)
        val result = pass.analyze(root)
        assertEquals(2, result.changes.size, result.toString())
        assertTrue(result.refusals.isEmpty(), result.toString())
        assertEquals(code, file.readText())
        assertEquals(result, pass.apply(root))
        assertEquals(expected(code), file.readText())
    }

    @Test fun siblingNameInATestTreeIsNotAnImportWitness() {
        put("src/test/java/work/orders/Note.java", "package work.orders; public class Note {}")
        val code = moreImports("import work.orders.*;").replace("package sample;", "package work.sample;")
        val file = put("src/main/java/work/sample/Warehouse.java", code)
        val result = pass.analyze(root)
        assertTrue(result.changes.isEmpty(), result.toString())
        assertEquals(1, result.refusals.size, result.toString())
        assertEquals(result, pass.apply(root))
        assertEquals(code, file.readText())
    }

    @Test fun projectDeclarationCanSupersedeStockBlockOnDemand() {
        put("src/main/java/sample/Block.java", "package sample; class Block extends net.minecraft.world.level.block.Block {" +
            " Block(Properties p) { super(p); } }")
        holds(demand)
    }

    @Test fun markerNamedLikeEntityBlockIsNotAStockInterface() {
        put("src/main/java/sample/EntityBlock.java", "package sample; public interface EntityBlock {}")
        holds(demand)
    }

    @Test fun inheritedBuilderOwnerCapturesTheInsertedSignature() {
        put("src/main/java/sample/Duty.java", duty.replace("int estimate();", "class LootContext { public static class Builder {} }"))
        holds(extraDuty)
    }

    @Test fun inheritedListValueMaySelectADifferentEmptyFactory() {
        put("src/main/java/sample/Duty.java", duty.replace("int estimate();", "Object List = null;"))
        holds(extraDuty)
    }

    @Test fun inheritedItemStackNameCannotCaptureTheReturnArgument() {
        put("src/main/java/sample/Duty.java", duty.replace("int estimate();", "interface ItemStack {}"))
        holds(extraDuty)
    }

    @Test fun explicitProjectOwnerBeatsAnOnDemandImport() {
        holds(moreImports("import storage.Block;"))
    }

    @Test fun ownerOfTheImportCannotBeAnActualType() {
        put("src/main/java/net/minecraft/world/level/block.java",
            "package net.minecraft.world.level; public class block {}")
        holds(demand)
    }

    @Test fun importedSdkPackageMustNotBeAugmentedInAnotherSourceRoot() {
        put("src/test/java/stubs/View.java", "package net.minecraft.world.phys; class Block {}")
        holds(moreImports("import net.minecraft.world.phys.*;"))
    }

    @Test fun duplicateWildcardOwnersAreNotResolvedByImportOrder() {
        holds(moreImports("import net.minecraft.core.*;"))
    }

    @Test fun unknownDependencyStarRemainsOpen() {
        holds(moreImports("import extension.world.*;"))
    }

    @Test fun aFamiliarButUnauditedSdkPackageIsNotEnough() {
        holds(moreImports("import net.minecraft.world.inventory.*;"))
    }

    @Test fun aStaticStarCanIntroduceMembersAndTypes() {
        holds(moreImports("import static java.util.Map.*;"))
    }

    @Test fun javaUtilStarDoesNotSupplyTheRequiredDirectListOwner() {
        holds(demand.replace("java.util.List;", "java.util.*;"))
    }

    @Test fun missingStateStarDoesNotFallThroughToTheBlockPackage() {
        holds(demand.replace("import net.minecraft.world.level.block.state.*;", ""))
    }

    @Test fun targetImportNeedNotBeUnusedBeforeTheChange() {
        holds(moreImports(oldApi))
    }

    @Test fun markerMustResolveInTheProductionTree() {
        put("src/test/java/sample/Duty.java", duty)
        holds(extraDuty)
    }

    @Test fun commonNameOfProjectInterfaceCannotJustifyItsOwnParents() {
        put("src/main/java/sample/Duty.java", "package sample; public interface Duty extends Runnable {}")
        holds(extraDuty)
    }

    @Test fun markerMixinsAlsoGuardOnDemandOverrides() {
        put("src/main/java/sample/Duty.java", "package sample; public interface Duty {}")
        put("src/test/java/caller/View.java", "package caller; @Mixin(sample.Duty.class) class View {}")
        holds(extraDuty)
    }

    @Test fun noUnsealedDynamicSubclassClosureForTheStarCase() {
        holds(demand.replace("public final class", "public class"))
    }

    @Test fun doNotIncludeAdditionalCallbackEffectsInTheStarProof() {
        holds(demand.replace("return List.of();", "notify(); return List.of();"))
    }

    @Test fun aGenericEmptyFactoryNeedsADistinctProof() {
        holds(demand.replace("List.of()", "List.<ItemStack>of()"))
    }

    @Test fun aSingleElementIsNotAnEmptyFactory() {
        holds(demand.replace("List.of()", "List.of(new ItemStack(this))"))
    }

    @Test fun noStarRuleForAPassthroughOrAnAliasedParameter() {
        holds(demand.replace("return List.of();", "Object capture = request; return List.of();"))
    }

    @Test fun noStarRuleForADispatchToAnotherDeclaration() {
        holds(demand.replace("return List.of();", "return super.getDrops(state, request);"))
    }

    @Test fun fieldWithTheLegacyOwnerNameIsNotIgnored() {
        holds(demand.replace("public Warehouse(", "int LootContext; public Warehouse("))
    }

    private val globalOwner = "A project declaration or mixin can replace the block drop contract"
    private val unclosedCall = "A project caller or subtype can change block drop dispatch"
    private val badLink = "The drop callback needs a closed project superclass chain to a stock block"
    private val incomplete = "A complete Java witness is required for block drop callbacks"
    private val invocation = "class Relay { Object copy() { return origin.getDrops(left, right); } }"
    private val opaque = "@Mixin(targets = slot) class Redirect {}"
    private val replaced = "@Mixin(sample.Warehouse.class) class Redirect {}"

    private fun orderedFailure(reason: String, code: String = text) {
        val main = put("src/main/java/sample/Warehouse.java", code)
        val result = pass.analyze(root)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty() && result.skipped.isEmpty() &&
            result.fallbacks.isEmpty(), result.toString())
        assertEquals(reason, result.refusals.single().reason)
        assertEquals(main, result.refusals.single().file)
        assertEquals(code, main.readText())
        assertEquals(result, pass.apply(root))
        assertEquals(code, main.readText())
    }

    @Test fun firstCallerInFileOrderWinsOverLaterOpaqueMixin() {
        put("src/test/java/late/Redirect.java", opaque)
        put("src/test/java/early/Relay.java", invocation)
        orderedFailure(unclosedCall)
    }

    @Test fun firstMixinInFileOrderWinsOverLaterCaller() {
        put("src/test/java/late/Relay.java", invocation)
        put("src/test/java/early/Redirect.java", replaced)
        orderedFailure(globalOwner)
    }

    @Test fun mixinPriorityWithinOneFileDoesNotDependOnEncounterOrder() {
        put("src/generated/java/Relay.java", "$invocation $replaced")
        orderedFailure(globalOwner)
    }

    @Test fun anOpaqueMixinAfterAReferenceStillWinsInOneFile() {
        put("src/test/java/Relay.java", "class Relay { Object read = relay::getDrops; } $opaque")
        orderedFailure(globalOwner)
    }

    @Test fun anUnrelatedMixinDoesNotSuppressASubtypeFinding() {
        put("src/test/java/Relay.java", "@Mixin(Neighbor.class) class Relay extends Warehouse {}")
        orderedFailure(unclosedCall)
    }

    @Test fun aLateBrokenUnitOutranksAlreadyCollectedCalls() {
        put("src/main/java/other/Relay.java", invocation)
        put("src/test/java/z/Broken.java", "class Broken {")
        orderedFailure(incomplete)
    }

    @Test fun anExactDeclarationOwnerOutranksAnEarlierCaller() {
        put("src/main/java/other/Relay.java", invocation)
        put("src/test/java/z/Mask.java", "package net.minecraft.world.level.storage.loot; class LootContext {}")
        orderedFailure(globalOwner)
    }

    @Test fun noSuccessfulPlanMeansNoUnrelatedLinkageDiagnostic() {
        put("src/test/java/Relay.java", "$invocation $opaque")
        orderedFailure(badLink, bridge)
    }

    @Test fun laterDuplicateParentInvalidatesTheWholeChain() {
        bases()
        put("src/test/java/buildings/Frame.java", lower)
        orderedFailure(badLink, bridge)
    }

    @Test fun earlierPeerCannotBeReplacedByTheProductionParent() {
        put("src/generated/java/buildings/Frame.java", lower)
        bases()
        orderedFailure(badLink, bridge)
    }

    @Test fun samePackageFallbackCannotStandInForAnExplicitStockImport() {
        bases(parentText = lower.replace("import net.minecraft.world.level.block.Block;", ""))
        orderedFailure(badLink, bridge)
    }

    @Test fun anExplicitEdgeCanPointToALaterPackage() {
        put(pathBase + "Sill.java", upper.replace("package buildings;", "package buildings; import later.Frame;"))
        put("src/main/java/later/Frame.java", lower.replace("package buildings;", "package later;"))
        assertEquals(expected(bridge), planned(bridge, 2))
    }

    @Test fun laterPrefixDeclarationCannotBeOverlookedByAnEarlierEdge() {
        put(pathBase + "Sill.java", upper.replace("package buildings;", "package buildings; import other.base.Frame;"))
        put("src/main/java/other/base/Frame.java", lower.replace("package buildings;", "package other.base;"))
        put("src/test/java/z/base.java", "package other; class base {}")
        orderedFailure(badLink, bridge)
    }

    @Test fun aNestedClassTargetContributesEverySegmentToTheWitness() {
        put("src/test/java/Relay.java", "@Mixin(sample.Warehouse\$Nested.class) class Relay {}")
        orderedFailure(globalOwner)
    }

    @Test fun cleanCallersInManySourceUnitsRemainInert() {
        repeat(48) { n ->
            put("src/test/java/worker/Step$n.java", "package worker; class Step$n { Object item = holder.getDrops(arg); }")
        }
        assertEquals(expected(text), planned(text, 2))
    }
}
