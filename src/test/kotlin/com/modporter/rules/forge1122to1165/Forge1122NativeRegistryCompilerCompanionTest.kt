package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeRegistryCompilerCompanionTest {
    @TempDir lateinit var tmp: Path

    @Test fun sameInlineConstantAndPureHelperPassButDynamicAndReflectiveUsesHold() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeEventInjectedRegistryPass.TARGET_ENV)
        val bus=System.getenv(Forge1122NativeEventAnnotationPass.EVENTBUS_ABI_ENV)
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank()&&!bus.isNullOrBlank())

        val work=Files.createDirectory(tmp.resolve("project"))
        val dir=Files.createDirectories(work.resolve("src/main/java/example"))
        val helper=dir.resolve("Initial.java")
        val pure="package example; public class Initial { public static <T> T nil(){ return null; } }"
        val companionClass=tmp.resolve("Identity.java")
        Files.writeString(companionClass,"package example; public class Identity { public static final String NAME=\"scope_test\"; }")
        val classes=Files.createDirectory(tmp.resolve("producer"))
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"--release","8","-proc:none","-d",classes.toString(),companionClass.toString()))
        val archive=tmp.resolve("producer.jar")
        JarOutputStream(Files.newOutputStream(archive)).use {
            it.putNextEntry(JarEntry("example/Identity.class"))
            it.write(Files.readAllBytes(classes.resolve("example/Identity.class")))
            it.closeEntry()
        }
        val hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)))
        val manifest=tmp.resolve("constants.tsv")
        Files.writeString(manifest,"$hash\t$archive\texample.Identity\tNAME\n")
        val source=dir.resolve("Carrier.java")
        val valid="""
            package example;
            import static example.Initial.nil;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder;
            @ObjectHolder(Identity.NAME)
            public final class Carrier {
                @ObjectHolder("audio.click") public static final SoundEvent CLICK=nil();
                @EventBusSubscriber(modid=Identity.NAME)
                public static class Registrar {
                    @SubscribeEvent public static void register(RegistryEvent.Register<SoundEvent> event) {
                        event.getRegistry().register(sound("audio.click"));
                    }
                    private static SoundEvent sound(String key) {
                        ResourceLocation id=new ResourceLocation(Identity.NAME,key);
                        return new SoundEvent(id).setRegistryName(id);
                    }
                }
            }
        """.trimIndent()
        val stage=Forge1122NativeEventInjectedRegistryPass(old,target,bus,null,manifest.toString())
        fun refused(text: String, helperText: String=pure) {
            Files.writeString(source,text)
            Files.writeString(helper,helperText)
            assertTrue(stage.apply(work).changes.isEmpty())
            assertEquals(text,Files.readString(source))
            assertEquals(helperText,Files.readString(helper))
        }
        refused(valid,pure.replace("return null;", "System.nanoTime(); return null;"))
        refused(valid.replace("sound(\"audio.click\")","sound(System.getProperty(\"sound\"))"))
        refused(valid.replace("return new SoundEvent(id)","System.identityHashCode(Identity.class); return new SoundEvent(id)"))
        Files.writeString(source,valid)
        Files.writeString(helper,pure)
        assertEquals(1,stage.apply(work).changes.size)
        val changed=Files.readString(source)
        assertTrue("EventBusSubscriber.Bus.MOD" in changed)
        assertTrue("SoundEvent CLICK=nil()" in changed)
        assertTrue("new ResourceLocation(Identity.NAME,key)" in changed)
        assertEquals(pure,Files.readString(helper))
    }
}
