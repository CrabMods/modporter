package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeParseDoublePassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativeParseDoublePass.TARGET_ENV)
    private fun requirePins() = assumeTrue(old != null && target != null)
    private fun put(source: String): Path {
        val f = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, source)
    }
    private val import = "import net.minecraft.util.math.MathHelper;"
    private val helper = "modporter\$legacyParseDouble"

    @Test fun omittedProfileDoesNotWrite() {
        val text = "$import class Carrier { double f(){return MathHelper.getDouble(null,0);} }"
        val f = put(text)
        assertTrue(Forge1122NativeParseDoublePass(null, null, null).apply(root).changes.isEmpty())
        assertEquals(text, Files.readString(f))
    }

    @Test fun exactNativeCallAndOrderedMinimum() {
        requirePins()
        val text = "$import class Carrier { double f(String key,double fallback,double minimum) {" +
            "return MathHelper.getDouble(key,fallback) + MathHelper.getDouble(key,fallback,minimum); } }"
        val f = put(text)
        val pass = Forge1122NativeParseDoublePass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(text, Files.readString(f))
        assertEquals(1, pass.apply(root).changes.size)
        val rewritten = Files.readString(f)
        assertTrue(rewritten.contains("$helper(key,fallback) + $helper(key,fallback,minimum)"))
        assertTrue(rewritten.contains("return java.lang.Math.max(minimum, $helper(text, fallback));"))
        assertTrue(rewritten.contains("catch (java.lang.Throwable ignored)"))
    }

    @Test fun nonNativeOrUnprovedScopesCannotChangeBytes() {
        requirePins()
        val text = "$import class Carrier { double f(){return MathHelper.getDouble(null,0);} }"
        val pass = Forge1122NativeParseDoublePass(old, target, null)
        for (bad in listOf(
            "$import class Carrier { class Inner { double f(){return MathHelper.getDouble(null,0);} } }",
            "class Carrier { static class MathHelper { static double getDouble(String s,double d){return d;} } double f(){return MathHelper.getDouble(null,0);} }",
            "$import class Carrier { MathHelper receiver(){return null;} double f(){return receiver().getDouble(null,0);} }",
            "$import class Carrier { java.util.function.ToDoubleBiFunction<String,Double> p=MathHelper::getDouble; }",
            "$import class Carrier { double $helper(String s,double x){return x;} double f(){return MathHelper.getDouble(null,0);} }",
            "$import class Carrier { static class java { static class lang { static class String {} } } double f(){return MathHelper.getDouble(null,0);} }"
        )) {
            val f = put(bad)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(bad, Files.readString(f))
        }
        val f = put(text)
        assertTrue(Forge1122NativeParseDoublePass(old, old, null).apply(root).changes.isEmpty())
        assertEquals(text, Files.readString(f))
    }
}
