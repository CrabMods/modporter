package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportResourceKeyTest {
    @TempDir lateinit var root: Path
    private val src get() = Files.createDirectories(root.resolve("src/main/java/example"))
    private val file get() = src.resolve("Names.java")
    private val base = """
        package example;
        import net.minecraft.core.Holder;
        import net.minecraft.resources.ResourceKey;
        import java.util.Optional;
        final class Names {
            // key.identifier() stays here
            String constant = "key.identifier()";
            String read(ResourceKey<String> key) {
                return key.identifier /* keep */ ().getPath();
            }
        }
    """.trimIndent()
    private val optional = base.replace("ResourceKey<String> key", "Optional<Holder<String>> data")
        .replace("key.identifier /* keep */ ().getPath()",
            "data.flatMap(Holder::unwrapKey).map(q -> q.identifier().getPath()).orElse(\"empty\")")
    private val loop = base.replace("ResourceKey<String> key", "Iterable<ResourceKey<String>> group")
        .replace("return key.identifier /* keep */ ().getPath();",
            "for (ResourceKey<String> next : group) { f(next.identifier()); } return \"\";")
        .replace("String constant", "void f(Object x) {} String constant")
    private val callback = """
        package example;
        import net.minecraft.data.recipes.RecipeOutput;
        import net.minecraft.resources.Identifier;
        class Names {
            static class Builder {
                void visit() {
                    RecipeOutput output = new RecipeOutput() {
                        @Override public void accept(net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> key,
                                net.minecraft.world.item.crafting.Recipe<?> value, net.minecraft.advancements.AdvancementHolder result) {
                            net.minecraft.resources.Identifier id = key.identifier();
                        }
                        @Override public void accept(net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> key,
                                net.minecraft.world.item.crafting.Recipe<?> value, net.minecraft.advancements.AdvancementHolder result,
                                net.neoforged.neoforge.common.conditions.ICondition... conditions) {
                            Identifier other = key.identifier();
                        }
                    };
                }
            }
        }
    """.trimIndent()
    private fun analyze(source: String) = Files.writeString(file, source).let { BackportIdentifierPass().analyze(root) }
    private fun check(input: String, expected: String) {
        val plan = analyze(input)
        assertEquals(emptyList(), plan.errors)
        assertEquals(input, Files.readString(file))
        assertEquals(NeoBackportResourceKey.SECTION, plan.notes.single().section)
        assertTrue("callback signatures" in plan.notes.single().text)
        assertEquals(Confidence.HIGH, plan.changes.single().confidence)
        assertEquals(expected, plan.changes.single().after)
        assertEquals(expected, BackportIdentifierPass().apply(root).changes.single().after)
        assertEquals(expected, Files.readString(file))
        assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
    }
    private fun unchanged(source: String) {
        val p = analyze(source)
        assertTrue(p.notes.none { it.section == NeoBackportResourceKey.SECTION }, source)
        p.changes.forEach { assertEquals(it.before.split(".identifier").size, it.after.split(".identifier").size, source) }
    }

    @Test fun receiverTokenOnlyWithCommentStringsTabsAndCRLF() {
        val original = base.replace("    ", "\t").replace("\n", "\r\n")
        check(original, original.replace("key.identifier /*", "key.location /*"))
    }
    @Test fun keyScopedToEnhancedFor() = check(loop, loop.replace("next.identifier()", "next.location()"))
    @Test fun optionalNativeUnwrapKeepsAbsenceAndEvaluationOrder() =
        check(optional, optional.replace("q.identifier()", "q.location()"))
    @Test fun qualifiedFormalDoesNotRewriteCallbackOrOtherIdentifierUses() = check(callback,
        callback.replace("Identifier", "ResourceLocation").replace("key.identifier()", "key.location()"))

    @Test fun rejectNonKeyScopedAndChangedReceiverShape() {
        listOf(
            base.replace("ResourceKey<String> key", "ResourceKey<String>... key"),
            base.replace("ResourceKey<String> key", "String key"),
            base.replace("ResourceKey<String> key", "ResourceKey key"),
            base.replace("ResourceKey<String> key", "ResourceKey<String>[] key"),
            base.replace("ResourceKey<String> key", "MyKey<String> key"),
            base.replace("key.identifier /*", "key.id().identifier /*"),
            base.replace("key.identifier /*", "key.<String>identifier /*"),
            base.replace("key.identifier /*", "this.key.identifier /*"),
            base.replace("key.identifier /*", "key::identifier /*"),
            base.replace("/* keep */ ()", "/* keep */ (true)"),
            base.replace("String read", "<ResourceKey> String read"),
            base.replace("class Names", "class Names extends Other"),
            base.replace("class Names", "class Names implements Other"),
            base.replace("return key", "class Local { String nested() { return key").replace("getPath();", "getPath(); }} return \"\";"),
            loop.replace("ResourceKey<String> next", "var next"),
            loop.replace("next : group", "next : next.identifier()").replace("f(next.identifier());", "f(next);"),
            loop.replace("f(next.identifier());", "f(next);").replace("return \"\";", "return next.identifier().getPath();")
        ).forEach(::unchanged)
    }
    @Test fun dontBindIterableEvaluationToTheLoopVariable() {
        val original = loop.replace("next : group", "next : next.identifier()")
            .replace("String constant", "Other next; String constant")
        check(original, original.replace("f(next.identifier())", "f(next.location())"))
    }
    @Test fun rejectWeakHolderInferenceAndUnownedLambdas() {
        listOf(
            optional.replace("Optional<Holder<String>>", "Optional<Other<String>>"),
            optional.replace("Optional<Holder<String>>", "Stream<Holder<String>>"),
            optional.replace("Optional<Holder<String>>", "Optional<Holder>"),
            optional.replace("Optional<Holder<String>>", "Optional<Holder<String>>[]"),
            optional.replace("Holder::unwrapKey", "Holder::value"),
            optional.replace("Holder::unwrapKey", "Other::unwrapKey"),
            optional.replace("Holder::unwrapKey", "p -> p.unwrapKey()"),
            optional.replace("q ->", "(MyKey q) ->"),
            optional.replace("data.flatMap", "ref(data).flatMap"),
            optional.replace(".map(q", ".filter(q"),
            optional.replace("data.flatMap", "data.map"),
            optional.replace("q.identifier()", "data.identifier()"),
            optional.replace("q.identifier()", "other(q).identifier()"),
            optional.replace("q.identifier()", "nested.map(y -> q.identifier())"),
            optional.replace("String read", "class Holder {} String read"),
            optional.replace("String read", "String Holder; String read")
        ).forEach(::unchanged)
    }
    @Test fun rejectDifferentImportsAndEscapedNames() {
        listOf(
            base.replace("net.minecraft.resources.ResourceKey", "example.ResourceKey"),
            base.replace("net.minecraft.resources.ResourceKey", "net.minecraft.resources.*"),
            base.replace("import java.util.Optional", "import static sample.Other.*"),
            optional.replace("java.util.Optional", "mine.Optional"),
            optional.replace("net.minecraft.core.Holder", "mine.Holder"),
            base.replace("class Names", "class Names<Optional>"),
            base.replace("class Names", "class Names<net>"),
            base.replace("key.identifier /*", "k\\u0065y.identifier /*")
        ).forEach(::unchanged)
    }
    @Test fun noProofInsideUnknownAnonymousDispatch() {
        listOf(callback.replace("new RecipeOutput()", "new Owner()"), callback.replace("void accept", "void visit"),
            callback.replace("net.minecraft.resources.ResourceKey", "ResourceKey"),
            callback.replace("class Names", "class Names extends Other")).forEach(::unchanged)
    }
    @Test fun noProjectPeerOrUntrackedLanguageCanSupplyANativeOwner() {
        val other = src.resolve("Shadow.java")
        Files.writeString(other, "package example; class ResourceKey<T> {}")
        unchanged(base)
        Files.writeString(other, "package net.minecraft.resources; class Fake {}")
        unchanged(base)
        Files.writeString(other, "package unrelated; class Another {}")
        Files.writeString(src.resolve("Hidden.kt"), "class Hidden")
        unchanged(base)
    }
    @Test fun preserveChainedRecipeAndOtherApiCallsInSameMethod() {
        val x = base.replace("return key.", "other.id().identifier(); return key.")
        check(x, x.replace("key.identifier /*", "key.location /*"))
    }
}
