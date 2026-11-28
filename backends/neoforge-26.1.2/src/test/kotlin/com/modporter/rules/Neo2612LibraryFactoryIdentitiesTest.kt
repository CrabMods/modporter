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
import com.modporter.rules.neoforge1211to2612.Neo2612LibraryFactoryIdentities
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Neo2612LibraryFactoryIdentitiesTest {
    @TempDir lateinit var temp: Path

    private fun write(root: Path, type: String, source: String): Path =
        root.resolve(type.replace('.', '/') + ".java").also {
            it.parent.createDirectories()
            it.writeText(source.trimIndent())
        }

    private fun fixture(family: String, holderLookup: String = "getOwner().get(getName(), getRegistryKey())",
                        legacyLootReset: Boolean = false): Pair<JavaParser, CompilationUnit> {
        val root = temp.resolve(family)
        val owner = if (family == "item") "net.minecraft.world.item.Item" else "net.minecraft.world.level.block.state.BlockBehaviour"
        write(root, owner, "package ${owner.substringBeforeLast('.')}; public class ${owner.substringAfterLast('.')} { public static class Properties {} }")
        write(root, "net.minecraft.resources.ResourceKey", "package net.minecraft.resources; public class ResourceKey<R> {}")
        write(root, "net.neoforged.neoforge.registries.DeferredHolder", """
            package net.neoforged.neoforge.registries;
            public class DeferredHolder<R> { public net.minecraft.resources.ResourceKey<R> getKey() { return null; } }
        """)
        write(root, "com.tterrag.registrate.util.entry.RegistryEntry", """
            package com.tterrag.registrate.util.entry;
            public class RegistryEntry<R> extends net.neoforged.neoforge.registries.DeferredHolder<R> {}
        """)
        write(root, "com.tterrag.registrate.util.nullness.NonNullFunction", """
            package com.tterrag.registrate.util.nullness;
            public interface NonNullFunction<P,T> extends java.util.function.Function<P,T> {}
        """)
        if (legacyLootReset) write(root, "net.neoforged.fml.util.ObfuscationReflectionHelper", """
            package net.neoforged.fml.util;
            public class ObfuscationReflectionHelper {
                public static void setPrivateValue(Class<?> owner, Object receiver, Object value, String name) {}
            }
        """)
        write(root, "com.tterrag.registrate.builders.Builder", """
            package com.tterrag.registrate.builders;
            import com.tterrag.registrate.util.entry.RegistryEntry;
            public interface Builder<R> {
                interface Owner<R> { RegistryEntry<R> get(String name, Object registry); }
                Owner<R> getOwner();
                String getName();
                Object getRegistryKey();
                default RegistryEntry<R> get() { return $holderLookup; }
            }
        """)
        val type = family.replaceFirstChar { it.uppercaseChar() } + "Builder"
        val source = write(root, "com.tterrag.registrate.builders.$type", """
            package com.tterrag.registrate.builders;
            import $owner.Properties;
            import com.tterrag.registrate.util.nullness.NonNullFunction;
            ${if (legacyLootReset) "import net.neoforged.fml.util.ObfuscationReflectionHelper;" else ""}
            public abstract class $type extends AbstractBuilder {
                private NonNullFunction<Properties, Object> factory;
                private NonNullFunction<Properties, Properties> propertiesCallback;
                protected Object createEntry() {
                    Properties properties = new Properties();
                    ${if (legacyLootReset) "ObfuscationReflectionHelper.setPrivateValue(Properties.class, properties, null, \"drops\");" else ""}
                    properties = propertiesCallback.apply(properties);
                    return factory.apply(properties);
                }
            }
        """)
        write(root, "com.tterrag.registrate.builders.AbstractBuilder", """
            package com.tterrag.registrate.builders;
            public abstract class AbstractBuilder implements Builder<Object> {}
        """)
        val types = CombinedTypeSolver(JavaParserTypeSolver(root), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(types))
        val parser = JavaParser(config)
        val unit = parser.parse(source).result.orElseThrow().also(LexicalPreservingPrinter::setup)
        return parser to unit
    }

    @Test fun passesCapturedKeyAfterTheSourcePropertiesCallback() {
        for (family in listOf("item", "block")) {
            val (parser, unit) = fixture(family)
            Neo2612LibraryFactoryIdentities.plan(unit).single().invoke()
            val printed = LexicalPreservingPrinter.print(unit)
            val after = parser.parse(printed).result.orElseThrow()
            val calls = after.findAll(MethodCallExpr::class.java)
            val factory = calls.single { it.scope.orElse(null)?.toString() == "factory" }
            assertEquals("properties.setId(this.get().getKey())", factory.getArgument(0).toString())
            assertTrue(printed.indexOf("propertiesCallback.apply(properties)") < printed.indexOf("properties.setId"))
            assertTrue(Neo2612LibraryFactoryIdentities.plan(unit).isEmpty())
        }
    }

    @Test fun refusesAnUnprovenRegistryHolderLookupBeforeEditing() {
        val (_, unit) = fixture("block", "null")
        val source = LexicalPreservingPrinter.print(unit)
        assertFailsWith<IllegalArgumentException> { Neo2612LibraryFactoryIdentities.plan(unit) }
        assertEquals(source, LexicalPreservingPrinter.print(unit))
    }

    @Test fun replacesTheOldLootResetBeforeTheSourceCallback() {
        val (parser, unit) = fixture("block", legacyLootReset = true)
        Neo2612LibraryFactoryIdentities.plan(unit).single().invoke()
        val source = LexicalPreservingPrinter.print(unit)
        val parsed = parser.parse(source).result.orElseThrow()
        val create = parsed.getClassByName("BlockBuilder").orElseThrow().getMethodsByName("createEntry").single()
        val body = create.body.orElseThrow().statements.map { it.toString() }
        assertEquals("var modporterRegistrationKey = this.get().getKey();", body[1])
        assertEquals("properties.overrideLootTable(java.util.Optional.of(net.minecraft.resources.ResourceKey.create(" +
            "net.minecraft.core.registries.Registries.LOOT_TABLE, modporterRegistrationKey.identifier().withPrefix(\"blocks/\"))));", body[2])
        assertEquals("properties = propertiesCallback.apply(properties);", body[3])
        assertEquals("return factory.apply(properties.setId(modporterRegistrationKey));", body[4])
        assertTrue("ObfuscationReflectionHelper" !in source)
        assertTrue(Neo2612LibraryFactoryIdentities.plan(unit).isEmpty())
    }
}
