package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeHorizontalIndexPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeHorizontalIndexPass.TARGET_ENV)
    private val stable get()=System.getenv(Forge1122NativeHorizontalIndexPass.STABLE_ENV)
    private val source get()=root.resolve("src/main/java/Carrier.java")

    @Test fun bothExactMappingsRetainClosedSwitchAndDoNotPublishLegacyEnumValues() {
        assumeTrue(old!=null&&target!=null&&stable!=null)
        Files.createDirectories(source.parent)
        val model="""
            import net.minecraft.util.EnumFacing;
            class Carrier {
                static int selector(int packed) {
                    EnumFacing direction = EnumFacing.byHorizontalIndex(packed >> 5);
                    switch(direction) {
                        case SOUTH: return 7;
                        case NORTH: return 3;
                        default: return 5;
                    }
                }
            }
        """.trimIndent()
        for(projection in listOf(stable,null)){
            val before=if(projection==null)model.replace("byHorizontalIndex","getHorizontal") else model
            val pass=Forge1122NativeHorizontalIndexPass(old,target,projection,null)
            Files.writeString(source,before)
            assertEquals(1,pass.analyze(root).changes.size)
            assertEquals(before,Files.readString(source))
            assertEquals(1,pass.apply(root).changes.size)
            val after=Files.readString(source)
            assertTrue("net.minecraft.util.Direction.byHorizontalIndex(packed >> 5)" in after)
            assertTrue("switch(direction)" in after)
            for(rejected in listOf(
                before.replace("switch(direction)", "Object escaped=direction; switch(direction)"),
                before.replace("switch(direction)", "direction=EnumFacing.NORTH; switch(direction)"),
                before.replace("EnumFacing direction", "class net {} EnumFacing direction")
            )){
                Files.writeString(source,rejected)
                assertTrue(pass.apply(root).changes.isEmpty())
                assertEquals(rejected,Files.readString(source))
            }
        }
    }
}
