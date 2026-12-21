package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeMaterialProjectionPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeMaterialProjectionPass.TARGET_ENV)
    private fun source(body:String)="import net.minecraft.block.material.Material;\nclass Carrier { $body }\n"
    private fun write(raw:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent)
        Files.writeString(x,raw)
        return x
    }
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun stage()=Forge1122NativeMaterialProjectionPass(old,target,null)
    @Test fun exactStockMaterialIdentityWithUnchangedParameterType() {
        pins()
        val raw=source("boolean test(Material ground) { return ground==Material.GROUND || ground==Material.GRASS || Material.VINE!=null; }")
        val f=write(raw)
        assertEquals(1,stage().analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,stage().apply(root).changes.size)
        assertEquals(raw.replace("Material.GROUND","Material.EARTH").replace("Material.GRASS","Material.ORGANIC")
            .replace("Material.VINE","Material.TALL_PLANTS"),Files.readString(f))
    }
    @Test fun exactNativeOnlyScalarGetterUsesTargetName() {
        pins()
        val raw=source("boolean test() { return (Material.CLOTH).getCanBurn() && Material.GROUND.isOpaque() && Material.ROCK.getCanBurn(); }")
        val f=write(raw)
        assertEquals(1,stage().apply(root).changes.size)
        assertEquals(raw.replace("Material.CLOTH","Material.WOOL").replace("Material.GROUND","Material.EARTH")
            .replace("getCanBurn","isFlammable"),Files.readString(f))
    }
    @Test fun worldPeerEscapeOrdinalAndVirtualGetterHoldAsWholeFile() {
        pins()
        val variants=listOf(
            "Material take(){return Material.ROCK;} boolean test(){return take()==Material.GRASS;}",
            "Material value(){return Material.GRASS;}",
            "boolean test(Material x){return x.getCanBurn();}",
            "int test(){return Material.GROUND.getMobilityFlag().ordinal();}",
            "boolean test(Material x){return x==Material.GRASS;} Material escape(){return Material.VINE;}",
            "boolean test(Material x){return null==x.GRASS;}",
        )
        for(v in variants){
            val raw=source(v); val f=write(raw)
            assertTrue(stage().apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
}
