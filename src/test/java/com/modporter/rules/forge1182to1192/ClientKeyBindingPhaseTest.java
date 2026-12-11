package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ClientKeyBindingPhaseTest {
    @TempDir Path temp;
    private static final String SETUP="""
        package sample.scope;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
        @Mod.EventBusSubscriber(modid="scope_options",bus=Mod.EventBusSubscriber.Bus.MOD,value=Dist.CLIENT)
        public final class Setup {
           @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
             event.enqueueWork(() -> { prepareScreens(); Registration.register(); });
           }
           private static void prepareScreens() { System.out.println("earlier"); }
        }
        """;
    private static final String LEAF="""
        package sample.scope;
        import com.mojang.blaze3d.platform.InputConstants;
        import net.minecraft.client.KeyMapping;
        import net.minecraftforge.client.ClientRegistry;
        import net.minecraftforge.client.settings.KeyConflictContext;
        import org.lwjgl.glfw.GLFW;
        public final class Registration {
           public static final KeyMapping PALETTE = new KeyMapping(
             "key.scope.palette", KeyConflictContext.IN_GAME,
             InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_ALT), "key.scope");
           public static final KeyMapping ACTION = new KeyMapping(
             "key.scope.action", KeyConflictContext.IN_GAME,
             InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_CONTROL), "key.scope");
           public static void register() {
             ClientRegistry.registerKeyBinding(PALETTE);
             ClientRegistry.registerKeyBinding(ACTION);
           }
        }
        """;


    @Test void preservesNativeClientQueueAndReattributesOnlyTheOldKeyBindingOwner() throws Exception {
        var old=classpath("modporter.test.forge1182.keyPhase.oldManifest",true);
        var target=classpath("modporter.test.forge1182.keyPhase.targetManifest",false);
        var root=Files.createDirectory(temp.resolve("key-scope")).toRealPath();
        assumeTrue(HistoricJavaAttribution.supportsAnchoredSources(root));
        var setup=root.resolve("Setup.java");
        var leaf=root.resolve("Registration.java");
        Files.writeString(setup,SETUP);
        Files.writeString(leaf,LEAF);
        var graph=HistoricJavaAttribution.freezeAnchored(root);
        var result=old(root,old);
        assertEquals(1,result.size());
        var placement=result.get(0);
        assertEquals("Registration.java",placement.path());
        assertEquals(List.of("Setup.java"),placement.queueWitnessPaths());
        assertEquals(2,placement.originalInvocationStarts().size());

        var post=new StringBuilder(LEAF);
        for(var edit:placement.edits().stream().sorted(Comparator.comparingInt(TypedClientKeyBindingPhase.Span::start).reversed()).toList()){
            assertEquals(edit.before(),LEAF.substring(edit.start(),edit.end()));
            post.replace(edit.start(),edit.end(),edit.after());
        }
        var sites=placement.originalInvocationStarts().stream().map(start->new TypedClientKeyBindingTarget.Site(placement.path(),
            start+placement.edits().stream().filter(e->e.end()<=start).mapToInt(e->e.after().length()-e.before().length()).sum())).toList();
        assertDoesNotThrow(()->HistoricJavaAttribution.compilePostimage(root,target,graph,
            Map.of(placement.path(),new HistoricJavaAttribution.Postimage(placement.sourceSha(),post.toString())),
            "Fixture target postimage could not compile",units->{TypedClientKeyBindingTarget.verify(units,sites);return null;}));
        assertEquals(SETUP,Files.readString(setup));
        assertEquals(LEAF,Files.readString(leaf));
        Files.writeString(setup,SETUP.replace("Dist.CLIENT", "Dist.DEDICATED_SERVER"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->old(root,old)).getMessage().contains("actual FML client setup queue"));
        Files.writeString(setup,SETUP.replace("Bus.MOD", "Bus.FORGE"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->old(root,old)).getMessage().contains("actual FML client setup queue"));
        Files.writeString(setup,SETUP.replace("private static void prepareScreens()", "static Runnable alternate=Registration::register;private static void prepareScreens()"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->old(root,old)).getMessage().contains("closed queued caller"));
        Files.writeString(setup,SETUP);
        Files.writeString(leaf,LEAF.replace("ClientRegistry.registerKeyBinding(PALETTE)","((ClientRegistry)null).registerKeyBinding(PALETTE)"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->old(root,old)).getMessage().contains("evaluated or foreign receiver"));
    }
    private static List<TypedClientKeyBindingPhase.FilePlan> old(Path root,List<Path> cp)throws Exception {
        return HistoricJavaAttribution.compile(root,cp,HistoricJavaAttribution.freezeAnchored(root),true,
            "Historical fixture did not compile",TypedClientKeyBindingPhase::inspect);
    }
    private static List<Path> classpath(String prop,boolean old)throws Exception {
        var value=System.getProperty(prop);
        assumeTrue(value!=null,"Missing reviewed publisher witness "+prop);
        var path=Path.of(value);
        var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        return TypedClientKeyClasspathAdmission.admit(path,sha,old);
    }
}
