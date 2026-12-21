package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeEventInjectedRegistryPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeEventInjectedRegistryPass.TARGET_ENV)
    private val bus get()=System.getenv(Forge1122NativeEventAnnotationPass.EVENTBUS_ABI_ENV)
    private val path get()=root.resolve("src/main/java/Carrier.java")
    private val joined="""
        import net.minecraft.util.SoundEvent;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        import net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder;
        final class Carrier {
            @ObjectHolder("joint_fixture")
            @EventBusSubscriber(modid="joint_fixture")
            public static final class Sounds {
                @ObjectHolder("audio.click") public static final SoundEvent CLICK=null;
                @SubscribeEvent public static void registry(RegistryEvent.Register<SoundEvent> event) {
                    if(event.getRegistry()==null)throw new AssertionError();
                }
            }
        }
    """.trimIndent()
    private fun source(text:String) {
        Files.createDirectories(path.parent)
        Files.writeString(path,text)
    }
    private fun ready()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank()&&!bus.isNullOrBlank())
    private fun stage()=Forge1122NativeEventInjectedRegistryPass(old,target,bus,null)

    @Test fun bothNativeRewritesAreInstalledTogetherAndAllowedSlotReadersStayUntouched() {
        ready();source(joined)
        val peer=path.resolveSibling("Peer.java")
        val peerSource="class Peer { Object sound(){return Carrier.Sounds.CLICK;} }"
        Files.writeString(peer,peerSource)
        assertEquals(1,stage().analyze(root).changes.size)
        assertEquals(joined,Files.readString(path))
        assertEquals(1,stage().apply(root).changes.size)
        val after=Files.readString(path)
        assertTrue("import net.minecraftforge.registries.ObjectHolder;" in after)
        assertTrue("import net.minecraftforge.eventbus.api.SubscribeEvent;" in after)
        assertTrue("net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD" in after)
        assertTrue("""@ObjectHolder("audio.click") public static final SoundEvent CLICK=null;""" in after)
        assertEquals(peerSource,Files.readString(peer))
        assertTrue(stage().apply(root).changes.isEmpty())
        assertEquals(after,Files.readString(path))
    }

    @Test fun wrongNamespaceManualConsumerOrMixedEventDoesNotApplyEitherHalf() {
        ready()
        val refusals=listOf(
            joined.replace("modid=\"joint_fixture\"","modid=\"other_namespace\""),
            joined.replace("""@ObjectHolder("audio.click")""","""@ObjectHolder("other_namespace:audio.click")"""),
            joined.replace("CLICK=null","CLICK=new SoundEvent(new net.minecraft.util.ResourceLocation(\"joint_fixture:audio.click\"))"),
            joined.replace("@SubscribeEvent public static void registry",
                "@SubscribeEvent public static void mixed(net.minecraftforge.fml.common.gameevent.TickEvent.ServerTickEvent e){}\n        @SubscribeEvent public static void registry"),
        )
        for(text in refusals) {
            source(text);assertTrue(stage().apply(root).changes.isEmpty());assertEquals(text,Files.readString(path))
        }
        source(joined)
        Files.writeString(path.resolveSibling("Peer.java"),"class Peer { Class<?> registrar=Carrier.Sounds.class; }")
        assertTrue(stage().apply(root).changes.isEmpty())
        assertEquals(joined,Files.readString(path))
    }
}
