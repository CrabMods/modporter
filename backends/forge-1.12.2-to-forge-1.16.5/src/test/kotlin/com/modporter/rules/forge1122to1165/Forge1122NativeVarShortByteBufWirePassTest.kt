package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeVarShortByteBufWirePassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeLegacyUtf8WirePass.TARGET_ENV)
    private val runtime=System.getenv(Forge1122NativeLegacyUtf8WirePass.RUNTIME_ENV)
    private val oldNetty=System.getenv(Forge1122NativeLegacyUtf8WirePass.OLD_NETTY_ENV)
    private val newNetty=System.getenv(Forge1122NativeLegacyUtf8WirePass.TARGET_NETTY_ENV)
    private fun inputs(){assumeTrue(source!=null&&target!=null&&runtime!=null&&oldNetty!=null&&newNetty!=null)}
    private fun pass()=Forge1122NativeLegacyUtf8WirePass(source,target,null,runtime,oldNetty,newNetty,"1.2.0")
    private val original="""
        package fixture;
        import io.netty.buffer.ByteBuf;
        import net.minecraftforge.fml.common.network.ByteBufUtils;
        public class Probe {
         public String value;
         public int cap=4, n=16384, shortValue;
         public void write(ByteBuf buf) { ByteBufUtils.writeUTF8String(buf, value); ByteBufUtils.writeVarInt(buf,n,cap); ByteBufUtils.writeVarShort(buf,shortValue); }
         public void read(ByteBuf buf) { this.value=ByteBufUtils.readUTF8String(buf); this.n=ByteBufUtils.readVarInt(buf,cap); this.shortValue=ByteBufUtils.readVarShort(buf); }
        }
    """.trimIndent()
    private fun put(dir:Path,raw:String,declare:Boolean=true):Path {
        val file=dir.resolve("src/main/java/fixture/Probe.java")
        Files.createDirectories(file.parent);Files.writeString(file,raw)
        if(declare){
            val manifest=dir.resolve("src/main/resources/META-INF/mods.toml")
            Files.createDirectories(manifest.parent)
            Files.writeString(manifest,"""
                modLoader="javafml"
                loaderVersion="[36,37)"
                license="MIT"
                [[mods]]
                modId="wire_fixture"
                version="1.0.0"
                [[dependencies.wire_fixture]]
                modId="modporter_legacy1122_wire"
                mandatory=true
                versionRange="[1.2.0]"
                ordering="AFTER"
                side="BOTH"
            """.trimIndent())
            Files.writeString(dir.resolve("build.gradle"),"""
                apply plugin: 'net.minecraftforge.gradle.forge'
                minecraft {version = "1.12.2-14.23.5.2859"}
                dependencies {compileOnly files(System.getenv("MODPORTER_FORGE1122_LEGACY_UTF8_SHARED_ABI"))}
            """.trimIndent())
        }
        return file
    }

    @Test fun `mixed VarShort bounded int and UTF8 keeps public ByteBuf signatures and primitive arguments`() {
        inputs();val file=put(tmp,original)
        val dry=pass().analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString());assertEquals(original,Files.readString(file))
        val result=pass().apply(tmp)
        assertEquals(1,result.changes.size,result.toString())
        assertEquals(original.replace(NativeLegacyUtf8WireJavacPair.OLD,NativeLegacyUtf8WireJavacPair.NEW)
            .replace("ByteBufUtils","LegacyUtf8"),Files.readString(file))
    }

    @Test fun `mixed old helper virtual qualifier and absent shared runtime intent do not write`() {
        inputs();val cases=listOf(original.replace("ByteBufUtils.readVarShort(buf)","((ByteBufUtils)null).readVarShort(buf)"),
            original.replace("this.value=ByteBufUtils","int z=ByteBufUtils.varIntByteCount(1);this.value=ByteBufUtils"),
            original.replace("public String value;","public String value; java.util.function.ToIntFunction<ByteBuf> f=ByteBufUtils::readVarShort;"),
            original.replace("public String value;", "public String value; String reflective=\"readVarShort\";"))
        cases.forEachIndexed { i,raw ->
            val dir=Files.createDirectory(tmp.resolve("negative"+i));val file=put(dir,raw)
            val denied=pass().apply(dir)
            assertTrue(denied.changes.isEmpty(),denied.toString());assertTrue(denied.errors.isEmpty(),denied.toString())
            assertEquals(raw,Files.readString(file))
        }
        val dir=Files.createDirectory(tmp.resolve("no-dep"));val file=put(dir,original,false)
        assertTrue(pass().apply(dir).changes.isEmpty());assertEquals(original,Files.readString(file))
    }

    @Test fun `incorrect helper pin and unset profile do not change bytes`() {
        inputs();val file=put(tmp,original)
        assertTrue(Forge1122NativeLegacyUtf8WirePass(source,target,null,runtime,oldNetty,newNetty,"1.0.0").apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeLegacyUtf8WirePass(source,null,null,runtime,oldNetty,newNetty).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeLegacyUtf8WirePass(source,target,null,source,oldNetty,newNetty).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
