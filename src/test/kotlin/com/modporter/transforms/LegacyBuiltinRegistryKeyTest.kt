package com.modporter.core.transforms.structural

import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyBuiltinRegistryKeyTest {
    private val forge = "net.minecraftforge.registries.ForgeRegistries"
    private val builtin = "net.minecraft.core.registries.BuiltInRegistries"
    private val target = "net.minecraft.core.registries.Registries"
    private fun example(expression: String, imports: String = "", owner: String = "class Example") =
        "package sample;\n$imports\n$owner { Object get(){ return wrap($expression); } }\n"

    @Test fun preservesExactTypedStockKeyWithoutTouchingUnrelatedCalls() {
        val cases = listOf(
            Triple("import $forge;", "ForgeRegistries.ITEMS.getRegistryKey()", "ITEM"),
            Triple("", "$forge.BLOCKS.getRegistryKey()", "BLOCK"),
            Triple("import $builtin;", "BuiltInRegistries.ITEM.getRegistryKey()", "ITEM"),
            Triple("", "$builtin.BLOCK.getRegistryKey()", "BLOCK"),
            Triple("import $builtin;", "BuiltInRegistries . BLOCK . getRegistryKey ( )", "BLOCK")
        )
        for ((imports, old, field) in cases) {
            val input = example(old, imports).replace("Object get", "/* 豆 😀 */\tObject get")
            val expected = input.replace(old, "$target.$field")
            for (sep in listOf("\n", "\r\n", "\r")) {
                val actual = LegacyBuiltinRegistryKey.migrate(input.replace("\n", sep))
                assertEquals(expected.replace("\n", sep), actual)
                assertEquals(actual, LegacyBuiltinRegistryKey.migrate(actual))
            }
        }
        val valueSlots = listOf(
            "import $builtin; class Example { Object f() { return wrap(() -> outer(BuiltInRegistries.ITEM.getRegistryKey())); } }",
            "import $builtin; class Example { Object f() { return wrap(() -> (BuiltInRegistries.ITEM.getRegistryKey())); } }",
            "import $builtin; class Example { Object g() { return wrap((BuiltInRegistries.ITEM.getRegistryKey())); } }",
            "import $builtin; class Example { Object f(int n) { return switch (n) { default -> { yield BuiltInRegistries.ITEM.getRegistryKey(); } }; } }"
        )
        for (value in valueSlots) assertEquals(value.replace("BuiltInRegistries.ITEM.getRegistryKey()", "$target.ITEM"),
            LegacyBuiltinRegistryKey.migrate(value))
        val input = "import $builtin;\nclass Example { Object f() { return both(BuiltInRegistries.ITEM.getRegistryKey(), BuiltInRegistries.BLOCK.getRegistryKey()); } }\n"
        assertEquals(input.replace("BuiltInRegistries.ITEM.getRegistryKey()", "$target.ITEM")
            .replace("BuiltInRegistries.BLOCK.getRegistryKey()", "$target.BLOCK"), LegacyBuiltinRegistryKey.migrate(input))
    }

    @Test fun doesNotRewriteOpenScopesOrNonStockLookalikes() {
        val cases = listOf(
            example("BuiltInRegistries.ITEM.getRegistryKey()", "import unrelated.BuiltInRegistries;"),
            example("BuiltInRegistries.ITEM.getRegistryKey()", "import $builtin;\nimport other.*;"),
            example("BuiltInRegistries.ITEM.getRegistryKey()", "import $builtin;\nimport static other.Own.*;"),
            example("BuiltInRegistries.ITEM.getRegistryKey()", "import $builtin;", "class Example extends Other"),
            example("$builtin.ITEM.getRegistryKey()", "import other.net;"),
            example("$builtin.ITEM.getRegistryKey()", "", "class Example<net>"),
            example("BuiltInRegistries.BLOCK/* note */.getRegistryKey()", "import $builtin;"),
            example("BuiltInRegistries.ITEM.getRegistryKey(arg)", "import $builtin;"),
            example("BuiltInRegistries.ITEM.<Holder>getRegistryKey()", "import $builtin;"),
            example("BuiltInRegistries.SOUND_EVENT.getRegistryKey()", "import $builtin;"),
            example("ForgeRegistries.FLUIDS.getRegistryKey()", "import $forge;"),
            example("otherRegistry.getRegistryKey()"),
            example("customDeferred.getRegistryKey()", "import net.neoforged.neoforge.registries.DeferredRegister;"),
            example("event.getRegistryKey()"),
            example("BuiltInRegistries.ITEM.key()", "import $builtin;"),
            "import $builtin; class T { void f() { BuiltInRegistries.ITEM.getRegistryKey(); } }",
            "import $builtin; class T { void f() { for(BuiltInRegistries.ITEM.getRegistryKey(); true; ) {} } }",
            "import $builtin; class T { void f() { for(; true; BuiltInRegistries.ITEM.getRegistryKey()) {} } }",
            "import $builtin; class T { void f() { submit(() -> BuiltInRegistries.ITEM.getRegistryKey()); } }",
            "import $builtin; class T { Runnable f() { return () -> { BuiltInRegistries.ITEM.getRegistryKey(); }; } }",
            "import $builtin; class T { void f(int n) { switch (n) { default -> BuiltInRegistries.ITEM.getRegistryKey(); } } }",
            example("$target.ITEM"),
            example("\"BuiltInRegistries.ITEM.getRegistryKey()\"", "import $builtin;"),
            example("/* BuiltInRegistries.ITEM.getRegistryKey() */ noOperation()", "import $builtin;"),
            "import $forge; class T { Object get(Fake ForgeRegistries){ return ForgeRegistries.ITEMS.getRegistryKey(); } }",
            "import $builtin; class T { Object get() { return this.BuiltInRegistries.ITEM.getRegistryKey(); } }",
            "class T { Object get(Fake net){ return $builtin.ITEM.getRegistryKey(); } }",
            "class T { Object f(Object o){ return switch(o){ case Fake net -> $builtin.ITEM.getRegistryKey(); default -> null; }; } }",
            "import $builtin; class T { Object f(){ return new Other(){ Object g(){ return BuiltInRegistries.ITEM.getRegistryKey(); } }; } }",
            "class T { Object g(){ return \\\u006eet.minecraft.core.registries.BuiltInRegistries.ITEM.getRegistryKey(); } }"
        )
        for (input in cases) assertEquals(input, LegacyBuiltinRegistryKey.migrate(input), input)
    }
}
