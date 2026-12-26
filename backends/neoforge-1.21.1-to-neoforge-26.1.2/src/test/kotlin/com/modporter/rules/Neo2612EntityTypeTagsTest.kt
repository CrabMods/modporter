// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityTypeTags
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612EntityTypeTagsTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.modporter.generated.example.v2612.entitytypes"

    private fun put(root: Path, path: String, text: String): Path = root.resolve(path).also {
        it.parent.createDirectories(); it.writeText(text.trimIndent())
    }

    private fun api(target: Boolean): Map<String, String> = mapOf(
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public final class TagKey<T> {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/core/Holder.java" to """
            package net.minecraft.core;
            public interface Holder<T> {
                final class Reference<T> implements Holder<T> {
                    public final java.util.Set<net.minecraft.tags.TagKey<T>> tags = new java.util.HashSet<>();
                    public boolean is(net.minecraft.tags.TagKey<T> tag) { return tags.contains(tag); }
                }
            }
        """,
        "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; public interface HolderSet<T> { boolean contains(Holder<T> holder); }",
        "net/minecraft/world/entity/EntityType.java" to """
            package net.minecraft.world.entity;
            import net.minecraft.core.*;
            import net.minecraft.tags.TagKey;
            public class EntityType<T> ${if (target) "implements $pkg.LegacyEntityTypeTagAccess" else ""} {
                private final Holder.Reference<EntityType<?>> builtInRegistryHolder;
                public Holder.Reference<EntityType<?>> decoy = new Holder.Reference<>();
                public int getterReads;
                public EntityType(Holder.Reference<EntityType<?>> holder) { builtInRegistryHolder = holder; }
                public Holder.Reference<EntityType<?>> builtInRegistryHolder() { getterReads++; return decoy; }
                ${if (target) "public Holder.Reference<EntityType<?>> modporter${'$'}example${'$'}entityTypeTagHolder() { return builtInRegistryHolder; }" else ""}
                ${if (!target) "public boolean is(TagKey<EntityType<?>> tag) { return this.builtInRegistryHolder.is(tag); }" else ""}
                ${if (!target) "public boolean is(HolderSet<EntityType<?>> set) { return set.contains(this.builtInRegistryHolder); }" else ""}
                public static EntityType<?> unknown() { return new EntityType<Object>(new Holder.Reference<>()) {}; }
            }
        """
    ).mapValues { it.value.trimIndent() }

    private val source = """
        package probe;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.core.Holder;
        import net.minecraft.core.HolderSet;
        import net.minecraft.tags.TagKey;
        public final class Driver {
            static final Holder.Reference<EntityType<?>> HOLDER = new Holder.Reference<>();
            static final TagKey<EntityType<?>> TAG = new TagKey<>();
            static final EntityType<?> TYPE = new EntityType<Object>(HOLDER);
            static final HolderSet<EntityType<?>> SET = holder -> holder == HOLDER;
            static String trace = "";
            static EntityType<?> receiver() { trace += "R"; return TYPE; }
            static EntityType<?> nil() { trace += "N"; return null; }
            static TagKey<EntityType<?>> argument() { trace += "A"; return TAG; }
            static final class Foreign { boolean is(TagKey<EntityType<?>> tag) { return false; } }
            public static String run() {
                HOLDER.tags.add(TAG); trace = "";
                // Keep the live native holder, not the public getter's decoy.
                boolean before = receiver().is(argument());
                String order = trace;
                HOLDER.tags.clear();
                boolean after = TYPE.is(TAG);
                boolean set = TYPE.is(SET);
                trace = "";
                try { nil().is(argument()); } catch (NullPointerException expected) {}
                return before + ":" + after + ":" + set + ":" + TYPE.getterReads + ":" + order + ":" + trace + ":" + new Foreign().is(TAG);
            }
        }
    """.trimIndent()

    private data class Fixture(val root: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver)

    private fun fixture(name: String, code: String = source, extra: Map<String, String> = emptyMap()): Fixture {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val sdk = root.resolve("sdk")
        api(false).forEach { (path, text) -> put(sdk, path, text) }
        val files = mapOf("probe/Driver.java" to code) + extra
        files.forEach { (path, text) -> put(root.resolve("src/main/java"), path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sdk, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = files.values.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        return Fixture(root, units, solver)
    }

    @Test fun `native tag and set calls preserve bound nodes live tags private holder identity and print`() {
        val fixture = fixture("native")
        val unit = fixture.units.single()
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "is" && !it.scope.orElseThrow().toString().startsWith("new Foreign") }
        val receivers = IdentityHashMap<MethodCallExpr, com.github.javaparser.ast.expr.Expression>()
        val arguments = IdentityHashMap<MethodCallExpr, com.github.javaparser.ast.expr.Expression>()
        calls.forEach { receivers[it] = it.scope.orElseThrow(); arguments[it] = it.arguments.single() }
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityTypeTags(fixture.root, fixture.units, fixture.solver, mixins)
        assertEquals(4, rule.plan(unit).size)
        rule.plan(unit).forEach { it() }
        calls.forEach { call ->
            assertEquals("$pkg.LegacyEntityTypeTags", call.scope.orElseThrow().toString())
            assertSame(receivers[call], call.getArgument(0)); assertSame(arguments[call], call.getArgument(1))
        }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val printed = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), parser).first
        Neo2612PrintedSource.verify(unit, printed, parser)
        assertContains(printed, "// Keep the live native holder")
        assertContains(printed, "new Foreign().is(TAG)")
        val generated = rule.generated().mapKeys { fixture.root.resolve("src/main/java").relativize(it.key).toString().replace('\\', '/') }
        assertTrue(generated.values.all { it.startsWith("// SPDX-License-Identifier: Apache-2.0") })
        val old = execute("old", api(false) + ("probe/Driver.java" to source))
        val target = execute("target", api(true) + generated + ("probe/Driver.java" to printed))
        assertEquals(old, target)
        assertEquals("true:false:true:0:RA:NA:false", target)
        val accessor = mixins.registered(fixture.root).single()
        assertEquals("c7c91de97d8f40e5a1056facebf3a1c26ec2d2d5f48163a26664775f9c974e56", accessor.targetSourceSha256)
        assertContains(accessor.source, "@Accessor(\"builtInRegistryHolder\")")
        assertContains(rule.notes().single().text, "runtime gate")
        val mixinSources = mapOf(
            "generated/mixin/LegacyEntityTypeTagAccessor.java" to accessor.source.replace("@PACKAGE@", "generated.mixin"),
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }"
        )
        assertEquals(target, execute("target-accessor", api(true) + generated + mixinSources + ("probe/Driver.java" to printed)))
        val guard = """
            package probe;
            public final class Guard {
                public static String run() {
                    try { $pkg.LegacyEntityTypeTags.is(net.minecraft.world.entity.EntityType.unknown(), new net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>>()); }
                    catch (IllegalStateException expected) { return expected.getMessage().split(":")[0]; }
                    return "accepted";
                }
            }
        """
        assertEquals("Untransported runtime EntityType subclass", execute("guard", api(true) + generated + ("probe/Guard.java" to guard), "probe.Guard"))
    }

    @Test fun `bound and unbound EntityType tag method references preserve single creation-time capture and eager NPE`() {
        val refSource = """
            package probe;
            import java.util.function.BiPredicate;
            import java.util.function.Predicate;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderSet;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.EntityType;
            public final class Driver {
                static final Holder.Reference<EntityType<?>> HOLDER = new Holder.Reference<>();
                static final TagKey<EntityType<?>> TAG = new TagKey<>();
                static final EntityType<?> TYPE = new EntityType<Object>(HOLDER);
                static final HolderSet<EntityType<?>> SET = holder -> holder == HOLDER;
                static int evals = 0;
                static EntityType<?> nextType() { evals++; return TYPE; }
                static EntityType<?> nilType() { evals++; return null; }
                public static String run() {
                    HOLDER.tags.add(TAG); evals = 0;
                    EntityType<?> localType = TYPE;
                    Predicate<TagKey<EntityType<?>>> tagPred = nextType()::is;
                    Predicate<HolderSet<EntityType<?>>> setPred = TYPE::is;
                    Predicate<TagKey<EntityType<?>>> localPred = localType::is;
                    Predicate<TagKey<EntityType<?>>> qualifiedFieldPred = Driver.TYPE::is;
                    BiPredicate<EntityType<?>, TagKey<EntityType<?>>> unbound = EntityType::is;
                    BiPredicate<EntityType<?>, HolderSet<EntityType<?>>> unboundSet = EntityType::is;
                    boolean r1 = tagPred.test(TAG);
                    boolean r2 = tagPred.test(TAG);
                    boolean r3 = setPred.test(SET);
                    boolean r4 = localPred.test(TAG);
                    boolean r5 = qualifiedFieldPred.test(TAG);
                    boolean r6 = unbound.test(TYPE, TAG);
                    boolean r7 = unboundSet.test(TYPE, SET);
                    boolean eagerNpe = false;
                    try {
                        Predicate<TagKey<EntityType<?>>> bad = nilType()::is;
                        if (bad != null) eagerNpe = false;
                    } catch (NullPointerException expected) {
                        eagerNpe = true;
                    }
                    return r1 + ":" + r2 + ":" + r3 + ":" + r4 + ":" + r5 + ":" + r6 + ":" + r7 + ":" + evals + ":" + eagerNpe;
                }
            }
        """.trimIndent()
        val fixture = fixture("method-refs", refSource)
        val unit = fixture.units.single()
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityTypeTags(fixture.root, fixture.units, fixture.solver, mixins)
        assertEquals(7, rule.plan(unit).size)
        rule.plan(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "$pkg.LegacyEntityTypeTags.bound(nextType())::is")
        assertContains(printed, "$pkg.LegacyEntityTypeTags.bound(TYPE)::is")
        assertContains(printed, "$pkg.LegacyEntityTypeTags.bound(localType)::is")
        assertContains(printed, "$pkg.LegacyEntityTypeTags.bound(Driver.TYPE)::is")
        assertContains(printed, "$pkg.LegacyEntityTypeTags::is")
        val generated = rule.generated().mapKeys { fixture.root.resolve("src/main/java").relativize(it.key).toString().replace('\\', '/') }
        val old = execute("ref-old", api(false) + ("probe/Driver.java" to refSource))
        val target = execute("ref-target", api(true) + generated + ("probe/Driver.java" to printed))
        assertEquals(old, target)
        assertEquals("true:true:true:true:true:true:true:2:true", target)
    }

    @Test fun `source overrides super references and support collisions refuse before source mutation`() {
        val variants = listOf(
            fixture("override", extra = mapOf("probe/CustomType.java" to """
                package probe;
                class CustomType extends net.minecraft.world.entity.EntityType<Object> {
                    CustomType() { super(null); }
                    @Override public boolean is(net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> tag) { return false; }
                }
            """)) to "override",
            fixture("super-ref", extra = mapOf("probe/SubType.java" to """
                package probe;
                class SubType extends net.minecraft.world.entity.EntityType<Object> {
                    SubType() { super(null); }
                    java.util.function.Predicate<net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>>> bad() { return super::is; }
                }
            """)) to "Super EntityType tag method reference",
            fixture("collision").also { put(it.root, "src/main/java/${pkg.replace('.', '/')}/LegacyEntityTypeTags.java", "// retained user source") } to "collides"
        )
        for ((fixture, fragment) in variants) {
            val before = fixture.units.map(LexicalPreservingPrinter::print)
            val failure = assertFailsWith<IllegalArgumentException> { Neo2612EntityTypeTags(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins()) }
            assertContains(failure.message.orEmpty(), fragment)
            assertEquals(before, fixture.units.map(LexicalPreservingPrinter::print))
        }
    }

    @Test fun `untypable lambda-like receivers with item values or item tags and sets stay with their own API`() {
        // The real AvoidEntityGoal diamond-constructor predicate has an uninferred receiver in the legacy solver.
        // Its Item argument still proves that is(...) cannot be either EntityType signature. Also retain this proof
        // for TagKey<Item> and HolderSet<Item>, whose erased names alone overlap the entity query signatures.
        val fixture = fixture("disjoint-arguments", """
            package probe;
            class Driver {
                net.minecraft.world.item.Item item;
                net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag;
                net.minecraft.core.HolderSet<net.minecraft.world.item.Item> set;
                boolean run(UninferredReceiver p) {
                    return p.getMainHandItem().is(item) || p.getMainHandItem().is(tag) || p.getMainHandItem().is(set);
                }
            }
        """.trimIndent())
        val unit = fixture.units.single()
        val before = LexicalPreservingPrinter.print(unit)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612EntityTypeTags(fixture.root, fixture.units, fixture.solver, mixins)
        assertTrue(rule.plan(unit).isEmpty())
        assertTrue(rule.generated().isEmpty())
        assertTrue(mixins.registered(fixture.root).isEmpty())
        assertEquals(before, LexicalPreservingPrinter.print(unit))
    }

    private fun execute(name: String, sources: Map<String, String>, entry: String = "probe.Driver"): String {
        val root = temp.resolve(name).createDirectories(); val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (path, text) -> put(root, path, text) }
        val output = ByteArrayOutputStream()
        assertEquals(0, requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null, output, output,
            *(listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), output.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass(entry).getMethod("run").invoke(null).toString() }
    }
}
