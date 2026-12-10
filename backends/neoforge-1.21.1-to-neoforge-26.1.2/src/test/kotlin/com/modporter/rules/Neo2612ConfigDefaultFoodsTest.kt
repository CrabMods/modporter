// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ConfigDefaultFoods
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertTrue

class Neo2612ConfigDefaultFoodsTest {
    @TempDir lateinit var temp: Path

    @Test fun keepsExplicitConfigImmediateAndSchedulesOnlyTheDefaultFoodScan() {
        fun write(relative: String, text: String): Path = temp.resolve(relative).also {
            it.parent.createDirectories()
            it.writeText(text.trimIndent())
        }
        write("gradle.properties", "mod_id=example")
        write("api/net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public ItemStack getDefaultInstance() { return null; } }
        """)
        write("api/net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public record Food(int nutrition) {}
                public Food getFoodProperties(Object entity) { return null; }
            }
        """)
        write("api/net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public class BuiltInRegistries { public static final java.util.List<net.minecraft.world.item.Item> ITEM = java.util.List.of(); }
        """)
        write("api/net/neoforged/fml/event/config/ModConfigEvent.java", """
            package net.neoforged.fml.event.config;
            public class ModConfigEvent { public static class Loading {} }
        """)
        write("api/net/neoforged/bus/api/SubscribeEvent.java", """
            package net.neoforged.bus.api;
            public @interface SubscribeEvent {}
        """)
        val source = write("src/main/java/example/Config.java", """
            package example;
            import java.util.List;
            import java.util.Set;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.item.Item;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.event.config.ModConfigEvent;
            public class Config {
                static List<Item> foods;
                @SubscribeEvent public static void load(ModConfigEvent.Loading event) { refresh(); }
                private static void refresh() {
                    Set<Item> explicit = Set.of();
                    Set<Item> excluded = Set.of();
                    if (!explicit.isEmpty()) {
                        foods = explicit.stream().toList();
                    } else {
                        foods = BuiltInRegistries.ITEM.stream().filter(item -> item.getDefaultInstance().getFoodProperties(null) != null
                            && item.getDefaultInstance().getFoodProperties(null).nutrition() >= 4).filter(item -> !excluded.contains(item)).toList();
                    }
                }
            }
        """)
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("api")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse(source).result.orElseThrow().also(LexicalPreservingPrinter::setup)
        val rule = Neo2612ConfigDefaultFoods(temp, "com.modporter.generated.example.v2612.items", types)
        rule.plan(unit).single().invoke()
        val target = LexicalPreservingPrinter.print(unit)
        assertTrue(parser.parse(target).isSuccessful, target)
        assertTrue(target.contains("AfterItemComponents.replace(\"example.Config#foods\""), target)
        assertTrue(target.contains("AfterItemComponents.defer(\"example.Config#foods\""), target)
        assertTrue(target.contains("excluded.contains(item)"), target)
        assertTrue(rule.generated().values.single().contains("DefaultDataComponentsBoundEvent"))
        assertTrue(rule.plan(unit).isEmpty())
    }
}
