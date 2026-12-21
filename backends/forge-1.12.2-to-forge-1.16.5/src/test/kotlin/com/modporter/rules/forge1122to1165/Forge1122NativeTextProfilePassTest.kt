package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeTextProfilePassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativeTextProfilePass.TARGET_ENV)
    private val oldAuth = System.getenv(Forge1122NativeTextProfilePass.OLD_AUTH_ENV)
    private val targetAuth = System.getenv(Forge1122NativeTextProfilePass.TARGET_AUTH_ENV)
    private val guava = System.getenv(Forge1122NativeTextProfilePass.GUAVA_ENV)
    private val header = "import net.minecraft.nbt.NBTUtil; import net.minecraft.nbt.NBTTagCompound; import com.mojang.authlib.GameProfile;\n"
    private val exact = header + "class Carrier { GameProfile f(GameProfile p) { return NBTUtil.readGameProfileFromNBT(NBTUtil.writeGameProfile(new NBTTagCompound(),p)); } }"

    private fun pins() = assumeTrue(listOf(old, target, oldAuth, targetAuth, guava).all { it != null })
    private fun put(raw: String): Path {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,raw)
    }

    @Test fun freshPairUsesTextIdAndNativePropertySemantics() {
        pins()
        val file=put(exact)
        val pass=Forge1122NativeTextProfilePass(old,target,null,oldAuth,targetAuth,guava)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(exact,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(file)
        assertTrue(text.contains("tag.putString(\"Id\", value.getId().toString());"))
        assertTrue(text.contains("source.contains(\"Id\", 8)"))
        assertTrue(text.contains("profile.getProperties().put(key, new com.mojang.authlib.properties.Property"))
        assertFalse(text.contains("putUniqueId"))
    }

    @Test fun borrowedCompoundUnpairedWriterAndWrongRolesCannotWrite() {
        pins()
        val pass=Forge1122NativeTextProfilePass(old,target,null,oldAuth,targetAuth,guava)
        for (shape in listOf(
            "class Carrier {GameProfile f(NBTTagCompound p){return NBTUtil.readGameProfileFromNBT(p);}}",
            "class Carrier {Object f(GameProfile p){return NBTUtil.writeGameProfile(new NBTTagCompound(),p);}}",
            "class Carrier {GameProfile f(GameProfile p){NBTTagCompound a=new NBTTagCompound();NBTUtil.writeGameProfile(a,p);return NBTUtil.readGameProfileFromNBT(new NBTTagCompound());}}"
        )) {
            val raw=header+shape
            val file=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(file))
        }
        val file=put(exact)
        assertTrue(Forge1122NativeTextProfilePass(old,target,null,oldAuth,oldAuth,guava).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeTextProfilePass(old,target,null,oldAuth,targetAuth,null).apply(root).changes.isEmpty())
        assertEquals(exact,Files.readString(file))
    }

    @Test fun noOptInIsInert() {
        val file=put(exact)
        assertTrue(Forge1122NativeTextProfilePass(null,null,null,null,null,null).apply(root).changes.isEmpty())
        assertEquals(exact,Files.readString(file))
    }
}
