package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedCommandCallbackBridgePassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesPublicOldOperationsAndDoNotInventPermissions() {
        val before=sample()
        val f=source(before)
        val pass=pass()
        val dry=pass.analyze(root())
        assertEquals(3,dry.acceptedMatches.size,dry.toString())
        assertEquals(before,Files.readString(f))
        val result=pass.apply(root())
        assertEquals(3,result.acceptedMatches.size,result.toString())
        val gen=Files.readString(f)
        assertTrue(gen.contains("public String getCommandName() {return \"original\";}"))
        assertTrue(gen.contains("public void processCommand(ICommandSender sender, String[] args){ calls++; }"))
        assertTrue(gen.contains("this.processCommand(modPorterArg0, modPorterArg1);"))
        assertFalse(gen.contains("checkPermission("))
        assertEquals(0,pass.apply(root()).changeCount)
    }

    @Test fun relaysOriginalPermissionAndAliasInsteadOfAddingDefault() {
        val before=sample("""
            @Override public boolean canCommandSenderUseCommand(ICommandSender sender){ return sender.getName().equals("permit"); }
            @Override public java.util.List<String> getCommandAliases(){ return java.util.Collections.singletonList("known"); }
        """)
        val f=source(before)
        val r=pass().apply(root())
        assertEquals(5,r.acceptedMatches.size,r.toString())
        val g=Files.readString(f)
        assertTrue(g.contains("return this.canCommandSenderUseCommand(modPorterArg0);"))
        assertTrue(g.contains("return this.getCommandAliases();"))
        assertTrue(g.contains("return sender.getName().equals(\"permit\");"))
    }

    @Test fun refusesCompetingMethodsAndUnqualifiedCustomTabs() {
        for ((body,reason) in listOf(
            "public String getName(){return \"unrelated\";}" to "Competing modern command",
            "public java.util.List<String> addTabCompletionOptions(ICommandSender e,String[] a,net.minecraft.util.BlockPos at){ return java.util.Collections.singletonList(\"keep\"); }" to "tab completion"
        )) {
            val before=sample(body)
            val f=source(before)
            val r=pass().apply(root())
            assertTrue(r.refusals.any { reason in it.reason },r.toString())
            assertEquals(before,Files.readString(f))
        }
    }

    @Test fun refusesAnOpenHierarchyWithAnUnbridgedOldDenial() {
        val before=sample(open=true)
        val f=source(before)
        val g=f.resolveSibling("Child.java")
        val derived="package testcases; class Child extends Cmd { @Override public boolean canCommandSenderUseCommand(net.minecraft.command.ICommandSender s){return false;} }"
        Files.writeString(g,derived)
        val r=pass().apply(root())
        assertTrue(r.refusals.any { "open authorization inheritance" in it.reason },r.toString())
        assertEquals(before,Files.readString(f))
        assertEquals(derived,Files.readString(g))
    }

    @Test fun refusesAFinalCommandWithAnAlreadyDeclaredModernPermissionSlot() {
        val before=sample("""
            @Override public boolean canCommandSenderUseCommand(ICommandSender s){return false;}
            public boolean checkPermission(net.minecraft.server.MinecraftServer server,ICommandSender s){return true;}
        """)
        val f=source(before)
        val r=pass().apply(root())
        assertTrue(r.refusals.any { "Competing modern command callback" in it.reason },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun privateConstructorDoesNotAdmitATypeThatIsNotFinal() {
        val before=sample("private Cmd() {}",open=true)
        val f=source(before)
        val r=pass().apply(root())
        assertTrue(r.refusals.any { "open authorization inheritance" in it.reason },r.toString())
        assertEquals(before,Files.readString(f))
    }

    private fun sample(extra:String="",open:Boolean=false)="""
        package testcases;
        import net.minecraft.command.CommandBase;
        import net.minecraft.command.ICommandSender;
        public ${if(open) "" else "final "}class Cmd extends CommandBase {
          int calls=0;
          @Override public String getCommandName() {return "original";}
          @Override public String getCommandUsage(ICommandSender sender){return "original.usage";}
          @Override public void processCommand(ICommandSender sender, String[] args){ calls++; }
          $extra
        }
    """.trimIndent()

    private fun root()=temp.resolve("project")
    private fun source(s:String)=root().resolve("src/main/java/Cmd.java").also { Files.createDirectories(it.parent); Files.writeString(it,s) }
    private fun pass(): ForgeTypedCommandCallbackBridgePass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact authoritative SDKs required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedCommandCallbackBridgePass.profile}\n$old\n$target\n")
        return ForgeTypedCommandCallbackBridgePass(selector)
    }
}
