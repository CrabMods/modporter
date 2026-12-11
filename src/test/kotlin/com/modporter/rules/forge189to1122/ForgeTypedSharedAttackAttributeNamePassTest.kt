package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedSharedAttackAttributeNamePassTest {
    @TempDir lateinit var temp: Path

    @Test fun acceptsExactNativeFieldAndMethodWithSimpleAndFullyQualifiedOwners() {
        val pass=profile()
        for ((label,owner) in mapOf("simple" to "SharedMonsterAttributes",
            "qualified" to "net.minecraft.entity.SharedMonsterAttributes")) {
            val project=temp.resolve(label)
            val pre=program("String query(){return $owner.attackDamage.getAttributeUnlocalizedName();}")
            val file=put(project,"src/main/java/Host.java",pre)
            assertEquals(1,pass.analyze(project).acceptedMatches.size)
            assertEquals(pre,Files.readString(file))
            val output=pass.apply(project)
            assertEquals(1,output.acceptedMatches.size,output.toString())
            val expected=pre.replace(".attackDamage.getAttributeUnlocalizedName()",".ATTACK_DAMAGE.getName()")
            assertEquals(expected,Files.readString(file))
            assertEquals(0,pass.apply(project).changeCount)
            assertEquals(expected,Files.readString(file))
        }
    }

    @Test fun refusesEvaluationBearingQualifiersAndMethodReferences() {
        val pass=profile()
        val cases=listOf(
            "SharedMonsterAttributes once(){return null;} String query(){return once().attackDamage.getAttributeUnlocalizedName();}" to "value-bearing static qualifier",
            "java.util.function.Supplier<String> query(){return SharedMonsterAttributes.attackDamage::getAttributeUnlocalizedName;}" to "method reference"
        )
        cases.forEachIndexed { index,(body,reason) ->
            val project=temp.resolve("unsafe-$index")
            val pre=program(body)
            val file=put(project,"src/main/java/Host.java",pre)
            val report=pass.apply(project)
            assertEquals(0,report.changeCount)
            assertTrue(report.refusals.any { reason in it.reason },report.toString())
            assertEquals(pre,Files.readString(file))
        }
    }

    @Test fun preservesACompetingUserTypeAndRefusesPartialMultifileApply() {
        val pass=profile()
        val foreign=temp.resolve("foreign")
        val text="""package vendor;
            public final class SharedMonsterAttributes {
                public static final Entry attackDamage=new Entry();
                public static final class Entry { public String getAttributeUnlocalizedName(){return "author";} }
            }
        """.trimMargin()
        val use=program("String query(){return vendor.SharedMonsterAttributes.attackDamage.getAttributeUnlocalizedName();}")
        val shadow=put(foreign,"src/main/java/SharedMonsterAttributes.java",text)
        val user=put(foreign,"src/main/java/Host.java",use)
        assertEquals(0,pass.apply(foreign).changeCount)
        assertEquals(text,Files.readString(shadow))
        assertEquals(use,Files.readString(user))
        val native=temp.resolve("cohort")
        val pre=program("String query(){return SharedMonsterAttributes.attackDamage.getAttributeUnlocalizedName();}")
        val another=pre.replace("class Host", "class Another")
        val a=put(native,"src/main/java/Host.java",pre)
        val b=put(native,"src/main/java/Another.java",another)
        val refusal=pass.apply(native)
        assertTrue(refusal.errors.any { "at most one guarded Java unit" in it },refusal.toString())
        assertEquals(pre,Files.readString(a))
        assertEquals(another,Files.readString(b))
    }

    private fun profile():ForgeTypedSharedAttackAttributeNamePass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"the exact Forge compilers are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedSharedAttackAttributeNamePass.profile}\n$old\n$target\n")
        return ForgeTypedSharedAttackAttributeNamePass(selector)
    }

    private fun program(body:String)="""
        package verify;
        import net.minecraft.entity.SharedMonsterAttributes;
        final class Host {
            $body
        }
    """.trimIndent()
    private fun put(project:Path,path:String,before:String):Path=project.resolve(path).also {
        Files.createDirectories(it.parent); Files.writeString(it,before)
    }
}
