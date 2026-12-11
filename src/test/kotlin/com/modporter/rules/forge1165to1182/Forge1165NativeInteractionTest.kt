package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeInteractionTest {
    @TempDir lateinit var tmp: Path

    private fun apply(source: String): Pair<com.modporter.core.pipeline.PassResult,String> {
        val pins = listOf("old","target","tsrg","moj")
            .map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it != null },"Provide independently pinned Forge native SDK and mappings")
        val file = Files.createDirectories(tmp.resolve("src/main/java")).resolve("Use.java")
        Files.writeString(file,source)
        val marker = Files.writeString(tmp.resolve("interaction.marker"),
            (listOf(Forge1165NativeNamespacePass.interactionProfile)+pins).joinToString("\n",postfix="\n"))
        val pass = requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectInteraction=true))
        val result=pass.apply(tmp)
        return result to Files.readString(file)
    }

    @Test fun exactPayloadAndSwingConsumersKeepTypeAndArgumentEvaluation() {
        val input = """
            import net.minecraft.util.ActionResult;
            import net.minecraft.util.ActionResultType;
            public class Use {
                static int count;
                static String payload() { ++count; return "held"; }
                static boolean client() { ++count; return true; }
                public String choose(){ return ActionResult.func_233538_a_(payload(), client()). /* payload */ getResult(); }
                public boolean swing(){ return ActionResultType.func_233537_a_(client()).isSuccess(); }
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.errorCount,r.toString())
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(2,r.ruleOutcomes().single { it.ruleId==Forge1165NativeNamespacePass.interactionProfile }.accepted)
        assertTrue("net.minecraft.world.InteractionResultHolder.sidedSuccess(payload(), client()). /* payload */ getObject()" in out,out)
        assertTrue("net.minecraft.world.InteractionResult.sidedSuccess(client()).shouldSwing()" in out,out)
        assertFalse("import net.minecraft.util.ActionResult" in out,out)
    }

    @Test fun publicNakedFactoryAndExternalHolderDoNotChangeSource() {
        val input = """
            import net.minecraft.util.ActionResult;
            public class Use {
                public ActionResult<String> nakedFactory(boolean side){ return ActionResult.func_233538_a_("held", side); }
                public Object payload(ActionResult<String> r){ return r.getResult(); }
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount,r.toString())
        assertTrue(r.errors.isEmpty(),r.toString())
        assertEquals(2,r.refusals.size,r.toString())
        assertEquals(input,out)
    }

    @Test fun consumeMappingIsExplicitlyNotTheSupportedSwingConsumer() {
        val input = """
            import net.minecraft.util.ActionResultType;
            public class Use {
                boolean close(boolean side){ return ActionResultType.func_233537_a_(side).isSuccess(); }
                boolean unknown(ActionResultType x){ return x.isSuccessOrConsume(); }
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount,r.toString())
        assertTrue(r.errors.isEmpty(),r.toString())
        assertEquals(2,r.refusals.size,r.toString())
        assertEquals(input,out)
    }

    @Test fun unrelatedSameNamedFactoryDoesNotBecomeNative() {
        val input = """
            public class Use {
                static class ActionResult {
                    static ActionResult func_233538_a_(Object value,boolean side){ return new ActionResult(); }
                    Object getResult(){ return new Object(); }
                }
                Object value(boolean side){ return ActionResult.func_233538_a_(null, side).getResult(); }
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount,r.toString())
        assertTrue(r.errors.isEmpty(),r.toString())
        assertTrue(r.refusals.isEmpty(),r.toString())
        assertEquals(input,out)
    }
}
