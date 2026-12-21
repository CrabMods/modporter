package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122NativeBiomePaletteTest {
    @Test fun closedExactStaticGrassFoliageReaders() {
        val original=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val target=System.getenv(Forge1122NativeBiomePalettePass.TARGET_ENV)
        assumeTrue(original!=null&&target!=null)
        val o=Path.of(original!!)
        val n=Path.of(target!!)
        val text="""
            import net.minecraft.world.ColorizerGrass;
            import net.minecraft.world.ColorizerFoliage;
            class Palette {
                static int apply(double x,double y) {
                    return ColorizerGrass.getGrassColor(x,y)^ColorizerFoliage.getFoliageColorBasic();
                }
            }
        """.trimIndent()
        val old=NativeBiomePaletteJavacPair.inspect(o,"Palette.java",text,true)
        val buf=StringBuilder(text)
        for(e in old.edits().sortedByDescending{it.a()}) {
            assertEquals(e.before(),buf.substring(e.a(),e.b()))
            buf.replace(e.a(),e.b(),e.after())
        }
        val new=NativeBiomePaletteJavacPair.inspect(n,"Palette.java",buf.toString(),false)
        assertEquals(2,old.roles().size)
        assertEquals(old.roles(),new.roles())
        assertEquals(old.calls(),new.calls())
        assertTrue(buf.toString().contains("GrassColors.get(x,y)^FoliageColors.getDefault()"))
        for(bad in listOf(
            text.replace("return ColorizerGrass","ColorizerGrass.setGrassBiomeColorizer(null); return ColorizerGrass"),
            text.replace("class Palette {","class Palette { static java.util.function.IntSupplier r=ColorizerFoliage::getFoliageColorBasic;"),
            text.replace("return ColorizerGrass","ColorizerGrass instance=null; return instance"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeBiomePaletteJavacPair.inspect(o,"Palette.java",bad,true)
            }
        }
    }
}
