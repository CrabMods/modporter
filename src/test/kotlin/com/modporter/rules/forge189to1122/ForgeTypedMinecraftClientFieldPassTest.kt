package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedMinecraftClientFieldPassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesAuthorHomonymsAndOldReceiverExpressions() {
        val (pass,root)=setup()
        val before="""
            package example.client;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.client.multiplayer.WorldClient;
            final class Case {
                static final class Own { WorldClient theWorld; }
                static Minecraft retain(Minecraft m) { return m; }
                static EntityPlayerSP read(Minecraft m) { return m == null ? null : m.thePlayer; }
                static WorldClient set(Minecraft m, WorldClient w) {
                    retain(m).theWorld = w;
                    return m.theWorld;
                }
                static WorldClient author(Own x) { return x.theWorld; }
            }
        """.trimIndent()
        val path=source(root,before)
        val result=pass.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(3,result.acceptedMatches.size)
        assertEquals(before.replace("m.thePlayer","m.player").replace("retain(m).theWorld","retain(m).world").replace("m.theWorld","m.world"),Files.readString(path))
        val repeat=pass.apply(root)
        assertEquals(0,repeat.errorCount,repeat.toString())
        assertEquals(0,repeat.changeCount)
    }

    @Test fun holdsSubclassWithSameDescriptorShadowWhenSdkAloneCannotCloseItsGraph() {
        val (pass,root)=setup()
        val before="""
            package example.client;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.main.GameConfiguration;
            import net.minecraft.client.entity.EntityPlayerSP;
            final class Case extends Minecraft {
                EntityPlayerSP player;
                Case(GameConfiguration c) { super(c); }
                EntityPlayerSP test() { return this.thePlayer; }
            }
        """.trimIndent()
        val path=source(root,before)
        val result=pass.apply(root)
        assertTrue(result.errors.any { "old javac attribution rejected" in it },result.toString())
        assertEquals(0,result.acceptedMatches.size)
        assertEquals(0,result.changeCount)
        assertEquals(before,Files.readString(path))
    }

    @Test fun doesNotInferBareInheritedReferenceWithoutCompleteClasspath() {
        val (pass,root)=setup()
        val before="""
            package example.client;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.main.GameConfiguration;
            import net.minecraft.client.multiplayer.WorldClient;
            final class Case extends Minecraft {
                Case(GameConfiguration c) { super(c); }
                WorldClient test() { return theWorld; }
            }
        """.trimIndent()
        val path=source(root,before)
        val result=pass.apply(root)
        assertTrue(result.errors.any { "old javac attribution rejected" in it },result.toString())
        assertEquals(0,result.changeCount)
        assertEquals(before,Files.readString(path))
    }

    @Test fun rejectsAProjectOwnedMinecraftBinaryName() {
        val (pass,root)=setup()
        val before="""
            package net.minecraft.client;
            import net.minecraft.client.entity.EntityPlayerSP;
            class Minecraft { EntityPlayerSP thePlayer; }
            class Case { static Object read(Minecraft own){return own.thePlayer;} }
        """.trimIndent()
        val path=source(root,before)
        val result=pass.apply(root)
        assertTrue(result.errors.any { "Authored stock namespace" in it },result.toString())
        assertEquals(0,result.changeCount)
        assertEquals(before,Files.readString(path))
    }

    private fun setup(): Pair<ForgeTypedMinecraftClientFieldPass,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact named client SDKs not configured")
        val input=temp.resolve("route-inputs")
        Files.writeString(input,"${ForgeTypedMinecraftClientFieldPass.profile}\n$old\n$target\n")
        return ForgeTypedMinecraftClientFieldPass(input) to temp.resolve("project").toAbsolutePath()
    }
    private fun source(root: Path,text: String)=root.resolve("src/main/java/example/client/Case.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}
