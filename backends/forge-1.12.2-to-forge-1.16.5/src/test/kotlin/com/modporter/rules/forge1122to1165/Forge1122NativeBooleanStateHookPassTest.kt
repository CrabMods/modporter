package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeBooleanStateHookPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeBooleanStateHookPass.TARGET_ENV)
    private val path get()=root.resolve("src/main/java/Carrier.java")
    private val input="""
        import net.minecraft.block.Block;
        import net.minecraft.block.material.Material;
        import net.minecraft.block.state.BlockStateContainer;
        import net.minecraft.block.properties.PropertyBool;
        import net.minecraft.block.properties.IProperty;
        final class Carrier extends Block {
            private static final PropertyBool P=PropertyBool.create("passable");
            Carrier(){super(Material.ROCK);this.setDefaultState(this.blockState.getBaseState().withProperty(P,false));}
            @Override protected BlockStateContainer createBlockState(){return new BlockStateContainer(this,P);}
        }
    """.trimIndent()
    private fun install(text:String) {
        Files.createDirectories(path.parent)
        Files.writeString(path,text)
    }

    @Test fun normalVarargsAndExplicitSingletonPreservePropertyAndDefault() {
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
        for(text in listOf(input,input.replace("this,P","this,new IProperty[]{P}").replace("withProperty(P,false)","withProperty(P,true)"))){
            install(text)
            val stage=Forge1122NativeBooleanStateHookPass(old,target,null)
            assertEquals(1,stage.analyze(root).changes.size)
            assertEquals(text,Files.readString(path))
            assertEquals(1,stage.apply(root).changes.size)
            val out=Files.readString(path)
            assertTrue("fillStateContainer" in out)
            assertTrue("add(P)" in out)
            assertTrue("""BooleanProperty.create("passable")""" in out)
            assertTrue("with(P, ${if ("withProperty(P,true)" in text) "true" else "false"})" in out)
        }
    }

    @Test fun metadataExtraFieldsOpenPropertyUnexpectedMaterialAndWrongPinsStayUntouched() {
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
        val negatives=listOf(
            input.replace("private static final PropertyBool","public static final PropertyBool"),
            input.replace("final class Carrier","class Carrier"),
            input.replace("Material.ROCK","Material.GLASS"),
            input.replace("Carrier(){","private static final PropertyBool Q=PropertyBool.create(\"other\"); Carrier(){"),
            input.replace("Carrier(){","@Override public int getMetaFromState(net.minecraft.block.state.IBlockState s){return s.getValue(P)?1:0;} Carrier(){"),
            input.replace("return new BlockStateContainer(this,P);","return super.createBlockState();"),
        )
        for(text in negatives){
            install(text)
            assertTrue(Forge1122NativeBooleanStateHookPass(old,target,null).apply(root).changes.isEmpty())
            assertEquals(text,Files.readString(path))
        }
        for(pin in listOf(null,old)){
            install(input)
            assertTrue(Forge1122NativeBooleanStateHookPass(old,pin,null).apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(path))
        }
    }
}
