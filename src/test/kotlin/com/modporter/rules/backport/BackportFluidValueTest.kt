package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportFluidValueTest {
    @TempDir lateinit var root: Path

    private val input = """
        package example;
        import net.minecraft.core.registries.BuiltInRegistries;
        import net.minecraft.resources.Identifier;
        import net.minecraft.tags.TagKey;
        import net.minecraft.world.level.material.Fluid;
        import java.util.function.Predicate;
        abstract class Reservoir implements Predicate<Fluid> {
            static Fluid read(String name) {
                String untouched = "BuiltInRegistries.FLUID.getValue(Identifier.parse(name))";
                return BuiltInRegistries.FLUID.getValue /*once*/ (Identifier.parse(name.trim()));
            }
            private static final class Barrel extends Reservoir {
                private final TagKey<Fluid> selector;
                private Barrel(TagKey<Fluid> selector) { this.selector = selector; }
                public boolean test(Fluid fluid) { return false; }
                void collect(java.util.Collection<Fluid> entries) {
                    BuiltInRegistries.FLUID.get(selector).ifPresent(bucket ->
                        bucket.forEach(entry -> entries.add(entry.value())));
                }
            }
        }
    """.trimIndent()
    private val src get() = Files.createDirectories(root.resolve("src/main/java/example"))
    private fun plan(source: String) = Files.writeString(src.resolve("Reservoir.java"), source).let {
        BackportIdentifierPass().analyze(root)
    }
    private fun noFluid(source: String) {
        val plan = plan(source)
        assertTrue(plan.notes.none { it.section == NeoBackportFluidValue.SECTION }, source)
        plan.changes.forEach { change ->
            listOf("FLUID.getTag(", "FLUID.get /*once*/", "FLUID.getValue /*once*/", "FLUID.get(").forEach { token ->
                assertEquals(change.before.split(token).size, change.after.split(token).size, source)
            }
        }
    }

    @Test fun onlyDefaultedParsedValueChangesAlongsideIdentifiers() {
        val original = input.replace("    ", "\t").replace("\n", "\r\n")
        val result = plan(original)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.skipped.isEmpty())
        assertEquals(original, Files.readString(src.resolve("Reservoir.java")))
        val change = result.changes.single()
        assertEquals(Confidence.HIGH, change.confidence)
        val independent = original.replace("resources.Identifier;", "resources.ResourceLocation;")
            .replace("getValue /*once*/ (Identifier.parse", "get /*once*/ (ResourceLocation.parse")
        assertEquals(independent, change.after)
        assertTrue("FLUID.get(selector)" in change.after)
        assertFalse("getTag" in change.after)
        assertEquals(NeoBackportFluidValue.SECTION, result.notes.single().section)
        assertTrue("bound native defaulted" in result.notes.single().text)
        assertEquals(change.after, BackportIdentifierPass().apply(root).changes.single().after)
        assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
    }

    @Test fun qualifiedOwnersAndExplicitReturnNeedNoClassNameConvention() {
        val source = """
            class Other {
                net.minecraft.world.level.material.Fluid parse(String name) {
                    return net.minecraft.core.registries.BuiltInRegistries.FLUID.getValue(net.minecraft.resources.Identifier.parse(name));
                }
                void read(net.minecraft.tags.TagKey<net.minecraft.world.level.material.Fluid> ref, java.util.List<Object> dest) {
                    net.minecraft.core.registries.BuiltInRegistries.FLUID.get(ref).ifPresent(s -> s.forEach(v -> dest.add(v.value())));
                }
            }
        """.trimIndent()
        val result = plan(source)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertEquals(source.replace("resources.Identifier", "resources.ResourceLocation")
            .replace("FLUID.getValue(", "FLUID.get("),
            result.changes.single().after)
    }

    @Test fun unrelatedNestedPredicateDoesNotDisplaceAnExplicitImport() {
        Files.writeString(src.resolve("Peer.java"), "package example; class Peer { record Predicate(int n) {} }")
        Files.writeString(src.resolve("Remote.java"), "package other; class Predicate {}")
        assertTrue(plan(input).changes.single().after.contains("FLUID.get /*once*/"))
        Files.writeString(src.resolve("Remote.java"), "package net.minecraft.extra; class Predicate {}")
        noFluid(input)
    }

    @Test fun noImplicitOwnerInference() {
        listOf(
            input.replace("import net.minecraft.core", "import other.core"),
            input.replace("import net.minecraft.core.registries.BuiltInRegistries;", "import net.minecraft.core.registries.*;"),
            input.replace("package example;", "package example; import static other.Foo.*;"),
            input.replace("package example;", "package net.minecraft.registries;"),
            input.replace("package example;", "package java.util.extras;"),
            input.replace("package example;", "package example; import foreign.net;"),
            input.replace("Predicate<Fluid>", "Predicate<Fluid>, Foreign"),
            input.replace("String name", "String name, Object BuiltInRegis\u200Btries"),
            input.replace("implements Predicate<Fluid>", "extends Foreign"),
            input.replace("java.util.function.Predicate", "other.Predicate"),
            input.replace("Reservoir implements", "Reservoir<BuiltInRegistries> implements"),
            input.replace("static Fluid read", "Object BuiltInRegistries; static Fluid read"),
            input.replace("String name", "String name, Object BuiltInRegistries"),
            input.replace("return BuiltInRegistries", "Object BuiltInRegistries = null; return BuiltInRegistries"),
            input.replace("return BuiltInRegistries", "if (name instanceof String BuiltInRegistries) return BuiltInRegistries")
        ).forEach(::noFluid)
        Files.writeString(src.resolve("Fluid.java"), "package example; class Fluid {}")
        noFluid(input)
    }

    @Test fun doesNotTouchTagQueriesWithOrWithoutIdentifierUse() {
        val text = """
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraft.tags.TagKey;
            class Alone {
                void read(TagKey<Fluid> ref, java.util.List<Fluid> out) {
                    BuiltInRegistries.FLUID.get(ref).ifPresent(s -> s.forEach(v -> out.add(v.value())));
                }
            }
        """.trimIndent()
        assertTrue(plan(text).changes.isEmpty())
        assertTrue(BackportIdentifierPass().apply(root).changes.isEmpty())
        assertEquals(text, Files.readString(src.resolve("Reservoir.java")))
        noFluid(text.replace("get(ref)", "getValue(ref)"))
    }

    @Test fun onlyParsedValuePathNotReferenceOrKey() {
        val source = input.substringBefore("private static") + "}"
        listOf(source.replace("resources.Identifier", "resources.Foreign"),
            source.replace("Identifier.parse(name.trim())", "other"),
            source.replace("Identifier.parse", "Identifier.tryParse"),
            source.replace("Identifier.parse(name.trim())", "Identifier.parse(a, b)"),
            source.replace("FLUID.getValue", "FLUID.get"),
            source.replace("FLUID.getValue", "WATER.getValue"),
            source.replace("FLUID.getValue", "FLUID.<String>getValue"),
            source.replace("Identifier.parse", "Identifier.<String>parse"),
            source.replace("FLUID.getValue", "FLUID.getOptional"),
            source.replace("world.level.material.Fluid", "world.level.material.Other"),
            source.replace("static Fluid read", "static <T extends Fluid> T read"),
            source.replace("BuiltInRegistries.FLUID", "local.FLUID"),
            source.replace("return BuiltInRegistries", "return (BuiltInRegistries)"),
            source.replace("java.util.function.Predicate", "other.Predicate"),
            source.replace("static Fluid read", "static Other read"),
            source.replace("return BuiltInRegistries", "return use(BuiltInRegistries").replace("name.trim()));", "name.trim())));"),
            source.replace("return BuiltInRegistries", "return () -> BuiltInRegistries"),
            source.replace("BuiltInRegistries.FLUID.getValue /*once*/ (Identifier.parse(name.trim()))", "BuiltInRegistries.FLUID::getValue")
        ).forEach(::noFluid)
    }

    @Test fun parsedFluidCanInitializeAnExplicitLocalButNotAFieldOrInnerScope() {
        val getter = "BuiltInRegistries.FLUID.getValue /*once*/ (Identifier.parse(name.trim()))"
        val source = input.substringBefore("private static") + "}"
        val one = source.replace("return $getter;", "Fluid value = $getter; return value;")
        val result = plan(one)
        assertTrue(result.errors.isEmpty())
        val change = result.changes.single()
        assertEquals(Confidence.HIGH, change.confidence)
        assertTrue("Fluid value = BuiltInRegistries.FLUID.get /*once*/ (ResourceLocation.parse" in change.after)
        noFluid(one.replace("Fluid value =", "var value ="))
        noFluid(one.replace("static Fluid read", "private static class Other { static Fluid read") + "}")
        noFluid(source.replace("return $getter;", "new Object() { Fluid read() { return $getter; } }; return null;"))
        noFluid(source.replace("return $getter;", "class Local { Fluid read() { return $getter; } } return null;"))
        noFluid(source.replace("return $getter;", "class Local extends Foreign { Fluid x = $getter; } return null;"))
        noFluid(source.replace("return $getter;", "class Local extends Foreign { { Fluid x = $getter; } } return null;"))
        noFluid(source.replace("return $getter;", "return null;").replace("static Fluid read", "static Fluid x = $getter; static Fluid read"))
    }
}
