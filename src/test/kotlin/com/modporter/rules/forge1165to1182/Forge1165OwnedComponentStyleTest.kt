package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedComponentStyleTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.ownedComponentStyle."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedComponentStylePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedComponentStylePass.profile,old,target,sdk("oldBrig"),sdk("targetBrig"),sdk("oldGson"),sdk("targetGson"),"").joinToString("\n"))
        return Forge1165OwnedComponentStylePass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.text.StringTextComponent; import net.minecraft.util.text.TranslationTextComponent; import net.minecraft.util.text.ITextComponent; import net.minecraft.util.text.TextFormatting; class W { "+code+" }")
        return f
    }

    @Test fun keepsSequentialFormattingDistinctFromVarargFormatting() {
        val f=source("""boolean a(){return new StringTextComponent("a").mergeStyle(TextFormatting.RESET).mergeStyle(TextFormatting.BOLD).getStyle().getBold();}
          boolean b(){return new StringTextComponent("a").mergeStyle(TextFormatting.RESET,TextFormatting.BOLD).getStyle().getBold();}""")
        val before=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue(".withStyle(net.minecraft.ChatFormatting.RESET).withStyle(net.minecraft.ChatFormatting.BOLD)" in Files.readString(f))
        assertTrue(".withStyle(net.minecraft.ChatFormatting.RESET,net.minecraft.ChatFormatting.BOLD)" in Files.readString(f))
    }

    @Test fun matchesNativeSerializationOfAnOwnedChildRatherThanLocalizing() {
        val f=source("""String f(){return ITextComponent.Serializer.toJson(new TranslationTextComponent("build.tooHigh",12)
          .withStyle(TextFormatting.GRAY).append(new StringTextComponent("tail").withStyle(TextFormatting.ITALIC)));}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.network.chat.Component.Serializer.toJson(new net.minecraft.network.chat.TranslatableComponent" in Files.readString(f))
    }

    @Test fun refusesLocaleObservationAndOpaqueStyle() {
        val f=source("""String a(){return new TranslationTextComponent("build.tooHigh",12).mergeStyle(TextFormatting.GRAY).getString();}
          boolean b(TextFormatting s){return new StringTextComponent("x").mergeStyle(s).getStyle().getBold();}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("""boolean f(){return new StringTextComponent("target").mergeStyle(TextFormatting.BOLD).getStyle().getBold();}""")
        val before=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
