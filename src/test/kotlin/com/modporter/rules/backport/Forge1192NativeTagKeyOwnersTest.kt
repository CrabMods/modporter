package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192NativeTagKeyOwnersTest {
    @TempDir lateinit var project: Path

    private fun add(name: String, text: String) = project.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test fun mapsOnlyActualRegistryKeysAndReusesAnExistingRegistryImport() {
        val file = add("Tags", """
            package example;
            import net.minecraft.core.Registry;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.TagKey;
            class Tags {
                void f(ResourceLocation name) {
                    TagKey.create(Registries.FLUID, name);
                    TagKey.create(Registries.ENTITY_TYPE, name);
                }
            }
        """)
        val prior = file.readText()
        val dry = Forge1192RegistryOwners.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(prior, file.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(project))
        val actual = file.readText()
        assertContains(actual, "TagKey.create(Registry.FLUID_REGISTRY, name);")
        assertContains(actual, "TagKey.create(Registry.ENTITY_TYPE_REGISTRY, name);")
        assertEquals(1, actual.lines().count { it == "import net.minecraft.core.Registry;" })
        assertTrue("import net.minecraft.core.registries.Registries;" !in actual)
        assertTrue(Forge1192RegistryOwners.apply(project).changes.isEmpty())
    }

    @Test fun addsTheTargetImportAndDoesNotChangeTagArguments() {
        val file = add("WithoutRegistry", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class WithoutRegistry { void f() { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val prior = file.readText()
        val result = Forge1192RegistryOwners.apply(project)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertEquals(prior.replace("net.minecraft.core.registries.Registries","net.minecraft.core.Registry")
            .replace("Registries.FLUID","Registry.FLUID_REGISTRY"), file.readText())
    }

    @Test fun leavesForeignShadowMixedOrNewRegistryOwnersUnchanged() {
        val foreign = add("WrongOwner", """
            package example;
            import unrelated.Registries;
            import net.minecraft.tags.TagKey;
            class WrongOwner { void f() { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val wrongKeyContext = add("OtherMethod", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class OtherMethod { void f() { anything(Registries.FLUID, lookup()); } }
        """)
        val wrongNativeField = add("Creative", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Creative { void f() { TagKey.create(Registries.CREATIVE_MODE_TAB, lookup()); } }
        """)
        val shadowed = add("Shadow", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Shadow { void f(Other Registries) { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val mixed = add("Mixed", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Mixed { void f() {
                TagKey.create(Registries.FLUID, lookup());
                nativeKey(Registries.ENTITY_TYPE);
            } }
        """)
        val all = listOf(foreign, wrongKeyContext, wrongNativeField, shadowed, mixed)
        val before = all.map { it.readText() }
        val result = Forge1192RegistryOwners.apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, all.map { it.readText() })
    }

    private val sourceKeys = "net.minecraft.core.registries.Registries"
    private val target = "net.minecraft.core.Registry"
    private val keyRule = "forge1192-native-tag-key-owner"

    private fun content(slot: String): String {
        val element = if (slot == "BLOCK") "net.minecraft.world.level.block.Block" else "net.minecraft.world.item.Item"
        return """
            package example;
            import $sourceKeys;
            import net.minecraft.tags.TagKey;
            import net.minecraft.resources.ResourceLocation;
            import $element;
            final class Content {
                static TagKey<${element.substringAfterLast('.')}> key(ResourceLocation id) {
                    return TagKey.create(Registries.$slot, id);
                }
            }
        """.trimIndent()
    }

    private fun moved(before: String, after: String, count: Int = 1) {
        val file = add("Content", before)
        val plan = Forge1192RegistryOwners.analyze(project)
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty(), plan.toString())
        assertEquals(List(count) { keyRule }, plan.changes.map { it.ruleId })
        assertEquals(before, file.readText())
        assertEquals(plan, Forge1192RegistryOwners.apply(project))
        assertEquals(after, file.readText())
    }

    private fun preserved(before: String, refuse: Boolean) {
        val file = add("Content", before)
        val plan = Forge1192RegistryOwners.analyze(project)
        assertTrue(plan.errors.isEmpty() && plan.changes.isEmpty(), plan.toString())
        assertEquals(refuse, plan.refusals.isNotEmpty(), plan.toString())
        assertEquals(before, file.readText())
        assertEquals(plan, Forge1192RegistryOwners.apply(project))
        assertEquals(before, file.readText())
    }

    @Test fun blockAndItemTagsReadTheirExactNativeKeys() {
        for (name in listOf("BLOCK", "ITEM")) {
            val input = content(name)
            moved(input, input.replace(sourceKeys, target)
                .replace("Registries.$name", "Registry.${name}_REGISTRY"))
        }
    }

    @Test fun aQualifiedKeyDoesNotIntroduceANewSimpleName() {
        val input = content("ITEM").replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "$sourceKeys.ITEM")
        moved(input, input.replace("$sourceKeys.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun staticBlockTagsRetainTheSingleStaticOwner() {
        val input = content("BLOCK").replace("Registries.BLOCK", "BLOCK")
            .replace("import $sourceKeys;", "import static $sourceKeys.BLOCK;")
        moved(input, input.replace("$sourceKeys.BLOCK", "$target.BLOCK_REGISTRY")
            .replace("create(BLOCK,", "create(BLOCK_REGISTRY,"))
    }

    @Test fun aDualTagFilePreservesBothCallsAndTheirOrder() {
        val input = content("ITEM").replace("return TagKey.create",
            "TagKey.create(Registries.BLOCK, id); return TagKey.create")
        moved(input, input.replace(sourceKeys, target).replace("Registries.ITEM", "Registry.ITEM_REGISTRY")
            .replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY"), 2)
    }

    @Test fun aComputedLocationRemainsInTheSecondPositionExactlyOnce() {
        val input = content("BLOCK").replace("class Content {", "class Content { static int calls; " +
            "static ResourceLocation next(ResourceLocation id) { calls++; return id; }")
            .replace("BLOCK, id)", "BLOCK, next(id))")
        moved(input, input.replace(sourceKeys, target).replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY"))
    }

    @Test fun annotationOwnersRemainLexicallyIndependentOfAContentTag() {
        add("Registry", "package example; @interface Registry { @interface Kind {} }")
        val input = content("ITEM").replace("final class Content", "@Registry.Kind final class Content")
        moved(input, input.replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun mixedContentReadsNeverRewriteOnlyTheTag() {
        val input = content("ITEM").replace("class Content {", "class Content { static Object keep = Registries.ITEM;")
        preserved(input, true)
        preserved(input.replace("keep = Registries.ITEM;", "keep = Registries.BLOCK;"), true)
    }

    @Test fun wildcardAndCommentedContentOwnersAreNotRetargeted() {
        preserved(content("BLOCK").replace(sourceKeys, "net.minecraft.core.registries.*"), true)
        preserved(content("BLOCK").replace("Registries.BLOCK", "Registries./* keep */BLOCK"), true)
        preserved(content("ITEM").replace("import $sourceKeys;", "import static $sourceKeys.*;")
            .replace("Registries.ITEM", "ITEM"), true)
    }

    @Test fun identicallyNamedProjectMembersDoNotProveAnSdkTag() {
        preserved(content("BLOCK").replace(sourceKeys, "example.local.Registries"), false)
        preserved(content("ITEM").replace("net.minecraft.tags.TagKey", "example.local.TagKey"), false)
    }

    @Test fun aDifferentRegistryConsumerNeverEnlistsTheNewContentKey() {
        val raw = content("BLOCK").replace("TagKey<Block>", "Object")
            .replace("TagKey.create(Registries.BLOCK, id)", "Registries.BLOCK")
        preserved(raw, false)
        preserved(raw.replace("import $sourceKeys;", "import static $sourceKeys.BLOCK;")
            .replace("return Registries.BLOCK;", "return BLOCK;"), false)
        preserved(raw.replace("Registries.BLOCK", "$sourceKeys.BLOCK"), false)
    }

    @Test fun preserveAnExistingNativeImportWithoutDuplicatingIt() {
        val input = content("ITEM").replace("import $sourceKeys;", "import $sourceKeys;\nimport $target;")
        moved(input, input.replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "Registry.ITEM_REGISTRY"))
    }

    @Test fun anUnresolvedRootOrAnInheritedNameDoesNotLicenseAContentTag() {
        val annotated = content("ITEM").replace("final class Content", "@Registry.Kind final class Content")
        preserved(annotated.replace("ResourceLocation id)", "ResourceLocation id, String net)"), true)
        preserved(content("BLOCK").replace("class Content {", "class Content extends Base {"), true)
    }

    @Test fun aStaticTagKeyCannotBindAnExistingValueInTheDestinationScope() {
        val input = content("ITEM").replace("TagKey.create(Registries.ITEM,", "TagKey.create(ITEM,")
            .replace("import $sourceKeys;", "import static $sourceKeys.ITEM;")
            .replace("ResourceLocation id)", "ResourceLocation id, Object ITEM_REGISTRY)")
        assertContains(input, "import static $sourceKeys.ITEM;")
        assertContains(input, "return TagKey.create(ITEM, id);")
        preserved(input, true)

        val distinct = input.replace("Object ITEM_REGISTRY)", "Object customKey)")
        moved(distinct, distinct.replace("$sourceKeys.ITEM", "$target.ITEM_REGISTRY")
            .replace("create(ITEM,", "create(ITEM_REGISTRY,"))
    }

    @Test fun exactProjectSourceOwnerInvalidatesTheStockTagPlan() {
        val names = project.resolve("src/main/java/net/minecraft/core/registries/Registries.java")
        names.parent.createDirectories()
        names.writeText("""
            package net.minecraft.core.registries;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.block.Block;
            public class Registries { public static ResourceKey<Registry<Block>> BLOCK; }
        """.trimIndent())
        preserved(content("BLOCK"), true)
    }

    private fun staticKeyAndMethod(slot: String): String {
        val method = "${slot}_REGISTRY"
        return content(slot)
            .replace("TagKey.create(Registries.$slot, id)", "TagKey.create($slot, $method(id))")
            .replace("import $sourceKeys;", "import static $sourceKeys.$slot;")
            .replace("class Content {", "class Content { static int reads; " +
                "static ResourceLocation $method(ResourceLocation key) { reads++; return key; }")
    }

    @Test fun methodNamesDoNotCompeteWithAStaticallyImportedTagKey() {
        for (slot in listOf("ITEM", "BLOCK")) {
            val input = staticKeyAndMethod(slot)
            assertContains(input, "TagKey.create($slot, ${slot}_REGISTRY(id))")
            moved(input, input.replace("$sourceKeys.$slot", "$target.${slot}_REGISTRY")
                .replace("create($slot,", "create(${slot}_REGISTRY,"))
        }
    }

    @Test fun aMethodDoesNotExcuseAValueOfTheSameName() {
        val input = staticKeyAndMethod("BLOCK")
        preserved(input.replace("static int reads;", "static int reads; static int BLOCK_REGISTRY;"), true)
        preserved(input.replace("return TagKey.create", "Object BLOCK_REGISTRY = id; return TagKey.create"), true)
        preserved(input.replace("ResourceLocation id)", "ResourceLocation id, Object BLOCK_REGISTRY)"), true)
    }

    private val factory = "net.minecraft.tags.TagKey"

    private fun qualifiedContent(slot: String): String = content(slot)
        .replace("import $factory;\n", "")
        .replace("TagKey<", "$factory<")
        .replace("TagKey.create(", "$factory.create(")

    @Test fun aQualifiedFactoryDoesNotNeedOrIntroduceATagImport() {
        for (slot in listOf("BLOCK", "ITEM")) {
            val input = qualifiedContent(slot)
            assertContains(input, "$factory.create(Registries.$slot, id)")
            moved(input, input.replace(sourceKeys, target)
                .replace("Registries.$slot", "Registry.${slot}_REGISTRY"))
        }
    }

    @Test fun bothQualifiedOwnersPreserveTheAddressExpressionExactlyOnce() {
        val input = qualifiedContent("ITEM").replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM, id", "$sourceKeys.ITEM, next(id)")
            .replace("class Content {", "class Content { static int reads; " +
                "static ResourceLocation next(ResourceLocation id) { reads++; return id; }")
        assertContains(input, "$factory.create($sourceKeys.ITEM, next(id))")
        moved(input, input.replace("$sourceKeys.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun aQualifiedFactoryAlsoAcceptsASingleStaticKey() {
        val input = qualifiedContent("BLOCK").replace("Registries.BLOCK", "BLOCK")
            .replace("import $sourceKeys;", "import static $sourceKeys.BLOCK;")
        moved(input, input.replace("$sourceKeys.BLOCK", "$target.BLOCK_REGISTRY")
            .replace("create(BLOCK,", "create(BLOCK_REGISTRY,"))
        preserved(input.replace("ResourceLocation id)", "ResourceLocation id, Object net)"), true)
        preserved(input.replace("package example;", "package example; import project.net;"), true)
    }

    @Test fun shortAndLongFactoriesAreProvenPerAccess() {
        val input = content("BLOCK").replace("return TagKey.create",
            "$factory.create(Registries.ITEM, id); return TagKey.create")
        moved(input, input.replace(sourceKeys, target).replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY")
            .replace("Registries.ITEM", "Registry.ITEM_REGISTRY"), 2)
        preserved(input.replace("import $factory;\n", "").replace("TagKey<Block>", "$factory<Block>"), true)
    }

    @Test fun aQualifiedFactoryKeepsItsWhitespaceAndCommentsOutsideTheKey() {
        val input = qualifiedContent("BLOCK").replace("return $factory.create",
            "return net . minecraft . tags . TagKey /* factory */ . create")
        assertContains(input, "/* factory */")
        moved(input, input.replace(sourceKeys, target).replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY"))
    }

    @Test fun anAnnotationStillPreventsAnImportedRegistryFromCapturingItsName() {
        add("Registry", "package example; @interface Registry { @interface Kind {} }")
        val input = qualifiedContent("ITEM").replace("final class Content", "@Registry.Kind final class Content")
        moved(input, input.replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun aPackageLookingValueChainIsNotAnSdkFactory() {
        val input = qualifiedContent("ITEM")
        preserved(input.replace("ResourceLocation id)", "ResourceLocation id, Branch net)"), true)
        preserved(input.replace("return $factory", "Branch net = branch(); return $factory"), true)
        preserved(input.replace("class Content {", "class Content { static Branch net;"), true)
        preserved(input.replace("class Content {", "class Content extends Base {"), true)
    }

    @Test fun qualifiedFactoriesRequireClosedRootImportsAndAClosedKey() {
        val input = qualifiedContent("BLOCK")
        preserved(input.replace("package example;", "package example; import project.net;"), true)
        preserved(input.replace("package example;", "package example; import static project.Values.net;"), true)
        preserved(input.replace("package example;", "package example; import project.*;"), true)
        preserved(input.replace("import $sourceKeys;", "import net.minecraft.core.registries.*;"), true)
        preserved(input.replace("Registries.BLOCK", "Registries./* key */BLOCK"), true)
        preserved(input.replace("TagKey.create(", "TagKey.<Block>create("), true)
    }

    @Test fun aProjectRootInAnotherSourceFileBlocksTheQualifiedPlan() {
        add("Other", "package example; class net { static Object minecraft; }")
        preserved(qualifiedContent("ITEM"), true)
    }

    @Test fun aProjectFactoryAtTheExactSdkPathBlocksTheQualifiedPlan() {
        val names = project.resolve("src/main/java/net/minecraft/tags/TagKey.java")
        names.parent.createDirectories()
        names.writeText("package net.minecraft.tags; public class TagKey<T> {}")
        preserved(qualifiedContent("BLOCK"), true)
    }

    @Test fun anUnrelatedRegistryWithAQualifiedFactoryIsNotReclassified() {
        val input = qualifiedContent("ITEM").replace("import $sourceKeys;", "import project.registries.Registries;")
        preserved(input, false)
        preserved(input.replace("ResourceLocation id)", "ResourceLocation id, Branch net)"), false)
    }

    @Test fun aQualifiedTagDoesNotAdmitAnotherUseOrAnUnrelatedLookup() {
        val input = qualifiedContent("BLOCK")
        preserved(input.replace("return $factory", "use(Registries.ITEM); return $factory"), true)
        preserved(input.replace("return $factory", "use(Registries.BLOCK); return $factory"), true)
        preserved(input.replace("$factory.create", "Tags.create"), false)
        preserved(input.replace("$factory.create", "provider.lookup"), false)
    }

    private fun imported(slot: String): String = content(slot)
        .replace("import $factory;", "import static $factory.create;\nimport $factory;")
        .replace("return TagKey.create(", "return create(")

    private fun importedTarget(text: String): String = text.replace(sourceKeys, target)
        .replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY")
        .replace("Registries.ITEM", "Registry.ITEM_REGISTRY")

    @Test fun aSingleImportedFactoryAcceptsBothNativeContentKeys() {
        for (slot in listOf("BLOCK", "ITEM")) {
            val input = imported(slot)
            assertContains(input, "import static $factory.create;")
            assertContains(input, "return create(Registries.$slot, id);")
            moved(input, importedTarget(input))
        }
    }

    @Test fun aStaticFactoryDoesNotRequireAShortTypeBinding() {
        val input = imported("ITEM").replace("import $factory;\n", "")
            .replace("TagKey<Item>", "$factory<Item>")
            .replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "$sourceKeys.ITEM")
        moved(input, input.replace("$sourceKeys.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun singlyImportedKeyAndFactoryHaveDistinctProvenOwners() {
        val input = imported("BLOCK").replace("Registries.BLOCK", "BLOCK")
            .replace("import $sourceKeys;", "import static $sourceKeys.BLOCK;")
        assertContains(input, "return create(BLOCK, id);")
        moved(input, input.replace("$sourceKeys.BLOCK", "$target.BLOCK_REGISTRY")
            .replace("create(BLOCK,", "create(BLOCK_REGISTRY,"))
        preserved(input.replace("static $factory.create;", "static $factory.*;"), true)
        preserved(input.replace("ResourceLocation id)", "ResourceLocation id, Object BLOCK_REGISTRY)"), true)
        preserved(input.replace("class Content {", "class Content extends Base {"), true)
    }

    @Test fun anImportedAndAScopedCallCanShareOnePlan() {
        val input = imported("ITEM").replace("return create(", "TagKey.create(Registries.BLOCK, id); return create(")
        moved(input, importedTarget(input), 2)
        preserved(input.replace("class Content {", "class Content { static TagKey<Item> create(Object a, Object b) { return null; }"), true)
    }

    @Test fun anImportedFactoryPreservesAddressEffectsAndMethodSpelling() {
        val input = imported("BLOCK").replace("class Content {", "class Content { static int reads; " +
            "static ResourceLocation next(ResourceLocation id) { reads++; return id; }")
            .replace("BLOCK, id)", "BLOCK, next(id))")
        assertContains(input, "return create(Registries.BLOCK, next(id));")
        moved(input, importedTarget(input))
    }

    @Test fun theMethodNamespaceIsIndependentOfAValueNamedCreate() {
        val input = imported("ITEM").replace("ResourceLocation id)", "ResourceLocation create)")
            .replace("ITEM, id)", "ITEM, create)")
        assertContains(input, "return create(Registries.ITEM, create);")
        moved(input, importedTarget(input))
    }

    @Test fun aDeclaredMethodTakesPriorityOverTheImportedFactory() {
        val method = "static int reads; static TagKey<Item> create(Object value, ResourceLocation id) " +
            "{ reads++; return null; }"
        val input = imported("ITEM").replace("class Content {", "class Content { $method")
        preserved(input, true)
        preserved(input.replace("Registries.ITEM", "ITEM")
            .replace("import $sourceKeys;", "import static $sourceKeys.ITEM;"), true)
        preserved(imported("ITEM").replace("final class Content {", "class Outer { $method static class Content {") + "\n}", true)
        val sibling = imported("ITEM") + "\nclass Sibling { $method }"
        moved(sibling, importedTarget(sibling))
    }

    @Test fun anOpenMethodHierarchyIsNotProofOfAnImportedCall() {
        val input = imported("BLOCK")
        preserved(input.replace("class Content {", "class Content extends Parent {"), true)
        preserved(input.replace("class Content {", "class Content implements Custom {"), true)
        preserved(input.replace("final class Content", "@Mixin final class Content"), true)
    }

    @Test fun unprovedStaticOverloadsAndWildcardsAreNotSelected() {
        val input = imported("ITEM")
        preserved(input.replace("static $factory.create;", "static $factory.*;"), true)
        preserved(input.replace("package example;", "package example; import static other.Helpers.create;"), true)
        preserved(input.replace("package example;", "package example; import static other.Helpers.*;"), true)
        preserved(input.replace("static $factory.create;", "static other.Helpers.create;"), false)
    }

    @Test fun anImportedCreationDoesNotCoverAMixedReadOrAnotherRegistry() {
        val input = imported("BLOCK")
        preserved(input.replace("return create(", "use(Registries.BLOCK); return create("), true)
        preserved(input.replace("return create(", "use(Registries.ITEM); return create("), true)
        preserved(input.replace("import $sourceKeys;", "import project.registries.Registries;"), false)
        preserved(input.replace("create(Registries.", "provider.create(Registries."), false)
    }

    @Test fun aSpareStaticFactoryImportStillBlocksAnUnrelatedScopedPlan() {
        val input = imported("BLOCK").replace("return create(", "return TagKey.create(")
        preserved(input, true)
    }

    @Test fun anImportedFactoryRetainsTheAnnotationOwner() {
        add("Registry", "package example; @interface Registry { @interface Kind {} }")
        val input = imported("ITEM").replace("final class Content", "@Registry.Kind final class Content")
        moved(input, input.replace("import $sourceKeys;\n", "")
            .replace("Registries.ITEM", "$target.ITEM_REGISTRY"))
    }

    @Test fun aProjectReplacingTheNativeFactoryInvalidatesAStaticBinding() {
        val names = project.resolve("src/main/java/net/minecraft/tags/TagKey.java")
        names.parent.createDirectories()
        names.writeText("package net.minecraft.tags; public class TagKey<T> {}")
        preserved(imported("BLOCK"), true)
    }
}
