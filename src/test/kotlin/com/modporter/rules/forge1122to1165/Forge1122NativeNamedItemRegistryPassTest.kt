package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeNamedItemRegistryPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeNamedBlockRegistryPass.ITEM_TARGET_ENV)
    private val header="import net.minecraft.item.Item;\nimport net.minecraft.block.Block;\nclass Carrier {"
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw=header+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun sharesTypedOwnerMatcherButSeparatesTheTwoRegistryRoles() {
        assumeTrue(source!=null&&target!=null)
        val (file,raw)=write("Item i(){return Item.getByNameOrId(\"minecraft:air\");} Block b(){return Block.getBlockFromName(\"minecraft:air\");}")
        val pass=Forge1122NativeNamedBlockRegistryPass(source,target,null,target)
        assertTrue(Forge1122NativeNamedBlockRegistryPass(source,null,null,target).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeNamedBlockRegistryPass(source,target,null,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("ITEMS.containsKey(key)"))
        assertTrue(after.contains("BLOCKS.containsKey(key)"))
        assertTrue(after.contains("modporter\$lookupNamedItem(\"minecraft:air\")"))
        assertTrue(after.contains("modporter\$lookupNamedBlock(\"minecraft:air\")"))
    }
    @Test fun numericReflectionAndSingleRoleMixedFilesAreHeld() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeNamedBlockRegistryPass(source,null,null,target)
        for(body in listOf(
            "Item f(String s){return Item.getByNameOrId(s);}",
            "Item f(){return Item.getByNameOrId(\"280\");}",
            "Class<?> ex(){return Item.class;} Item x(){return Item.getByNameOrId(\"minecraft:air\");}",
            "Item x() throws Exception {Class.forName(\"net.minecraft.item.\"+\"Item\").getMethod(\"someName\");return Item.getByNameOrId(\"minecraft:air\");}",
            "Item f(){return Item.getByNameOrId(\"minecraft:air\");} Block b(){return Block.getBlockFromName(\"minecraft:stone\");}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun oneCharacterNamespaceIsHeldInBothRolesButTwoCharactersAreNot() {
        assumeTrue(source!=null&&target!=null)
        val mixed=Forge1122NativeNamedBlockRegistryPass(source,target,null,target)
        for(prefix in listOf("a","7","-","_",".")) {
            for(body in listOf(
                "Item f(){return Item.getByNameOrId(\"$prefix:stick\");}",
                "Block f(){return Block.getBlockFromName(\"$prefix:stone\");}",
                "Block f(){return Block.getBlockFromName(\"$prefix:stone\");} Item i(){return Item.getByNameOrId(\"ab:stick\");}"
            )) {
                val (f,raw)=write(body)
                assertTrue(mixed.analyze(root).changes.isEmpty())
                assertTrue(mixed.apply(root).changes.isEmpty())
                assertEquals(raw,Files.readString(f))
            }
        }
        val (both,raw)=write("Item i(){return Item.getByNameOrId(\"ab:stick\");} Block b(){return Block.getBlockFromName(\"ab:stone\");}")
        assertEquals(1,mixed.analyze(root).changes.size)
        assertEquals(raw,Files.readString(both))
        assertEquals(1,mixed.apply(root).changes.size)
        assertTrue(Files.readString(both).contains("modporter\$lookupNamedBlock(\"ab:stone\")"))
        assertTrue(Files.readString(both).contains("modporter\$lookupNamedItem(\"ab:stick\")"))
    }
    @Test fun wrongAndAbsentItemAbiKeepBytes() {
        val (f,raw)=write("Item f(){return Item.getByNameOrId(\"minecraft:apple\");}")
        assertTrue(Forge1122NativeNamedBlockRegistryPass(source,null,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeNamedBlockRegistryPass(source,null,null,source).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
