// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ComponentReloads
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ComponentReloadsTest {
    @TempDir lateinit var root: Path

    @Test fun `only a resource loader that decodes the nested registered item codec waits for components`() {
        fun put(name: String, code: String) {
            root.resolve(name).also { it.parent.createDirectories(); it.writeText(code) }
        }
        put("com/mojang/serialization/Codec.java", "package com.mojang.serialization; public interface Codec<T> {}")
        put("net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public class BuiltInRegistries { public static Object ITEM, BLOCK; }
        """)
        put("sample/Items.java", """
            package sample;
            import com.mojang.serialization.Codec;
            import net.minecraft.core.registries.BuiltInRegistries;
            class Items {
                static Codec<Object> STACK = BuiltInRegistries.ITEM.byNameCodec().xmap(Item::getDefaultInstance, Stack::getItem);
                static Codec<Object> NAME = BuiltInRegistries.ITEM.byNameCodec();
                static Codec<Object> OTHER = BuiltInRegistries.BLOCK.byNameCodec().xmap(Block::getDefaultInstance, Stack::getItem);
                static Codec<Object> LOOP = Items.LOOP;
            }
        """.trimIndent())
        put("sample/Groups.java", """
            package sample;
            import com.mojang.serialization.Codec;
            class Groups { static Codec<Object> GROUP = Items.STACK.listOf(); }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(root, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val contract = Neo2612ComponentReloads()
        fun consumes(field: String, manager: String = "input"): Boolean {
            val source = """
                package sample;
                class Loader {
                    static void load(Object input, Object registries) {
                        $manager.listResources("data", r -> true);
                        $field.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json);
                    }
                }
            """.trimIndent()
            val method = parser.parse(source).result.orElseThrow().findFirst(MethodDeclaration::class.java).orElseThrow()
            return contract.consumesStackCodec(method)
        }
        assertTrue(consumes("Groups.GROUP"))
        assertFalse(consumes("Groups.GROUP", "anotherManager"))
        assertFalse(consumes("Items.NAME"))
        assertFalse(consumes("Items.OTHER"))
        assertFalse(consumes("Items.LOOP"))
        put("gradle.properties", "mod_id=sample\n")
        val unit = parser.parse(root.resolve("sample/Items.java")).result.orElseThrow()
        val names = contract.itemNames(root, unit)
        assertEquals(1, names.size)
        names.single().second.invoke()
        assertTrue(contract.itemNames(root, unit).isEmpty())
        assertContains(unit.toString(), "LegacyItemNames.decode(BuiltInRegistries.ITEM.byNameCodec()).xmap")
        assertContains(unit.toString(), "BuiltInRegistries.BLOCK.byNameCodec().xmap")
        val generated = contract.generated(root).values.single()
        assertContains(generated, "case \"minecraft:chain\", \"chain\" -> \"minecraft:iron_chain\";")
        assertContains(generated, "return registry.decode(ops, input);")
    }
}
