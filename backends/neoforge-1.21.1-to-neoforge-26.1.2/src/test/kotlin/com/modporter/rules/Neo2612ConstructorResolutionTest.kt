package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612Resolution
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFails

class Neo2612ConstructorResolutionTest {
    @TempDir lateinit var temp: Path

    private fun invocation(name: String, item: String, magnet: String): ExplicitConstructorInvocationStmt {
        val api = temp.resolve("$name-api")
        val source = temp.resolve("$name-src")
        api.resolve("net/minecraft/world/item/Item.java").also { it.parent.createDirectories() }.writeText(item)
        source.resolve("example/Magnet.java").also { it.parent.createDirectories() }.writeText(magnet)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source, config)); solver.add(ReflectionTypeSolver())
        return JavaParser(config).parse(source.resolve("example/Magnet.java")).result.orElseThrow()
            .findFirst(ExplicitConstructorInvocationStmt::class.java).orElseThrow()
    }

    // TwilightForest OreMagnetItem: `import java.util.*;` and the inherited member type Item.Properties.
    @Test fun `super call binds the one same-arity superclass constructor when an on-demand import shadows an inherited member type`() {
        val call = invocation("single", """
            package net.minecraft.world.item;
            public class Item { public static class Properties {} public Item(Properties properties) {} protected Item(Properties a, Properties b) {} }
        """.trimIndent(), """
            package example;
            import java.util.*;
            import net.minecraft.world.item.Item;
            public class Magnet extends Item { public Magnet(Properties properties) { super(properties); } }
        """.trimIndent())
        // JavaParser types `properties` as java.util.Properties (on-demand import before the inherited member type, against JLS 6.4.1).
        assertFails { call.resolve() }
        val bound = Neo2612Resolution.constructor(call)
        assertEquals("net.minecraft.world.item.Item", bound.declaringType().qualifiedName)
        assertEquals(listOf("net.minecraft.world.item.Item.Properties"), (0 until bound.numberOfParams).map { bound.getParam(it).type.describe() })
    }

    @Test fun `same-arity superclass constructors bind by the known argument types and stay unresolved when ambiguous`() {
        val typed = invocation("typed", """
            package net.minecraft.world.item;
            public class Item { public static class Properties {}
                public Item(Properties properties, String name) {}
                public Item(Properties properties, Integer weight) {}
            }
        """.trimIndent(), """
            package example;
            import java.util.*;
            import net.minecraft.world.item.Item;
            public class Magnet extends Item { public Magnet(Properties properties, String name) { super(properties, name); } }
        """.trimIndent())
        assertFails { typed.resolve() }
        val bound = Neo2612Resolution.constructor(typed)
        assertEquals(listOf("net.minecraft.world.item.Item.Properties", "java.lang.String"), (0 until bound.numberOfParams).map { bound.getParam(it).type.describe() })

        // The shadowed argument is unknown, so both one-argument constructors remain applicable: the failure stays.
        val ambiguous = invocation("ambiguous", """
            package net.minecraft.world.item;
            public class Item { public static class Properties {} public Item(Properties properties) {} public Item(String name) {} }
        """.trimIndent(), """
            package example;
            import java.util.*;
            import net.minecraft.world.item.Item;
            public class Magnet extends Item { public Magnet(Properties properties) { super(properties); } }
        """.trimIndent())
        assertFails { Neo2612Resolution.constructor(ambiguous) }

        // A variable-arity constructor that could take the arguments keeps the failure too.
        val variadic = invocation("variadic", """
            package net.minecraft.world.item;
            public class Item { public static class Properties {} public Item(Properties properties) {} public Item(Properties properties, String... tags) {} }
        """.trimIndent(), """
            package example;
            import java.util.*;
            import net.minecraft.world.item.Item;
            public class Magnet extends Item { public Magnet(Properties properties) { super(properties); } }
        """.trimIndent())
        assertFails { Neo2612Resolution.constructor(variadic) }
    }
}
