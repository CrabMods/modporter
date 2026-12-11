package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeRegistrationBusPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeRegistrationBusPass.TARGET_ENV)
    private val eventBus get()=System.getenv(Forge1122NativeEventAnnotationPass.EVENTBUS_ABI_ENV)
    private val path get()=root.resolve("src/main/java/Carrier.java")
    private val source="""
        import net.minecraft.block.Block;
        import net.minecraft.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        final class Carrier {
          @EventBusSubscriber(modid="proof_registry")
          public static final class ClosedSubscriber {
            @SubscribeEvent public static void addBlock(RegistryEvent.Register<Block> event){if(event.getRegistry()==null)throw new AssertionError();}
            @SubscribeEvent public static void addItem(RegistryEvent.Register<Item> event){if(event.getRegistry()==null)throw new AssertionError();}
          }
        }
    """.trimIndent()
    private fun files(text:String) {
        Files.createDirectories(path.parent)
        Files.writeString(path,text)
    }
    private fun pinned()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank()&&!eventBus.isNullOrBlank())
    private fun stage(bus:String?=eventBus)=Forge1122NativeRegistrationBusPass(old,target,bus,null)

    @Test fun keepsRoleBodiesAndOwnerIdentityWhileRoutingOnlyTheRegistrySubscriber() {
        pinned(); files(source)
        assertEquals(1,stage().analyze(root).changes.size)
        assertEquals(source,Files.readString(path))
        assertEquals(1,stage().apply(root).changes.size)
        val expected=source.replace("net.minecraftforge.fml.common.eventhandler.SubscribeEvent","net.minecraftforge.eventbus.api.SubscribeEvent")
            .replace("@EventBusSubscriber(modid=\"proof_registry\")",
                "@EventBusSubscriber(modid=\"proof_registry\", bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)")
        assertEquals(expected,Files.readString(path))
    }

    @Test fun mixedDriverStaticInitializationManualUsageAndUnknownPinsNeverWrite() {
        pinned()
        val beforeHandler="    @SubscribeEvent public static void addBlock"
        val samples=listOf(
            source.replace(beforeHandler,"    @SubscribeEvent public static void tick(net.minecraftforge.fml.common.gameevent.TickEvent.ServerTickEvent e){}\n"+beforeHandler),
            source.replace(beforeHandler,"    static int dynamic = make(); static int make(){return 3;}\n"+beforeHandler),
            source.replace(beforeHandler,"    static void unrelated(){net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(ClosedSubscriber.class);}\n"+beforeHandler),
            source.replace(beforeHandler,"    @SubscribeEvent public static void duplicate(RegistryEvent.Register<Block> e){}\n"+beforeHandler),
        )
        for(s in samples){
            files(s);assertTrue(stage().apply(root).changes.isEmpty());assertEquals(s,Files.readString(path))
        }
        files(source)
        Files.writeString(path.resolveSibling("Peer.java"),"class Peer { Class<?> owner = Carrier.ClosedSubscriber.class; }")
        assertTrue(stage().apply(root).changes.isEmpty())
        assertEquals(source,Files.readString(path))
        Files.delete(path.resolveSibling("Peer.java"))
        assertTrue(stage(old).apply(root).changes.isEmpty())
        assertEquals(source,Files.readString(path))
    }
}
