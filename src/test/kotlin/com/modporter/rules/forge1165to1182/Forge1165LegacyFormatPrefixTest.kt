package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LegacyFormatPrefixTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.text.TextFormatting"
    private val target = "net.minecraft.ChatFormatting"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target").map {
            System.getProperty("modporter.forgeLegacyPrefix.$it")
        }
        assumeTrue(configured.all { it != null }, "Native legacy-format SDKs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0]) else paths
        Files.writeString(marker, (listOf(Forge1165LegacyFormatPrefixPass.profile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun qualifiedNativeConstantsRebindOnBothStringOperands() {
        val p=source("""
            String p(String label){return TextFormatting.GRAY + label + (TextFormatting.RESET);}
        """)
        val pre=Files.readString(p)
        val pass=Forge1165LegacyFormatPrefixPass(profile())
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        assertTrue("$target.GRAY + label + ($target.RESET)" in Files.readString(p))
    }

    @Test fun evaluatedStaticReceiverAndObjectUseCannotPartiallyChangeSource() {
        val p=source("""
            TextFormatting source(){throw new IllegalStateException();}
            String unsafe(){return source().GRAY + "keep evaluation";}
            Object expose(){return TextFormatting.RESET;}
            String good(){return TextFormatting.GRAY + "safe";}
        """)
        val pre=Files.readString(p)
        val r=Forge1165LegacyFormatPrefixPass(profile()).apply(temp)
        assertEquals(3,r.refusals.size)
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun literalPrefixIsNeverReplacedWithAnExplicitStyleContract() {
        val p=source("""
            Object newStyle(){return net.minecraft.util.text.Style.EMPTY.applyFormatting(TextFormatting.GRAY);}
        """)
        val pre=Files.readString(p)
        assertEquals(1,Forge1165LegacyFormatPrefixPass(profile()).apply(temp).refusals.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun wrongAuthenticSdkRoleDoesNotAuthorizeWrites() {
        val p=source("String k(){return TextFormatting.GRAY+\"x\";}")
        val pre=Files.readString(p)
        assertEquals(1,Forge1165LegacyFormatPrefixPass(profile(swap=true)).apply(temp).errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
