package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeIndirectSourceTest {
    @TempDir lateinit var root: Path

    @Test fun `native indirect owner is moved only at proved metadata sites`() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeIndirectSourcePass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val pass=Forge1122NativeIndirectSourcePass(old,target,null)
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        val original="""
            import net.minecraft.util.EntityDamageSourceIndirect;
            import net.minecraft.util.DamageSource;
            import net.minecraft.entity.Entity;
            class Probe {
              boolean f(Entity a, Entity b) {
                DamageSource source=new EntityDamageSourceIndirect("mob",a,b).setProjectile();
                return source.getTrueSource()==b && source.getImmediateSource()==a && source.isProjectile();
              }
            }
        """.trimIndent()
        Files.writeString(file,original)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(original,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("new IndirectEntityDamageSource" in Files.readString(file))
        val bad=original.replace("return source.getTrueSource", "java.util.Collections.singletonList(source);return source.getTrueSource")
        Files.writeString(file,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(file))
    }
}
