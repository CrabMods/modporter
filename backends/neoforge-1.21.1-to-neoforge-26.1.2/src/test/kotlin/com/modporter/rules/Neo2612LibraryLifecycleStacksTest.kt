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
import com.modporter.rules.neoforge1211to2612.Neo2612LibraryLifecycleStacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612LibraryLifecycleStacksTest {
    @TempDir lateinit var temp: Path

    private fun fixture(): Pair<JavaParser, CompilationUnit> {
        fun write(relative: String, text: String): Path = temp.resolve(relative).also {
            it.parent.createDirectories()
            it.writeText(text.trimIndent())
        }
        write("settings.gradle", "rootProject.name = 'shared'")
        write("src/test/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"testmod\"")
        write("api/net/neoforged/bus/api/IEventBus.java", """
            package net.neoforged.bus.api;
            public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> handler); }
        """)
        write("api/net/neoforged/fml/event/lifecycle/FMLCommonSetupEvent.java", """
            package net.neoforged.fml.event.lifecycle;
            public class FMLCommonSetupEvent {}
        """)
        write("api/com/tterrag/registrate/util/entry/ItemProviderEntry.java", """
            package com.tterrag.registrate.util.entry;
            import net.minecraft.world.item.ItemStack;
            public class ItemProviderEntry { public ItemStack asStack() { return new ItemStack(this); } }
        """)
        write("api/net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack { public ItemStack(Object item) {} }
        """)
        val java = write("src/test/java/example/TestMod.java", """
            package example;
            import com.tterrag.registrate.util.entry.ItemProviderEntry;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
            class TestMod {
                private final ItemProviderEntry entry = new ItemProviderEntry();
                private final boolean callbackRan = true;
                TestMod(IEventBus bus) { bus.addListener(this::setup); }
                private void setup(FMLCommonSetupEvent event) {
                    if (!callbackRan) throw new IllegalStateException("register callback must have run");
                    entry.asStack();
                    System.out.println("keep setup order");
                }
                Object factoryForLater() { return entry.asStack(); }
            }
        """)
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("api")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        return parser to parser.parse(java).result.orElseThrow().also(LexicalPreservingPrinter::setup)
    }

    @Test fun keepsTheEarlyRegistrationCheckAndDefersTheDiscardedStackToOneServerStart() {
        val (parser, unit) = fixture()
        Neo2612LibraryLifecycleStacks.plan(temp, unit).single().invoke()
        val printed = LexicalPreservingPrinter.print(unit)
        val after = parser.parse(printed).result.orElseThrow()
        val test = after.getClassByName("TestMod").orElseThrow()
        val setup = test.getMethodsByName("setup").single().body.orElseThrow().statements
        assertEquals(3, setup.size)
        assertTrue(setup.first().toString().contains("if (!callbackRan)"))
        val listener = setup[1].toString()
        assertTrue(listener.contains("ServerAboutToStartEvent") && listener.contains("compareAndSet(false, true)"), listener)
        assertEquals(1, setup[1].findAll(MethodCallExpr::class.java).count { it.nameAsString == "asStack" })
        assertEquals("System.out.println(\"keep setup order\");", setup[2].toString())
        assertTrue(test.getMethodsByName("factoryForLater").single().toString().contains("return entry.asStack();"))
        assertTrue(Neo2612LibraryLifecycleStacks.plan(temp, unit).isEmpty())
    }
}
