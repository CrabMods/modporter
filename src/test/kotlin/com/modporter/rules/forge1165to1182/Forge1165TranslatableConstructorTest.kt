package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165TranslatableConstructorTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.text.TranslationTextComponent"
    private val target = "net.minecraft.network.chat.TranslatableComponent"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target", "old-brigadier", "target-brigadier").map {
            System.getProperty("modporter.forgeTranslation.$it")
        }
        assumeTrue(configured.all { it != null }, "Stock source/target translation SDKs and Brigadier inputs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0], paths[2], paths[3]) else paths
        Files.writeString(marker, (listOf(Forge1165TranslatableConstructorPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun acceptedConstructorsRebindWithoutChangingConsumer() {
        val p = source("""
            String key(){ return "base"; }
            String zero(){ return new TranslationTextComponent(key() + ".shown").getKey(); }
            String many(){ return new TranslationTextComponent("missing", "雪", "prefix" + "suffix").getString(); }
        """)
        val before = Files.readString(p)
        val pass = Forge1165TranslatableConstructorPass(profile())
        assertEquals(2, pass.analyze(temp).acceptedMatches.size)
        assertEquals(before, Files.readString(p))
        assertEquals(2, pass.apply(temp).acceptedMatches.size)
        val changed = Files.readString(p)
        assertTrue("new $target(key() + \".shown\").getKey()" in changed)
        assertTrue("new $target(\"missing\", \"雪\", \"prefix\" + \"suffix\").getString()" in changed)
    }

    @Test fun nullKeyAndVarargArrayPreventEveryWrite() {
        val p = source("""
            String safe(){ return new TranslationTextComponent("ok").getKey(); }
            String bad1(){ return new TranslationTextComponent((String)null).getKey(); }
            String bad2(){ return new TranslationTextComponent("x",(Object[])null).getKey(); }
        """)
        val before = Files.readString(p)
        val out = Forge1165TranslatableConstructorPass(profile()).apply(temp)
        assertEquals(3, out.refusals.size)
        assertEquals(0, out.acceptedMatches.size)
        assertEquals(before, Files.readString(p))
    }

    @Test fun openTextAndOverloadRefuseWithoutModification() {
        val p = source("""
            public TranslationTextComponent open(){ return new TranslationTextComponent("keep"); }
            String accept(Object x){ return "one"; }
            String accept(TranslationTextComponent x){ return "different"; }
            String overload(){ return accept(new TranslationTextComponent("keep")); }
        """)
        val before = Files.readString(p)
        val out = Forge1165TranslatableConstructorPass(profile()).apply(temp)
        assertEquals(2, out.refusals.size)
        assertEquals(0, out.acceptedMatches.size)
        assertEquals(before, Files.readString(p))
    }

    @Test fun authenticButWrongSdkRoleIsRejected() {
        val p = source("String k(){return new TranslationTextComponent(\"x\").getKey();}")
        val before = Files.readString(p)
        val out = Forge1165TranslatableConstructorPass(profile(swap = true)).apply(temp)
        assertEquals(1, out.errors.size)
        assertEquals(before, Files.readString(p))
    }
}
