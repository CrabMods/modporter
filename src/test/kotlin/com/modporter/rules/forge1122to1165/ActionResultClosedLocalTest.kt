package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ActionResultClosedLocalTest {
    private val original="""
        import net.minecraft.util.ActionResult;
        import net.minecraft.util.EnumActionResult;
        public final class Probe {
            static String payload() { return "native"; }
            static ActionResult<CharSequence> run(boolean f) {
                EnumActionResult state=EnumActionResult.SUCCESS;
                if(f) state=EnumActionResult.PASS;
                return ActionResult.newResult(state,payload());
            }
        }
    """.trimIndent()
    private fun converted(s:String)=s.replace("EnumActionResult","ActionResultType")
        .replace("ActionResult.newResult","new ActionResult<>")
    private fun plan(s:String)=ActionResultFactoryTokenPlan.forDirectReturns(
        JavaParser().parse(s).result.orElseThrow(),{true},{true})
    private fun escaping(s:String)=s.replace("return ActionResult.newResult",
        "java.util.Objects.requireNonNull(state); return ActionResult.newResult")
    private fun ordinal(s:String)=s.replace("return ActionResult.newResult",
        "int leak=state.ordinal(); return ActionResult.newResult")
    private fun field(s:String)=s.replace("EnumActionResult state=EnumActionResult.SUCCESS;","")
        .replace("static String payload()","static EnumActionResult state=EnumActionResult.FAIL; static String payload()")

    @Test
    fun plansOnlySameLocalWithClosedOriginalReferences() {
        val planned=requireNotNull(plan(original))
        assertEquals(1,planned.calls)
        assertEquals(3,planned.edits.count {it.old=="EnumActionResult"})
        assertNull(plan(escaping(original)))
        assertNull(plan(ordinal(original)))
        assertNull(plan(field(original)))
    }

    @Test
    fun exactForgePinsResolveSameLocalAndKeepSideReadsHeld() {
        val before=System.getenv("MODPORTER_TEST_FORGE_1122_NAMED_JAR")
        val after=System.getenv("MODPORTER_TEST_FORGE_1165_NAMED_JAR")
        assumeTrue(before!=null && after!=null,"requires exact native Forge SDK test artifacts")
        val source=Path.of(requireNotNull(before)).toRealPath()
        val target=Path.of(requireNotNull(after)).toRealPath()
        ActionResultNativeAbi.provePair(source,target)
        val comparison=ActionResultJavacPair.check(source,"Probe",original,true)
        assertEquals(listOf("local:state","SUCCESS","assign","PASS"),comparison.single().states())
        assertEquals(comparison,ActionResultJavacPair.check(target,"Probe",converted(original),false))
        for (example in listOf(escaping(original),ordinal(original),field(original))) {
            assertThrows(IllegalArgumentException::class.java) { ActionResultJavacPair.check(source,"Probe",example,true) }
            assertThrows(IllegalArgumentException::class.java) { ActionResultJavacPair.check(target,"Probe",converted(example),false) }
        }
    }
}
