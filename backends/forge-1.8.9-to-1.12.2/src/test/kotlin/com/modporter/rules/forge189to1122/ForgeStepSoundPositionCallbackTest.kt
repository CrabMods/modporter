package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeStepSoundPositionCallbackTest {
    @TempDir lateinit var dir: Path
    private val stock = """
        package sample;
        import net.minecraft.entity.Entity;
        import net.minecraft.block.Block;
        import net.minecraft.util.BlockPos;
        abstract class Observer extends Entity {
            @Override protected void playStepSound(BlockPos at, Block material) {
                this.playSound("authored.step.string", .15F, 1.0F);
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun onlyOldPositionImportChangesWithOriginalSoundBody() {
       val f=Files.writeString(dir.resolve("Observer.java"),stock)
       val p=ForgeStepSoundPositionCallbackPass()
       assertEquals(1,p.analyze(dir).changes.size)
       assertEquals(stock,Files.readString(f))
       assertEquals(1,p.apply(dir).changes.size)
       assertEquals(stock.replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos"), Files.readString(f))
       assertTrue(p.apply(dir).changes.isEmpty())
    }

    @Test fun bindsUniqueAuthoredSubclassOfKnownNativeEntity() {
       Files.writeString(dir.resolve("Parent.java"), "package sample; import net.minecraft.entity.EntityCreature; abstract class Parent extends EntityCreature {}")
       val text=stock.replace("import net.minecraft.entity.Entity;\r\n","").replace("extends Entity","extends Parent")
       val f=Files.writeString(dir.resolve("Observer.java"),text)
       assertEquals(1,ForgeStepSoundPositionCallbackPass().apply(dir).changes.size)
       assertTrue(Files.readString(f).contains("util.math.BlockPos"))
    }

    @Test fun unknownReceiverObservedPositionAndShadowStayUnchanged() {
        val p=ForgeStepSoundPositionCallbackPass()
        for (input in listOf(stock.replace("net.minecraft.entity.Entity","foreign.Entity"),
             stock.replace("this.playSound(", "int y = at.getY(); this.playSound("),
             stock.replace("abstract class Observer", "class BlockPos {} abstract class Observer"))) {
            val f=Files.writeString(dir.resolve("Observer.java"),input)
            assertTrue(p.apply(dir).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }

    @Test fun nativeOverrideNeedNotCarrySourceAnnotation() {
        val text=stock.replace("@Override protected", "protected")
        val f=Files.writeString(dir.resolve("Observer.java"),text)
        assertEquals(1,ForgeStepSoundPositionCallbackPass().apply(dir).changes.size)
        assertEquals(text.replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos"),Files.readString(f))
    }

    @Test fun secondPositionUseAndExplicitDispatchAreHeld() {
        val p=ForgeStepSoundPositionCallbackPass()
        for (input in listOf(stock.replace("this.playSound(", "BlockPos again = at; this.playSound("),
             stock.replace("this.playSound(", "super.playStepSound(at, material); this.playSound("))) {
             val f=Files.writeString(dir.resolve("Observer.java"),input)
             assertTrue(p.apply(dir).changes.isEmpty())
             assertEquals(input,Files.readString(f))
        }
    }
    @Test fun changedRegularFileAfterSnapshotIsNotOverwritten() {
        val path = Files.writeString(dir.resolve("Observer.java"), stock)
        val editor = stock.replace("authored.step.string","authored.step.strinG")
        assertTrue(editor != stock && editor.toByteArray().size == stock.toByteArray().size)
        val pass = ForgeStepSoundPositionCallbackPass { p ->
            assertEquals(path, p)
            Files.writeString(p, editor)
        }
        assertTrue(pass.analyze(dir).changes.isNotEmpty())
        val actual = pass.apply(dir)
        assertTrue(actual.changes.isEmpty() && actual.errors.isNotEmpty())
        assertTrue(actual.errors.any { it.contains("Source bytes changed since analysis") })
        assertTrue(Files.readAllBytes(path).contentEquals(editor.toByteArray()))
    }
    @Test fun replacementSymlinkAfterSnapshotIsNotFollowedOrReplaced() {
        val path = Files.writeString(dir.resolve("Observer.java"), stock)
        val outside = Files.writeString(dir.resolve("sentinel.txt"), stock)
        val pass = ForgeStepSoundPositionCallbackPass { p ->
            assertEquals(path, p)
            Files.delete(p)
            Files.createSymbolicLink(p, outside.fileName)
        }
        assertTrue(pass.analyze(dir).changes.isNotEmpty())
        val actual = pass.apply(dir)
        assertTrue(actual.changes.isEmpty() && actual.errors.isNotEmpty())
        assertTrue(Files.isSymbolicLink(path))
        assertEquals(outside.fileName, Files.readSymbolicLink(path))
        assertTrue(Files.readAllBytes(outside).contentEquals(stock.toByteArray()))
    }
}
