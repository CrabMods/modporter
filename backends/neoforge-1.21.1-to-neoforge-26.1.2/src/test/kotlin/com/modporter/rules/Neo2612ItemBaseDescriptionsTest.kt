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
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ItemBaseDescriptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612ItemBaseDescriptionsTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: List<CompilationUnit>,
        val mixins: Neo2612GeneratedMixins,
        val rule: Neo2612ItemBaseDescriptions
    )

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also { file ->
        file.parent.createDirectories()
        file.writeText(text.trimIndent())
    }

    private fun fixture(
        name: String,
        sources: Map<String, String>,
        apiExtra: Map<String, String> = emptyMap(),
        modId: Boolean = true
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        if (modId) put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        val apiSources = linkedMapOf(
            "net/minecraft/network/chat/Component.java" to """
                package net.minecraft.network.chat;
                public class Component {
                    public static Component translatable(String key) { return new Component(); }
                    public String getString() { return ""; }
                }
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item {
                    private String descriptionId;
                    public net.minecraft.network.chat.Component getDescription() {
                        return net.minecraft.network.chat.Component.translatable(getDescriptionId());
                    }
                    protected String getOrCreateDescriptionId() {
                        if (descriptionId == null) descriptionId = "item.example";
                        return descriptionId;
                    }
                    public String getDescriptionId() { return getOrCreateDescriptionId(); }
                }
            """
        )
        (apiSources + apiExtra).forEach { (path, source) -> put(api, path, source) }
        sources.forEach { (path, source) -> put(root, "src/main/java/$path", source) }

        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, configuration))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = sources.values.map { source ->
            LexicalPreservingPrinter.setup(parser.parse(source.trimIndent()).result.orElseThrow())
        }
        val mixins = Neo2612GeneratedMixins()
        return Fixture(root, units, mixins, Neo2612ItemBaseDescriptions(root, units, solver, mixins))
    }

    @Test fun `resolved call retains receiver node and generates per item bridge`() {
        val fixture = fixture("call", mapOf(
            "example/Use.java" to """
                package example;
                class Use {
                    net.minecraft.world.item.Item receiver() { return new net.minecraft.world.item.Item(); }
                    String run() { return receiver().getDescription().getString(); }
                }
            """,
            "example/CustomItem.java" to """
                package example;
                class CustomItem extends net.minecraft.world.item.Item {}
            """
        ))
        val unit = fixture.units.single { source -> source.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getDescription" } }
        val original = unit.findFirst(MethodCallExpr::class.java) { it.nameAsString == "getDescription" }.orElseThrow()
        val receiver = original.scope.orElseThrow()

        fixture.rule.plan(unit).forEach { it() }

        val migrated = unit.findFirst(MethodCallExpr::class.java) { it.nameAsString == "description" }.orElseThrow()
        assertEquals("com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions", migrated.scope.orElseThrow().toString())
        assertEquals(1, migrated.arguments.size)
        assertSame(receiver, migrated.arguments.single())
        assertSame(unit, receiver.findCompilationUnit().orElse(null))
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "LegacyItemBaseDescriptions.description(receiver()).getString()")

        val generated = fixture.rule.generated()
        assertEquals(2, generated.size)
        assertTrue(generated.keys.any { it.fileName.toString() == "LegacyItemDescriptionAccess.java" })
        assertTrue(generated.keys.any { it.fileName.toString() == "LegacyItemBaseDescriptions.java" })
        generated.values.forEach { source -> assertTrue(source.startsWith("// SPDX-License-Identifier: Apache-2.0"), source) }
        assertTrue(generated.values.none { "item.getName(" in it })

        val mixin = fixture.mixins.registered(fixture.root).single()
        assertEquals("LegacyItemDescriptionMixin", mixin.name)
        assertEquals("net.minecraft.world.item.Item", mixin.target)
        assertEquals("net/minecraft/world/item/Item.java", mixin.targetSource)
        assertEquals("ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885", mixin.targetSourceSha256)
        assertEquals("legacy Item description", mixin.family)
        assertTrue(mixin.source.startsWith("// SPDX-License-Identifier: Apache-2.0"), mixin.source)
        assertContains(mixin.source, "@Unique")
        assertContains(mixin.source, "private String modporter\$example\$legacyDescriptionId;")
        assertContains(mixin.source, "public final Component modporter\$example\$legacyDescription()")
        assertContains(mixin.source, "((Item)(Object)this).getDescriptionId()")
        assertContains(mixin.source, "return Component.translatable(descriptionId);")
        assertFalse("WeakHashMap" in mixin.source)
        assertFalse(".getName(" in mixin.source)
        val helperSource = generated.values.single { "final class LegacyItemBaseDescriptions" in it }
        assertContains(helperSource, "private static final Set<String> KNOWN_SOURCE_ITEMS = Set.of(\"example.CustomItem\")")
        assertContains(helperSource, "canonicalName == null || !KNOWN_SOURCE_ITEMS.contains(canonicalName)")
        assertContains(helperSource, "private static final ClassValue<String> LEGACY_OVERRIDE")
        assertContains(helperSource, "current.getDeclaredMethod(name)")
        assertFalse("getDeclaredMethods()" in helperSource)
        assertContains(helperSource, "Modifier.isPrivate(modifiers)")
        assertContains(helperSource, "Modifier.isStatic(modifiers)")
        assertContains(helperSource, "Cannot inspect runtime Item description hooks")
        assertContains(helperSource, "Untransported runtime Item description override")
        assertFalse("WeakHashMap" in helperSource)
        assertEquals(setOf("getDescription", "getDescriptionId", "getOrCreateDescriptionId"), fixture.rule.names())
        assertEquals(1, fixture.rule.notes().size)
    }

    @Test fun `source allowlist requires complete clean resolved Item lineage`() {
        val fixture = fixture(
            "allowlist-proof",
            mapOf(
                "example/Use.java" to """
                    package example;
                    class Use {
                        net.minecraft.network.chat.Component run(net.minecraft.world.item.Item item) {
                            return item.getDescription();
                        }
                    }
                """,
                "example/CleanItem.java" to """
                    package example;
                    class CleanItem extends net.minecraft.world.item.Item {}
                """,
                "example/ThroughLinked.java" to """
                    package example;
                    class ThroughLinked extends external.LinkedLegacyItem {}
                """,
                "example/IncompleteItem.java" to """
                    package example;
                    class IncompleteItem extends net.minecraft.world.item.Item {
                        missing.ClientOnly clientOnly() { return null; }
                    }
                """,
                "example/Outer.java" to """
                    package example;
                    class Outer {
                        static class NestedItem extends net.minecraft.world.item.Item {}
                    }
                """,
                "example/DuplicateOne.java" to """
                    package example;
                    class DuplicateItem extends net.minecraft.world.item.Item {}
                """,
                "example/DuplicateTwo.java" to """
                    package example;
                    class DuplicateItem extends net.minecraft.world.item.Item {}
                """
            ),
            mapOf("external/LinkedLegacyItem.java" to """
                package external;
                public class LinkedLegacyItem extends net.minecraft.world.item.Item {
                    @Override public net.minecraft.network.chat.Component getDescription() { return null; }
                }
            """)
        )
        val helperSource = fixture.rule.generated().values.single { "final class LegacyItemBaseDescriptions" in it }
        assertContains(helperSource, "Set.of(\"example.CleanItem\")")
        assertFalse("example.ThroughLinked" in helperSource)
        assertFalse("example.IncompleteItem" in helperSource)
        assertFalse("example.Outer.NestedItem" in helperSource)
        assertFalse("example.DuplicateItem" in helperSource)
    }

    @Test fun `project source shadow of pinned Item disables source bypass`() {
        val fixture = fixture("item-shadow", mapOf(
            "example/Use.java" to """
                package example;
                class Use {
                    net.minecraft.network.chat.Component run(net.minecraft.world.item.Item item) {
                        return item.getDescription();
                    }
                }
            """,
            "example/CleanItem.java" to """
                package example;
                class CleanItem extends net.minecraft.world.item.Item {}
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item {}
            """
        ))
        val helperSource = fixture.rule.generated().values.single { "final class LegacyItemBaseDescriptions" in it }
        assertContains(helperSource, "private static final Set<String> KNOWN_SOURCE_ITEMS = Set.of()")
        assertFalse("example.CleanItem" in helperSource)
    }

    @Test fun `source legacy declarations and bridge collisions fail before mutation`() {
        val declarations = listOf(
            "@Override public net.minecraft.network.chat.Component getDescription() { return null; }",
            "@Override public String getDescriptionId() { return \"custom\"; }",
            "@Override protected String getOrCreateDescriptionId() { return \"custom\"; }",
            "public net.minecraft.network.chat.Component modporter\$example\$legacyDescription() { return null; }"
        )
        for ((index, declaration) in declarations.withIndex()) {
            val failure = assertFailsWith<IllegalArgumentException> {
                fixture("declaration-$index", mapOf("example/CustomItem.java" to """
                    package example;
                    class CustomItem extends net.minecraft.world.item.Item { $declaration }
                """))
            }
            assertTrue(failure.message.orEmpty().contains("Item"), failure.message)
        }
    }

    @Test fun `implicit calls use the local item instance`() {
        val local = fixture("implicit", mapOf("example/Implicit.java" to """
            package example;
            class Implicit extends net.minecraft.world.item.Item {
                net.minecraft.network.chat.Component run() { return getDescription(); }
            }
        """))
        val unit = local.units.single()
        local.rule.plan(unit).forEach { it() }
        assertContains(LexicalPreservingPrinter.print(unit), "LegacyItemBaseDescriptions.description(this)")
    }

    @Test fun `method references enclosing calls and super dispatch fail closed`() {
        assertFailsWith<IllegalArgumentException> {
            fixture("reference", mapOf("example/Reference.java" to """
                package example;
                class Reference {
                    java.util.function.Function<net.minecraft.world.item.Item, net.minecraft.network.chat.Component> value =
                        net.minecraft.world.item.Item::getDescription;
                }
            """))
        }
        assertFailsWith<IllegalArgumentException> {
            fixture("enclosing", mapOf("example/Implicit.java" to """
                package example;
                class Implicit extends net.minecraft.world.item.Item {
                    class Nested { net.minecraft.network.chat.Component run() { return getDescription(); } }
                }
            """))
        }
        assertFailsWith<IllegalArgumentException> {
            fixture("super", mapOf("example/SuperUse.java" to """
                package example;
                class SuperUse extends net.minecraft.world.item.Item {
                    net.minecraft.network.chat.Component run() { return super.getDescription(); }
                }
            """))
        }
    }

    @Test fun `linked override refuses while unrelated same name remains untouched`() {
        assertFailsWith<IllegalArgumentException> {
            fixture(
                "linked",
                mapOf("example/Use.java" to """
                    package example;
                    class Use { net.minecraft.network.chat.Component run(external.SpecialItem item) { return item.getDescription(); } }
                """),
                mapOf("external/SpecialItem.java" to """
                    package external;
                    public class SpecialItem extends net.minecraft.world.item.Item {
                        @Override public net.minecraft.network.chat.Component getDescription() { return null; }
                    }
                """)
            )
        }

        val unrelated = fixture("unrelated", mapOf("example/Unrelated.java" to """
            package example;
            class Unrelated {
                String getDescription() { return "unrelated"; }
                String run() { return getDescription(); }
            }
        """))
        val before = LexicalPreservingPrinter.print(unrelated.units.single())
        assertTrue(unrelated.rule.plan(unrelated.units.single()).isEmpty())
        assertEquals(before, LexicalPreservingPrinter.print(unrelated.units.single()))
        assertTrue(unrelated.rule.generated().isEmpty())
        assertTrue(unrelated.mixins.registered(unrelated.root).isEmpty())
        assertTrue(unrelated.rule.notes().isEmpty())
    }

    @Test fun `ownerless project stays unused for unrelated zero argument methods`() {
        val fixture = fixture("ownerless-unused", mapOf("example/Unrelated.java" to """
            package example;
            class Unrelated {
                String getDescription() { return "unrelated"; }
                String anotherMethod() { return getDescription(); }
            }
        """), modId = false)
        assertTrue(fixture.units.flatMap { fixture.rule.plan(it) }.isEmpty())
        assertTrue(fixture.rule.generated().isEmpty())
        assertTrue(fixture.mixins.registered(fixture.root).isEmpty())
    }

    @Test fun `missing support owner refuses a real call without registering output`() {
        assertFailsWith<IllegalArgumentException> {
            fixture("ownerless", mapOf("example/Use.java" to """
                package example;
                class Use { net.minecraft.network.chat.Component run(net.minecraft.world.item.Item item) { return item.getDescription(); } }
            """), modId = false)
        }
    }
}
