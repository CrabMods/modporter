package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FoodEffectSupplierTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.item.Food; import net.minecraft.potion.EffectInstance; import net.minecraft.potion.Effects; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.foodSupplier.mcp" else "modporter.foodSupplier.source")
        val target=System.getProperty("modporter.foodSupplier.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165FoodBuilderPass.supplierProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165FoodBuilderPass(marker,supplierMode=true).apply(project)
    }

    private val body="""int build(){return new Food.Builder().nutrition(5)
        .effect(()->new EffectInstance(Effects.REGENERATION,400,1),0.3F)
        .effect(()->new EffectInstance(Effects.ABSORPTION,2400,3),-0.0F)
        .build().getEffects().size();}"""

    @Test fun nativeSupplierModePreservesBothLambdasAndTheirOrder() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".nutrition(", ".hunger("),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        val out=Files.readString(a)
        assertEquals(out,Files.readString(b))
        assertTrue(out.indexOf("MobEffects.REGENERATION") in 0 until out.indexOf("MobEffects.ABSORPTION"))
        assertTrue(out.contains(".effect(()->new net.minecraft.world.effect.MobEffectInstance("))
        assertTrue(out.contains(",-0.0F)"))
    }

    @Test fun eagerAndUnprovenEffectOriginsDoNotWrite() {
        for((name,s) in mapOf("eager" to body.replace("()->",""),
            "unknown" to body.replace("Effects.ABSORPTION","Effects.HUNGER"),
            "bad-probability" to body.replace("0.3F","Float.NaN"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun exposingTheSupplierResultsIsNotAdmitted() {
        val text=body.replace("int build()","Object build()").replace(".getEffects().size()",".getEffects()")
        val (f,r)=run("escape",text)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(source(text),Files.readString(f))
    }

    @Test fun inverseSdkAuthorityDoesNotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
