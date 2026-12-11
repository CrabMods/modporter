package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ResourceKeyTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.resourceKey."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165NativeRegistryKeyPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165NativeRegistryKeyPass.profile,old,target,"").joinToString("\n"))
        return Forge1165NativeRegistryKeyPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.RegistryKey; import net.minecraft.util.ResourceLocation; import net.minecraft.util.registry.Registry; import net.minecraftforge.registries.ForgeRegistries; class W { "+code+" }")
        return f
    }

    @Test fun preservesCanonicalSameRoleEvenIfForgeAndVanillaSpellingsDiffer() {
        val f=source("""boolean f(){return RegistryKey.getOrCreateKey(Registry.BIOME_KEY,new ResourceLocation("a:b"))==
            RegistryKey.getOrCreateKey(ForgeRegistries.Keys.BIOMES,new ResourceLocation("a","b"));}""")
        val before=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.core.Registry.BIOME_REGISTRY" in Files.readString(f))
        assertTrue("ForgeRegistries.Keys.BIOMES" in Files.readString(f))
    }

    @Test fun officialRoleComparisonPreservesRegistryTypeWithoutRuntimeRegistration() {
        val f=source("""boolean f(){return RegistryKey.create(Registry.DIMENSION_TYPE_REGISTRY,new ResourceLocation("minecraft","overworld")).isFor(Registry.DIMENSION_REGISTRY);}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue(".isFor(net.minecraft.core.Registry.DIMENSION_REGISTRY)" in Files.readString(f))
    }

    @Test fun openEqualsAndMalformedIdRefuseWithoutWrite() {
        val f=source("""boolean f(Object o){return RegistryKey.getOrCreateKey(Registry.WORLD_KEY,new ResourceLocation("minecraft:overworld")).equals(o);}
            String g(){return RegistryKey.getOrCreateKey(Registry.BIOME_KEY,new ResourceLocation("bad:A")).getLocation().toString();}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("""String f(){return RegistryKey.getOrCreateKey(Registry.BIOME_KEY,new ResourceLocation("n:x")).getLocation().toString();}""")
        val before=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
