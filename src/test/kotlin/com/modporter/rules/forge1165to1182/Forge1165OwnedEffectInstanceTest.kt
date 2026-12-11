package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedEffectInstanceTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.ownedEffectInstance."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedEffectInstancePass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedEffectInstancePass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedEffectInstancePass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.potion.EffectInstance; import net.minecraft.potion.Effects; class W { "+code+" }")
    }
    @Test fun mcpEffectFlagsAndSameRoleUpdateKeepTheirDescriptors() {
        val f=source("boolean f(){EffectInstance e=new EffectInstance(Effects.SLOWNESS,120,3,false,false); boolean yes=e.combine(new EffectInstance(Effects.SLOWNESS,150)); return yes&&e.isShowIcon();}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("MobEffects.MOVEMENT_SLOWDOWN" in after && ".update(" in after && ".showIcon()" in after)
    }
    @Test fun officialFlagsAndDurationDoNotDependOnMcpSpelling() {
        val f=source("int f(){EffectInstance e=new EffectInstance(Effects.POISON,80);return e.getDuration();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.effect.MobEffects.POISON,80" in Files.readString(f))
    }
    @Test fun entityApplicationAndCrossEffectUpdateStayReadOnly() {
        val f=source("boolean f(net.minecraft.entity.LivingEntity living){EffectInstance e=new EffectInstance(Effects.POISON,80); living.addPotionEffect(e); return e.combine(new EffectInstance(Effects.BLINDNESS,100));}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inverseSdkRolesCannotWrite() {
        val f=source("int f(){EffectInstance e=new EffectInstance(Effects.POISON,80);return e.getDuration();}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
